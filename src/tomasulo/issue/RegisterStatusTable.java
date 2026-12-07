package tomasulo.issue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Tomasulo Register Status Table (Qi) for register renaming.
 *
 * <p>Maps each of the 32 integer registers ({@code R0}–{@code R31}) and 32 floating-point
 * registers ({@code F0}–{@code F31}) to the tag of the reservation station or load buffer
 * that will produce its latest value, or {@code null} when the value is ready in the register file.
 *
 * <p>{@code R0} is hardwired to zero in MIPS and is never renamed.
 */
public class RegisterStatusTable {

    public static final int REGISTER_COUNT = 32;

    private final String[] intStatus = new String[REGISTER_COUNT];
    private final String[] fpStatus = new String[REGISTER_COUNT];

    public RegisterStatusTable() {
    }

    private RegisterStatusTable(RegisterStatusTable other) {
        System.arraycopy(other.intStatus, 0, this.intStatus, 0, REGISTER_COUNT);
        System.arraycopy(other.fpStatus, 0, this.fpStatus, 0, REGISTER_COUNT);
    }

    public static boolean isIntRegister(String regName) {
        validateRegisterName(regName);
        return Character.toUpperCase(regName.charAt(0)) == 'R';
    }

    public static boolean isFpRegister(String regName) {
        validateRegisterName(regName);
        return Character.toUpperCase(regName.charAt(0)) == 'F';
    }

    public static int parseRegisterIndex(String regName) {
        validateRegisterName(regName);
        return Integer.parseInt(regName.substring(1));
    }

    private static void validateRegisterName(String regName) {
        if (regName == null || regName.length() < 2) {
            throw new IllegalArgumentException("Invalid register name: " + regName);
        }
        char prefix = Character.toUpperCase(regName.charAt(0));
        if (prefix != 'R' && prefix != 'F') {
            throw new IllegalArgumentException("Register must start with R or F: " + regName);
        }
        int index;
        try {
            index = Integer.parseInt(regName.substring(1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid register index in: " + regName, e);
        }
        if (index < 0 || index >= REGISTER_COUNT) {
            throw new IllegalArgumentException("Register index out of range (0..31): " + regName);
        }
    }

    private static void checkIndex(int index) {
        if (index < 0 || index >= REGISTER_COUNT) {
            throw new IllegalArgumentException("Register index out of range (0..31): " + index);
        }
    }

    public String getIntStatus(int index) {
        checkIndex(index);
        return index == 0 ? null : intStatus[index];
    }

    public String getFpStatus(int index) {
        checkIndex(index);
        return fpStatus[index];
    }

    public String getStatus(String regName) {
        int index = parseRegisterIndex(regName);
        return isIntRegister(regName) ? getIntStatus(index) : getFpStatus(index);
    }

    /**
     * Renames {@code regName} to point to {@code stationTag}.
     * Writes to {@code R0} are ignored because {@code R0} is hardwired to 0.
     */
    public void setStatus(String regName, String stationTag) {
        int index = parseRegisterIndex(regName);
        if (isIntRegister(regName)) {
            if (index == 0) {
                return;
            }
            intStatus[index] = stationTag;
        } else {
            fpStatus[index] = stationTag;
        }
    }

    /**
     * Clears {@code regName}'s mapping only if it currently points to {@code stationTag}.
     *
     * <p>This enforces WAW safety: if a younger instruction already overwrote the register's
     * mapping with a newer tag, the older producer does not clear it.
     */
    public boolean clearIfMatches(String regName, String stationTag) {
        if (stationTag == null) {
            return false;
        }
        int index = parseRegisterIndex(regName);
        if (isIntRegister(regName)) {
            if (index != 0 && stationTag.equals(intStatus[index])) {
                intStatus[index] = null;
                return true;
            }
            return false;
        }
        if (stationTag.equals(fpStatus[index])) {
            fpStatus[index] = null;
            return true;
        }
        return false;
    }

    /**
     * Clears every register whose current producer tag equals {@code stationTag} (on CDB write-back)
     * and returns the names of all registers that were cleared (e.g. {@code "F2"}, {@code "R1"}).
     */
    public List<String> clearByTag(String stationTag) {
        List<String> cleared = new ArrayList<>();
        if (stationTag == null) {
            return cleared;
        }
        for (int i = 1; i < REGISTER_COUNT; i++) {
            if (stationTag.equals(intStatus[i])) {
                intStatus[i] = null;
                cleared.add("R" + i);
            }
        }
        for (int i = 0; i < REGISTER_COUNT; i++) {
            if (stationTag.equals(fpStatus[i])) {
                fpStatus[i] = null;
                cleared.add("F" + i);
            }
        }
        return cleared;
    }

    /** Replaces all register mappings with a copy of {@code checkpoint} (used on misprediction flush). */
    public void restoreFrom(RegisterStatusTable checkpoint) {
        if (checkpoint == null) {
            throw new IllegalArgumentException("Checkpoint must not be null.");
        }
        System.arraycopy(checkpoint.intStatus, 0, this.intStatus, 0, REGISTER_COUNT);
        System.arraycopy(checkpoint.fpStatus, 0, this.fpStatus, 0, REGISTER_COUNT);
        this.intStatus[0] = null;
    }

    public void clearAll() {
        Arrays.fill(intStatus, null);
        Arrays.fill(fpStatus, null);
    }

    /** Deep copy for branch checkpoints and cycle snapshots. */
    public RegisterStatusTable copy() {
        return new RegisterStatusTable(this);
    }

    /** Returns a 32-element array using {@code ""} for ready registers, matching {@code SimulationSnapshot}. */
    public String[] toIntStatusArray() {
        String[] result = new String[REGISTER_COUNT];
        for (int i = 0; i < REGISTER_COUNT; i++) {
            result[i] = intStatus[i] == null ? "" : intStatus[i];
        }
        return result;
    }

    /** Returns a 32-element array using {@code ""} for ready registers, matching {@code SimulationSnapshot}. */
    public String[] toFpStatusArray() {
        String[] result = new String[REGISTER_COUNT];
        for (int i = 0; i < REGISTER_COUNT; i++) {
            result[i] = fpStatus[i] == null ? "" : fpStatus[i];
        }
        return result;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("RegisterStatusTable{");
        boolean first = true;
        for (int i = 1; i < REGISTER_COUNT; i++) {
            if (intStatus[i] != null) {
                if (!first) sb.append(", ");
                sb.append("R").append(i).append("=").append(intStatus[i]);
                first = false;
            }
        }
        for (int i = 0; i < REGISTER_COUNT; i++) {
            if (fpStatus[i] != null) {
                if (!first) sb.append(", ");
                sb.append("F").append(i).append("=").append(fpStatus[i]);
                first = false;
            }
        }
        return sb.append("}").toString();
    }
}
