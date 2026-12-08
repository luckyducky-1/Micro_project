package tomasulo.execution;

import tomasulo.issue.RegisterFileView;
import tomasulo.memory.SimConfig;

/**
 * The integer (R0-R31) and floating-point (F0-F31) register files.
 * R0 is always 0: writes to it are ignored.
 */
public class RegisterFile implements RegisterFileView, ExecutionUnit.RegisterWriter {
    public static final int COUNT = 32;

    private final long[] ints = new long[COUNT];
    private final double[] fps = new double[COUNT];

    /** All registers start at 0. */
    public RegisterFile() {
    }

    /** Starts with the values the user entered (or preloaded) in the configuration. */
    public RegisterFile(SimConfig config) {
        for (int i = 1; i < COUNT; i++) {
            ints[i] = config.getIntRegister(i);
        }
        for (int i = 0; i < COUNT; i++) {
            fps[i] = config.getFpRegister(i);
        }
    }

    @Override
    public long getIntRegister(int index) {
        return ints[index];
    }

    @Override
    public double getFpRegister(int index) {
        return fps[index];
    }

    public void setIntRegister(int index, long value) {
        if (index != 0) {
            ints[index] = value;
        }
    }

    public void setFpRegister(int index, double value) {
        fps[index] = value;
    }

    /** Writes a value by register name, like "R3" or "F2". Used by the CDB. */
    @Override
    public void write(String register, Number value) {
        int index = Integer.parseInt(register.substring(1));
        char kind = Character.toUpperCase(register.charAt(0));
        if (kind == 'R') {
            setIntRegister(index, value.longValue());
        } else if (kind == 'F') {
            setFpRegister(index, value.doubleValue());
        } else {
            throw new IllegalArgumentException("Not a register: " + register);
        }
    }

    /** Copies of the values, for snapshots. */
    public long[] intValues() {
        return ints.clone();
    }

    public double[] fpValues() {
        return fps.clone();
    }

    public RegisterFile copy() {
        RegisterFile c = new RegisterFile();
        System.arraycopy(ints, 0, c.ints, 0, COUNT);
        System.arraycopy(fps, 0, c.fps, 0, COUNT);
        return c;
    }
}
