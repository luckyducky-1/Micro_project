package tomasulo.parser;

import static tomasulo.testutil.Check.check;
import static tomasulo.testutil.Check.equal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import tomasulo.issue.Instruction;
import tomasulo.issue.Instruction.StationType;
import tomasulo.memory.SimConfig;
import tomasulo.testutil.Programs;

/** Tests for the ISA table and the parser. Run main; it throws on the first failure. */
public class ProgramParserTest {

    public static void main(String[] args) throws IOException {
        isaTableCoversEveryOpcode();
        isaTableAgreesWithInstructionClass();
        isaTableLatenciesComeFromTheConfig();
        parsesThePdfExample();
        parsesEveryFormat();
        labelsOnTheirOwnLineBeforeAnInstructionAndStacked();
        commentsBlankLinesAndCase();
        immediateForms();
        trailingLabelPointsPastTheEnd();
        reportsEachKindOfError();
        collectsEveryErrorInOnePass();
        badInputFileGivesTheExpectedMessages();
        emptyProgramIsAnError();
        System.out.println("All parser tests passed.");
    }

    static final String[] OPCODES = {
        "ADD.D", "SUB.D", "MUL.D", "DIV.D", "ADD.S", "SUB.S", "MUL.S", "DIV.S", "ADDI", "SUBI",
        "LW", "LD", "L.S", "L.D", "SW", "SD", "S.S", "S.D", "BNE", "BEQ"};

    static void isaTableCoversEveryOpcode() {
        check(IsaTable.all().size() == OPCODES.length, "the table has exactly the 20 opcodes of the project");
        for (String op : OPCODES) {
            check(IsaTable.isSupported(op), op + " must be in the table");
            check(IsaTable.isSupported(op.toLowerCase()), op + " in lower case must be found too");
        }
        check(!IsaTable.isSupported("NOP"), "NOP is not part of the ISA");
        equal(4, IsaTable.lookup("LW").getDataSizeBytes(), "LW size");
        equal(8, IsaTable.lookup("LD").getDataSizeBytes(), "LD size");
        equal(4, IsaTable.lookup("L.S").getDataSizeBytes(), "L.S size");
        equal(8, IsaTable.lookup("S.D").getDataSizeBytes(), "S.D size");
        equal(4, IsaTable.lookup("ADD.S").getDataSizeBytes(), "ADD.S size");
        equal("ADD.D Fd, Fs, Ft", IsaTable.lookup("add.d").syntax(), "syntax line");
        equal("LW Rd, offset(Rbase)", IsaTable.lookup("LW").syntax(), "load syntax line");
        check(IsaTable.lookup("ADDI").writesRegister() && IsaTable.lookup("L.D").writesRegister(),
                "ADDI and loads write a register");
        check(!IsaTable.lookup("S.D").writesRegister() && !IsaTable.lookup("BNE").writesRegister(),
                "stores and branches do not");
    }

    static void isaTableAgreesWithInstructionClass() {
        for (IsaTable.Entry e : IsaTable.all()) {
            StationType expected = Instruction.stationTypeFor(e.getOpcode());
            check(expected == e.getStationType(), e.getOpcode() + ": station type must match Instruction");
        }
    }

    static void isaTableLatenciesComeFromTheConfig() {
        SimConfig c = new SimConfig();
        c.setFpAddLatency(3);
        c.setFpMulLatency(7);
        c.setFpDivLatency(9);
        c.setIntAluLatency(4);
        c.setBranchLatency(5);
        c.setLoadLatency(6);
        c.setStoreLatency(8);
        equal(3, IsaTable.lookup("SUB.S").latency(c), "SUB.S uses the FP add latency");
        equal(7, IsaTable.lookup("MUL.D").latency(c), "MUL.D uses the multiply latency");
        equal(9, IsaTable.lookup("DIV.S").latency(c), "DIV.S uses the divide latency");
        equal(4, IsaTable.lookup("SUBI").latency(c), "SUBI uses the integer latency");
        equal(5, IsaTable.lookup("BEQ").latency(c), "BEQ uses the branch latency");
        equal(6, IsaTable.lookup("L.S").latency(c), "loads use the load latency");
        equal(8, IsaTable.lookup("SW").latency(c), "stores use the store latency");
    }

