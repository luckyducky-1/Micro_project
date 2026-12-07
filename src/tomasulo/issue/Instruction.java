package tomasulo.issue;

import java.util.Locale;
import java.util.Objects;

/**
 * Immutable instruction representation consumed by the instruction queue and issue stage.
 *
 * <p>Covers every opcode listed in the CSEN 702 ISA table:
 * FP add/sub ({@code ADD.D}, {@code SUB.D}, {@code ADD.S}, {@code SUB.S}),
 * FP mul/div ({@code MUL.D}, {@code DIV.D}, {@code MUL.S}, {@code DIV.S}),
 * integer immediate ({@code ADDI}, {@code SUBI}),
 * loads ({@code LW}, {@code LD}, {@code L.S}, {@code L.D}),
 * stores ({@code SW}, {@code SD}, {@code S.S}, {@code S.D}),
 * and branches ({@code BNE}, {@code BEQ}).
 */
public final class Instruction {

    public enum StationType {
        FP_ADD,
        FP_MUL_DIV,
        INTEGER,
        LOAD,
        STORE
    }

    private final String opcode;
    private final StationType stationType;
    private final String dest;
    private final String src1;
    private final String src2;
    private final Integer immediate;
    private final String targetLabel;
    private final String label;
    private final String text;

    public Instruction(String opcode, String dest, String src1, String src2,
                       Integer immediate, String targetLabel, String label, String text) {
        if (opcode == null || opcode.trim().isEmpty()) {
            throw new IllegalArgumentException("Opcode must not be empty.");
        }
        this.opcode = opcode.trim().toUpperCase(Locale.ROOT);
        this.stationType = stationTypeFor(this.opcode);
        this.dest = normalizeReg(dest);
        this.src1 = normalizeReg(src1);
        this.src2 = normalizeReg(src2);
        this.immediate = immediate;
        this.targetLabel = targetLabel == null ? null : targetLabel.trim();
        this.label = label == null ? null : label.trim();
        this.text = text != null ? text : formatText();
    }

    public static Instruction fpAlu(String opcode, String dest, String src1, String src2) {
        return new Instruction(opcode, dest, src1, src2, null, null, null, null);
    }

    public static Instruction intImm(String opcode, String dest, String src1, int immediate) {
        return new Instruction(opcode, dest, src1, null, immediate, null, null, null);
    }

    public static Instruction load(String opcode, String dest, int offset, String baseReg) {
        return new Instruction(opcode, dest, baseReg, null, offset, null, null, null);
    }

    public static Instruction store(String opcode, String srcValReg, int offset, String baseReg) {
        return new Instruction(opcode, null, baseReg, srcValReg, offset, null, null, null);
    }

    public static Instruction branch(String opcode, String src1, String src2, String targetLabel) {
        Objects.requireNonNull(targetLabel, "Branch target label must not be null.");
        return new Instruction(opcode, null, src1, src2, null, targetLabel, null, null);
    }

    public Instruction withLabel(String newLabel) {
        return new Instruction(opcode, dest, src1, src2, immediate, targetLabel, newLabel, null);
    }

    public static StationType stationTypeFor(String opcode) {
        switch (opcode.toUpperCase(Locale.ROOT)) {
            case "ADD.D":
            case "SUB.D":
            case "ADD.S":
            case "SUB.S":
                return StationType.FP_ADD;
            case "MUL.D":
            case "DIV.D":
            case "MUL.S":
            case "DIV.S":
                return StationType.FP_MUL_DIV;
            case "ADDI":
            case "SUBI":
            case "BNE":
            case "BEQ":
                return StationType.INTEGER;
            case "LW":
            case "LD":
            case "L.S":
            case "L.D":
                return StationType.LOAD;
            case "SW":
            case "SD":
            case "S.S":
            case "S.D":
                return StationType.STORE;
            default:
                throw new IllegalArgumentException("Unsupported opcode: " + opcode);
        }
    }

    public String getOpcode() { return opcode; }
    public StationType getStationType() { return stationType; }
    public String getDest() { return dest; }
    public String getSrc1() { return src1; }
    public String getSrc2() { return src2; }
    public Integer getImmediate() { return immediate; }
    public String getTargetLabel() { return targetLabel; }
    public String getLabel() { return label; }
    public String getText() { return text; }

    public boolean isBranch() {
        return "BNE".equals(opcode) || "BEQ".equals(opcode);
    }

    public boolean isIntImmediate() {
        return "ADDI".equals(opcode) || "SUBI".equals(opcode);
    }

    public boolean isLoad() {
        return stationType == StationType.LOAD;
    }

    public boolean isStore() {
        return stationType == StationType.STORE;
    }

    public boolean isFpAlu() {
        return stationType == StationType.FP_ADD || stationType == StationType.FP_MUL_DIV;
    }

    private static String normalizeReg(String reg) {
        return reg == null ? null : reg.trim().toUpperCase(Locale.ROOT);
    }

    private String formatText() {
        String prefix = (label != null && !label.isEmpty()) ? label + ": " : "";
        if (isLoad()) {
            return prefix + opcode + " " + dest + ", " + immediate + "(" + src1 + ")";
        }
        if (isStore()) {
            return prefix + opcode + " " + src2 + ", " + immediate + "(" + src1 + ")";
        }
        if (isBranch()) {
            return prefix + opcode + " " + src1 + ", " + src2 + ", " + targetLabel;
        }
        if (isIntImmediate()) {
            return prefix + opcode + " " + dest + ", " + src1 + ", #" + immediate;
        }
        return prefix + opcode + " " + dest + ", " + src1 + ", " + src2;
    }

    @Override
    public String toString() {
        return text;
    }
}
