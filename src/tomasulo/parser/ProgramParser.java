package tomasulo.parser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tomasulo.issue.Instruction;
import tomasulo.parser.IsaTable.Entry;
import tomasulo.parser.IsaTable.Format;

/**
 * Reads a MIPS program (the text of the user's .txt file) into {@link Instruction} objects.
 *
 * <p>What it accepts:
 * <ul>
 *   <li>one instruction per line, opcodes and registers in any letter case;</li>
 *   <li>labels ({@code LOOP:}) on their own line or before an instruction, several labels in a row;
 *       label names are case sensitive;</li>
 *   <li>immediates with or without the {@code #} ({@code #8}, {@code 8}, {@code -4}, {@code 0x10});</li>
 *   <li>memory operands {@code offset(base)} such as {@code 0(R1)}, spaces allowed;</li>
 *   <li>blank lines and comments: {@code //} or {@code ;} to the end of the line, or a line that starts with
 *       {@code #} (a {@code #} elsewhere is an immediate).</li>
 * </ul>
 *
 * <p>Every problem is reported with its line number. The parser keeps going after an error, so one
 * {@link ParseException} lists all of them.
 */
public final class ProgramParser {
    /** Stop collecting after this many errors; a file this broken is not worth listing further. */
    static final int MAX_PROBLEMS = 25;

    private static final Pattern LABEL_AT_START = Pattern.compile("^\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*:");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern REGISTER = Pattern.compile("([RrFf])(\\d+)");
    private static final Pattern MEMORY = Pattern.compile("^(.*?)\\(\\s*(.*?)\\s*\\)$");
    private static final int REGISTER_COUNT = 32;

    private final List<ParseException.Problem> problems = new ArrayList<>();

    private ProgramParser() {
    }

    /**
     * Parses a whole program.
     *
     * @throws ParseException if there is any error, or no instruction at all
     */
    public static ParsedProgram parse(String text) {
        return new ProgramParser().run(text == null ? "" : text);
    }

    private ParsedProgram run(String text) {
        List<Instruction> instructions = new ArrayList<>();
        List<Integer> sourceLines = new ArrayList<>();
        Map<String, Integer> labels = new LinkedHashMap<>();
        Map<String, Integer> labelLines = new LinkedHashMap<>();
        List<String> branchTargets = new ArrayList<>();
        List<Integer> branchLines = new ArrayList<>();
        String pendingLabel = null; // the first label waiting for the next instruction, even from earlier lines

        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        String[] lines = text.split("\\r?\\n", -1);
        for (int n = 0; n < lines.length; n++) {
            int lineNo = n + 1;
            String line = stripComment(lines[n]);

            Matcher m = LABEL_AT_START.matcher(line);
            while (m.find()) {
                String label = m.group(1);
                if (REGISTER.matcher(label).matches() || IsaTable.isSupported(label)) {
                    problem(lineNo, "'" + label + "' is a register or instruction name and cannot be used as a label.");
                } else if (labels.containsKey(label)) {
                    problem(lineNo, "Label '" + label + "' is already defined on line " + labelLines.get(label) + ".");
                } else {
                    labels.put(label, instructions.size());
                    labelLines.put(label, lineNo);
                }
                if (pendingLabel == null) {
                    pendingLabel = label;
                }
                line = line.substring(m.end());
                m = LABEL_AT_START.matcher(line);
            }
            line = line.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.indexOf(':') >= 0) {
                problem(lineNo, "Misplaced ':' in \"" + line + "\". A label is a name followed by ':' at the start "
                        + "of the line, like LOOP:");
                continue;
            }

            Instruction in = parseInstruction(line, lineNo, pendingLabel);
            pendingLabel = null;
            if (in != null) {
                instructions.add(in);
                sourceLines.add(lineNo);
                if (in.isBranch()) {
                    branchTargets.add(in.getTargetLabel());
                    branchLines.add(lineNo);
                }
            }
            if (problems.size() >= MAX_PROBLEMS) {
                break;
            }
        }