    static void parsesThePdfExample() {
        ParsedProgram p = ProgramParser.parse(Programs.PDF_EXAMPLE);
        equal(8, p.size(), "8 instructions");
        equal(2, p.getLabels().get("LOOP"), "LOOP points at the L.D");
        Instruction ld = p.getInstructions().get(2);
        equal("LOOP: L.D F0, 0(R1)", ld.getText(), "label shows in the text");
        equal("L.D", ld.getOpcode(), "opcode");
        equal("F0", ld.getDest(), "load destination");
        equal("R1", ld.getSrc1(), "load base register");
        equal(0, ld.getImmediate(), "load offset");
        Instruction bne = p.getInstructions().get(7);
        check(bne.isBranch() && "LOOP".equals(bne.getTargetLabel()), "BNE targets LOOP");
        equal("R1", bne.getSrc1(), "BNE first register");
        equal("R2", bne.getSrc2(), "BNE second register");
        equal(4, p.getSourceLines().get(2), "the L.D is on line 4 (line 3 is the LOOP: label)");
    }

    static void parsesEveryFormat() {
        String text = String.join("\n",
                "ADD.D F1, F2, F3", "SUB.S F4, F5, F6", "MUL.D F7, F8, F9", "DIV.S F10, F11, F12",
                "ADDI R1, R2, #5", "SUBI R3, R4, #-2",
                "LW R5, 4(R6)", "LD R7, -8(R8)", "L.S F13, 12(R9)", "L.D F14, 16(R10)",
                "SW R11, 0(R12)", "SD R13, 8(R14)", "S.S F15, 4(R15)", "S.D F16, 0(R16)",
                "BEQ R1, R2, END", "BNE R3, R0, END", "END:");
        ParsedProgram p = ProgramParser.parse(text);
        equal(16, p.size(), "16 instructions");
        Instruction store = p.getInstructions().get(13);
        equal("F16", store.getSrc2(), "store value register");
        equal("R16", store.getSrc1(), "store base register");
        equal(-8, p.getInstructions().get(7).getImmediate(), "negative offset");
        equal(-2, p.getInstructions().get(5).getImmediate(), "negative immediate");
        equal(StationType.FP_MUL_DIV, p.getInstructions().get(3).getStationType(), "DIV.S station");
        equal(StationType.LOAD, p.getInstructions().get(9).getStationType(), "L.D station");
        equal(StationType.STORE, p.getInstructions().get(12).getStationType(), "S.S station");
        equal(StationType.INTEGER, p.getInstructions().get(14).getStationType(), "BEQ station");
    }

    static void labelsOnTheirOwnLineBeforeAnInstructionAndStacked() {
        ParsedProgram p = ProgramParser.parse("A:\nADDI R1, R0, #1\nB: C: SUBI R1, R1, #1\nBNE R1, R0, B");
        equal(0, p.getLabels().get("A"), "A on its own line");
        equal(1, p.getLabels().get("B"), "B before an instruction");
        equal(1, p.getLabels().get("C"), "C stacked after B");
        equal("B: SUBI R1, R1, #1", p.getInstructions().get(1).getText(), "the first label is shown");
    }

    static void commentsBlankLinesAndCase() {
        String text = "# whole line comment\n\n   // another\naddi r1, R0, #3   ; trailing comment\n"
                + "  l.d  f2 ,  8( r1 )   // spaces everywhere\n";
        ParsedProgram p = ProgramParser.parse(text);
        equal(2, p.size(), "two instructions");
        equal("ADDI R1, R0, #3", p.getInstructions().get(0).getText(), "lower case is normalised");
        equal("L.D F2, 8(R1)", p.getInstructions().get(1).getText(), "spaces are ignored");
        equal(4, p.getSourceLines().get(0), "source line of the first instruction");
        equal(5, p.getSourceLines().get(1), "source line of the second instruction");
    }

    static void immediateForms() {
        ParsedProgram p = ProgramParser.parse("ADDI R1, R0, #8\nADDI R1, R0, 8\nADDI R1, R0, 0x10\nADDI R1, R0, #010");
        equal(8, p.getInstructions().get(0).getImmediate(), "#8");
        equal(8, p.getInstructions().get(1).getImmediate(), "8 without #");
        equal(16, p.getInstructions().get(2).getImmediate(), "hex");
        equal(10, p.getInstructions().get(3).getImmediate(), "a leading zero is decimal, not octal");
    }

