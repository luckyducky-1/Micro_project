package tomasulo.parser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import tomasulo.issue.Instruction.StationType;
import tomasulo.memory.SimConfig;

/**
 * The ISA table: for every opcode, which station type runs it, what operands it takes, how many bytes it works on
 * and which latency from the {@link SimConfig} it uses. The parser and the regular pipeline both read it, so the
 * list of opcodes lives in one place.
 */
public final class IsaTable {

    /** The operand pattern of an opcode. */
    public enum Format {
        /** {@code ADD.D F2, F4, F6}: three floating-point registers. */
        FP_ARITHMETIC("Fd, Fs, Ft"),
        /** {@code ADDI R1, R2, #8}: two integer registers and an immediate. */
        INT_IMMEDIATE("Rd, Rs, #imm"),
        /** {@code LW R1, 8(R2)}: integer destination, offset(base). */
        LOAD_INT("Rd, offset(Rbase)"),
        /** {@code L.D F0, 8(R2)}: floating-point destination, offset(base). */
        LOAD_FP("Fd, offset(Rbase)"),
        /** {@code SW R1, 8(R2)}: integer value, offset(base). */
        STORE_INT("Rs, offset(Rbase)"),
        /** {@code S.D F0, 8(R2)}: floating-point value, offset(base). */
        STORE_FP("Fs, offset(Rbase)"),
        /** {@code BNE R1, R2, LOOP}: two integer registers and a label. */
        BRANCH("Rs, Rt, label");

        private final String operands;

        Format(String operands) {
            this.operands = operands;
        }

        /** The operands as written in the syntax line, for example {@code Fd, Fs, Ft}. */
        public String operands() {
            return operands;
        }

        /** How many comma-separated operands the instruction has. */
        public int operandCount() {
            switch (this) {
                case FP_ARITHMETIC:
                case INT_IMMEDIATE:
                case BRANCH:
                    return 3;
                default:
                    return 2;
            }
        }
    }

    /** Which latency setting of {@link SimConfig} an instruction uses. */
    public enum LatencyClass {
        FP_ADD, FP_MUL, FP_DIV, INT_ALU, BRANCH, LOAD, STORE
    }

    /** One row of the table. */
    public static final class Entry {
        private final String opcode;
        private final StationType stationType;
        private final Format format;
        private final int dataSizeBytes;
        private final LatencyClass latencyClass;

        private Entry(String opcode, StationType stationType, Format format, int dataSizeBytes,
                      LatencyClass latencyClass) {
            this.opcode = opcode;
            this.stationType = stationType;
            this.format = format;
            this.dataSizeBytes = dataSizeBytes;
            this.latencyClass = latencyClass;
        }

        public String getOpcode() { return opcode; }
        public StationType getStationType() { return stationType; }
        public Format getFormat() { return format; }

        /** Bytes the instruction works on: 4 for word / single precision, 8 for double / long / integer ALU. */
        public int getDataSizeBytes() { return dataSizeBytes; }
        public LatencyClass getLatencyClass() { return latencyClass; }

        /** The syntax line, for example {@code ADD.D Fd, Fs, Ft}. */
        public String syntax() {
            return opcode + " " + format.operands();
        }

        /** The latency this instruction uses in the given configuration, in cycles. */
        public int latency(SimConfig config) {
            switch (latencyClass) {
                case FP_ADD: return config.getFpAddLatency();
                case FP_MUL: return config.getFpMulLatency();
                case FP_DIV: return config.getFpDivLatency();
                case INT_ALU: return config.getIntAluLatency();
                case BRANCH: return config.getBranchLatency();
                case LOAD: return config.getLoadLatency();
                default: return config.getStoreLatency();
            }
        }

        public boolean isLoad() { return stationType == StationType.LOAD; }
        public boolean isStore() { return stationType == StationType.STORE; }
        public boolean isMemory() { return isLoad() || isStore(); }
        public boolean isBranch() { return format == Format.BRANCH; }