        for (int i = 0; i < branchTargets.size(); i++) {
            String target = branchTargets.get(i);
            if (!labels.containsKey(target)) {
                problem(branchLines.get(i), "Branch to unknown label '" + target + "'" + labelHint(target, labels) + ".");
            }
        }
        if (problems.isEmpty() && instructions.isEmpty()) {
            problem(1, "The program has no instructions.");
        }
        if (!problems.isEmpty()) {
            problems.sort((a, b) -> Integer.compare(a.getLine(), b.getLine()));
            throw new ParseException(problems);
        }
        return new ParsedProgram(instructions, labels, sourceLines);
    }

    private static String labelHint(String target, Map<String, Integer> labels) {
        for (String known : labels.keySet()) {
            if (known.equalsIgnoreCase(target)) {
                return " (did you mean '" + known + "'? label names are case sensitive)";
            }
        }
        return labels.isEmpty() ? " (the program defines no labels)" : " (defined labels: " + String.join(", ", labels.keySet()) + ")";
    }

    private void problem(int line, String message) {
        if (problems.size() < MAX_PROBLEMS) {
            problems.add(new ParseException.Problem(line, message));
        }
    }

    /** Removes {@code //} and {@code ;} comments, and the whole line if it starts with {@code #}. */
    static String stripComment(String line) {
        if (line.trim().startsWith("#")) {
            return "";
        }
        int cut = line.length();
        for (String marker : new String[] {"//", ";"}) {
            int at = line.indexOf(marker);
            if (at >= 0 && at < cut) {
                cut = at;
            }
        }
        return line.substring(0, cut);
    }

    private Instruction parseInstruction(String line, int lineNo, String label) {
        String[] head = line.split("\\s+", 2);
        String opcode = head[0];
        Entry entry = IsaTable.lookup(opcode);
        if (entry == null) {
            List<String> close = IsaTable.suggest(opcode);
            problem(lineNo, "Unknown instruction '" + opcode + "'"
                    + (close.isEmpty() ? "." : " (did you mean " + String.join(" or ", close) + "?)"));
            return null;
        }
        String operandText = head.length > 1 ? head[1].trim() : "";
        String[] ops = operandText.isEmpty() ? new String[0] : operandText.split(",", -1);
        for (int i = 0; i < ops.length; i++) {
            ops[i] = ops[i].trim();
        }
        int expected = entry.getFormat().operandCount();
        if (ops.length != expected) {
            problem(lineNo, entry.getOpcode() + " takes " + expected + " operands (" + entry.syntax() + ") but "
                    + (ops.length == 0 ? "has none" : "has " + ops.length) + ".");
            return null;
        }
        for (int i = 0; i < ops.length; i++) {
            if (ops[i].isEmpty()) {
                problem(lineNo, "Operand " + (i + 1) + " of " + entry.getOpcode() + " is empty (" + entry.syntax() + ").");
                return null;
            }
        }

        String op = entry.getOpcode();
        Instruction in = null;
        switch (entry.getFormat()) {
            case FP_ARITHMETIC: {
                String d = register(ops[0], 'F', 1, op, lineNo);
                String s = register(ops[1], 'F', 2, op, lineNo);
                String t = register(ops[2], 'F', 3, op, lineNo);
                if (d != null && s != null && t != null) {
                    in = Instruction.fpAlu(op, d, s, t);
                }
                break;
            }
            case INT_IMMEDIATE: {
                String d = register(ops[0], 'R', 1, op, lineNo);
                String s = register(ops[1], 'R', 2, op, lineNo);
                Integer imm = immediate(ops[2], 3, op, lineNo);
                if (d != null && s != null && imm != null) {
                    in = Instruction.intImm(op, d, s, imm);
                }
                break;
            }
            case LOAD_INT:
            case LOAD_FP: {
                String d = register(ops[0], entry.getFormat() == Format.LOAD_FP ? 'F' : 'R', 1, op, lineNo);
                int[] address = memoryOperand(ops[1], 2, op, lineNo);
                if (d != null && address != null) {
                    in = Instruction.load(op, d, address[0], "R" + address[1]);
                }
                break;
            }
            case STORE_INT:
            case STORE_FP: {
                String v = register(ops[0], entry.getFormat() == Format.STORE_FP ? 'F' : 'R', 1, op, lineNo);
                int[] address = memoryOperand(ops[1], 2, op, lineNo);
                if (v != null && address != null) {
                    in = Instruction.store(op, v, address[0], "R" + address[1]);
                }
                break;
            }
            default: { // BRANCH
                String s = register(ops[0], 'R', 1, op, lineNo);
                String t = register(ops[1], 'R', 2, op, lineNo);
                String target = ops[2];
                if (!IDENTIFIER.matcher(target).matches()) {
                    problem(lineNo, "Operand 3 of " + op + " must be a label name, but found '" + target + "'.");
                    target = null;
                }
                if (s != null && t != null && target != null) {
                    in = Instruction.branch(op, s, t, target);
                }
                break;
            }
        }
        return in == null || label == null ? in : in.withLabel(label);
    }

    /** Returns the normalised register name (for example "F4"), or null after reporting a problem. */
    private String register(String text, char kind, int position, String op, int lineNo) {
        Matcher m = REGISTER.matcher(text);
        String need = kind == 'R' ? "an integer register (R0-R31)" : "a floating-point register (F0-F31)";
        if (!m.matches()) {
            problem(lineNo, "Operand " + position + " of " + op + " must be " + need + ", but found '" + text + "'.");
            return null;
        }
        char found = Character.toUpperCase(m.group(1).charAt(0));
        if (found != kind) {
            problem(lineNo, "Operand " + position + " of " + op + " must be " + need + ", but '" + text
                    + "' is " + (found == 'R' ? "an integer" : "a floating-point") + " register.");
            return null;
        }
        long index;
        try {
            index = Long.parseLong(m.group(2));
        } catch (NumberFormatException ex) {
            index = Long.MAX_VALUE;
        }
        if (index >= REGISTER_COUNT) {
            problem(lineNo, "Register '" + text + "' does not exist; registers go from " + kind + "0 to " + kind
                    + (REGISTER_COUNT - 1) + ".");
            return null;
        }
        return String.valueOf(kind) + index;
    }

    /** Parses {@code #8}, {@code 8}, {@code -4} or {@code 0x10}; null after reporting a problem. */
    private Integer immediate(String text, int position, String op, int lineNo) {
        String t = text.startsWith("#") ? text.substring(1).trim() : text;
        Integer value = wholeNumber(t);
        if (value == null) {
            problem(lineNo, "Operand " + position + " of " + op + " must be a whole number such as #8, but found '"
                    + text + "'.");
        }
        return value;
    }

    /** Parses {@code offset(base)}; returns {offset, base register number} or null after reporting a problem. */
    private int[] memoryOperand(String text, int position, String op, int lineNo) {
        Matcher m = MEMORY.matcher(text);
        String shape = "Operand " + position + " of " + op + " must look like offset(base), for example 8(R1), but "
                + "found '" + text + "'.";
        if (!m.matches() || m.group(1).trim().isEmpty() || m.group(2).isEmpty()) {
            problem(lineNo, shape);
            return null;
        }
        Integer offset = wholeNumber(m.group(1).trim());
        if (offset == null) {
            problem(lineNo, "The offset '" + m.group(1).trim() + "' in operand " + position + " of " + op
                    + " must be a whole number, for example 8(R1).");
            return null;
        }
        String base = register(m.group(2), 'R', position, op, lineNo);
        if (base == null) {
            return null;
        }
        return new int[] {offset, Integer.parseInt(base.substring(1))};
    }

    /** Decimal or 0x hex with an optional sign. A leading zero is decimal (010 is ten, not octal). */
    private static Integer wholeNumber(String t) {
        if (!t.matches("[+-]?(0[xX][0-9a-fA-F]+|[0-9]+)")) {
            return null;
        }
        boolean negative = t.startsWith("-");
        String digits = (t.startsWith("-") || t.startsWith("+")) ? t.substring(1) : t;
        boolean hex = digits.length() > 1 && (digits.charAt(1) == 'x' || digits.charAt(1) == 'X');
        try {
            long value = hex ? Long.parseLong(digits.substring(2), 16) : Long.parseLong(digits);
            value = negative ? -value : value;
            return value < Integer.MIN_VALUE || value > Integer.MAX_VALUE ? null : Integer.valueOf((int) value);
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