    static void trailingLabelPointsPastTheEnd() {
        ParsedProgram p = ProgramParser.parse("BEQ R0, R0, END\nADDI R1, R0, #1\nEND:");
        equal(2, p.getLabels().get("END"), "END points just after the last instruction");
    }

    static void reportsEachKindOfError() {
        expectError("FOO R1, R2", "Line 1: Unknown instruction 'FOO'.");
        expectError("ADDI R1, R2", "Line 1: ADDI takes 3 operands (ADDI Rd, Rs, #imm) but has 2.");
        expectError("NOP\nADD.D F1, F2, F3, F4", "Line 2: ADD.D takes 3 operands");
        expectError("ADD.D F1,, F3", "Line 1: Operand 2 of ADD.D is empty");
        expectError("ADD.D F1, F2, X3", "Line 1: Operand 3 of ADD.D must be a floating-point register (F0-F31), but found 'X3'.");
        expectError("ADDI R32, R0, #1", "Line 1: Register 'R32' does not exist; registers go from R0 to R31.");
        expectError("ADDI R1, R0, #99999999999", "must be a whole number");
        expectError("LW R1, (R2)", "Operand 2 of LW must look like offset(base)");
        expectError("LW R1, x(R2)", "The offset 'x' in operand 2 of LW must be a whole number");
        expectError("L.D R1, 0(R2)", "Operand 1 of L.D must be a floating-point register");
        expectError("SW F1, 0(R2)", "Operand 1 of SW must be an integer register");
        expectError("BNE R1, R2, 12", "Operand 3 of BNE must be a label name, but found '12'.");
        expectError("BNE R1, R2, loop\nLOOP:\nADDI R1, R0, #1", "Branch to unknown label 'loop' (did you mean 'LOOP'?");
        expectError("A:\nA:\nADDI R1, R0, #1", "Line 2: Label 'A' is already defined on line 1.");
        expectError("R1:\nADDI R1, R0, #1", "Line 1: 'R1' is a register or instruction name");
        expectError("ADDI R1, R0, #1 : x", "Line 1: Misplaced ':'");
    }

    static void collectsEveryErrorInOnePass() {
        try {
            ProgramParser.parse("FOO\nADDI R1\nADDI R1, R0, #1\nBAR");
        } catch (ParseException e) {
            equal(3, e.getProblems().size(), "three errors reported together");
            equal(1, e.getProblems().get(0).getLine(), "first error line");
            equal(2, e.getProblems().get(1).getLine(), "second error line");
            equal(4, e.getProblems().get(2).getLine(), "third error line");
            check(e.getMessage().split("\n").length == 3, "the message has one line per error");
            return;
        }
        throw new AssertionError("expected a ParseException");
    }

    static void badInputFileGivesTheExpectedMessages() throws IOException {
        String text = new String(Files.readAllBytes(Paths.get("tests", "m1_bad_input.txt")), StandardCharsets.UTF_8);
        List<String> expected = new ArrayList<>();
        for (String line : Files.readAllLines(Paths.get("tests", "m1_bad_input.errors"), StandardCharsets.UTF_8)) {
            if (!line.trim().isEmpty() && !line.startsWith("#")) {
                expected.add(line.trim());
            }
        }
        try {
            ProgramParser.parse(text);
        } catch (ParseException e) {
            List<String> actual = new ArrayList<>();
            for (ParseException.Problem p : e.getProblems()) {
                actual.add(p.toString());
            }
            equal(expected, actual, "the messages for tests/m1_bad_input.txt");
            return;
        }
        throw new AssertionError("tests/m1_bad_input.txt should not parse");
    }

    static void emptyProgramIsAnError() {
        expectError("", "Line 1: The program has no instructions.");
        expectError("// only a comment\n\nLOOP:\n", "The program has no instructions.");
    }

    private static void expectError(String program, String messagePart) {
        try {
            ProgramParser.parse(program);
        } catch (ParseException e) {
            check(e.getMessage().contains(messagePart),
                    "expected a message containing <" + messagePart + "> but got <" + e.getMessage() + ">");
            return;
        }
        throw new AssertionError("expected an error for: " + program);
    }
}