        /** True for loads, FP arithmetic and ADDI/SUBI: the instructions that write a register. */
        public boolean writesRegister() { return !isStore() && !isBranch(); }
    }

    private static final Map<String, Entry> ENTRIES;

    static {
        Map<String, Entry> m = new LinkedHashMap<>();
        for (String size : new String[] {"D", "S"}) {
            int bytes = size.equals("D") ? 8 : 4;
            add(m, "ADD." + size, StationType.FP_ADD, Format.FP_ARITHMETIC, bytes, LatencyClass.FP_ADD);
            add(m, "SUB." + size, StationType.FP_ADD, Format.FP_ARITHMETIC, bytes, LatencyClass.FP_ADD);
            add(m, "MUL." + size, StationType.FP_MUL_DIV, Format.FP_ARITHMETIC, bytes, LatencyClass.FP_MUL);
            add(m, "DIV." + size, StationType.FP_MUL_DIV, Format.FP_ARITHMETIC, bytes, LatencyClass.FP_DIV);
        }
        add(m, "ADDI", StationType.INTEGER, Format.INT_IMMEDIATE, 8, LatencyClass.INT_ALU);
        add(m, "SUBI", StationType.INTEGER, Format.INT_IMMEDIATE, 8, LatencyClass.INT_ALU);
        add(m, "LW", StationType.LOAD, Format.LOAD_INT, 4, LatencyClass.LOAD);
        add(m, "LD", StationType.LOAD, Format.LOAD_INT, 8, LatencyClass.LOAD);
        add(m, "L.S", StationType.LOAD, Format.LOAD_FP, 4, LatencyClass.LOAD);
        add(m, "L.D", StationType.LOAD, Format.LOAD_FP, 8, LatencyClass.LOAD);
        add(m, "SW", StationType.STORE, Format.STORE_INT, 4, LatencyClass.STORE);
        add(m, "SD", StationType.STORE, Format.STORE_INT, 8, LatencyClass.STORE);
        add(m, "S.S", StationType.STORE, Format.STORE_FP, 4, LatencyClass.STORE);
        add(m, "S.D", StationType.STORE, Format.STORE_FP, 8, LatencyClass.STORE);
        add(m, "BNE", StationType.INTEGER, Format.BRANCH, 8, LatencyClass.BRANCH);
        add(m, "BEQ", StationType.INTEGER, Format.BRANCH, 8, LatencyClass.BRANCH);
        ENTRIES = Collections.unmodifiableMap(m);
    }

    private IsaTable() {
    }

    private static void add(Map<String, Entry> m, String opcode, StationType type, Format format, int bytes,
                            LatencyClass latency) {
        m.put(opcode, new Entry(opcode, type, format, bytes, latency));
    }

    /** The row for an opcode (any letter case), or null if the opcode is not supported. */
    public static Entry lookup(String opcode) {
        return opcode == null ? null : ENTRIES.get(opcode.trim().toUpperCase(Locale.ROOT));
    }

    public static boolean isSupported(String opcode) {
        return lookup(opcode) != null;
    }

    /** Every supported opcode, in table order. */
    public static List<Entry> all() {
        return Collections.unmodifiableList(new ArrayList<>(ENTRIES.values()));
    }

    /** The opcodes closest to a misspelled one, for "did you mean" hints. Empty if nothing is close. */
    public static List<String> suggest(String opcode) {
        String wanted = opcode.trim().toUpperCase(Locale.ROOT);
        List<String> close = new ArrayList<>();
        for (String known : ENTRIES.keySet()) {
            if (distance(wanted, known) <= 1) {
                close.add(known);
            }
        }
        return close;
    }

    // Edit distance, enough for short opcode names.
    private static int distance(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            d[i][0] = i;
        }
        for (int j = 0; j <= b.length(); j++) {
            d[0][j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
            }
        }
        return d[a.length()][b.length()];
    }
}
