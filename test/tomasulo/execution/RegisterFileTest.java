package tomasulo.execution;

import static tomasulo.testutil.Check.check;
import static tomasulo.testutil.Check.equal;

import tomasulo.memory.SimConfig;

/** Tests for the register files. Run main. */
public class RegisterFileTest {

    public static void main(String[] args) {
        startsAtZero();
        preloadsFromTheConfiguration();
        r0IsAlwaysZero();
        writesByName();
        copiesAreIndependent();
        System.out.println("All RegisterFile tests passed.");
    }

    static void startsAtZero() {
        RegisterFile r = new RegisterFile();
        for (int i = 0; i < RegisterFile.COUNT; i++) {
            check(r.getIntRegister(i) == 0 && r.getFpRegister(i) == 0.0, "register " + i + " starts at 0");
        }
    }

    static void preloadsFromTheConfiguration() {
        SimConfig c = new SimConfig();
        c.setIntRegister(31, -4);
        c.setFpRegister(0, 1.5);
        c.setFpRegister(31, 2.25);
        RegisterFile r = new RegisterFile(c);
        equal(-4L, r.getIntRegister(31), "R31");
        equal(1.5, r.getFpRegister(0), "F0");
        equal(2.25, r.getFpRegister(31), "F31");
    }

    static void r0IsAlwaysZero() {
        SimConfig c = new SimConfig();
        c.setIntRegister(0, 9); // the GUI blocks this, but the register file must not trust it
        RegisterFile r = new RegisterFile(c);
        equal(0L, r.getIntRegister(0), "R0 ignores the preload");
        r.setIntRegister(0, 5);
        r.write("R0", 5L);
        equal(0L, r.getIntRegister(0), "R0 ignores writes");
    }

    static void writesByName() {
        RegisterFile r = new RegisterFile();
        r.write("R3", 24L);
        r.write("F2", 3.5);
        r.write("f4", 1.0f); // single precision result
        equal(24L, r.getIntRegister(3), "R3");
        equal(3.5, r.getFpRegister(2), "F2");
        equal(1.0, r.getFpRegister(4), "F4");
        try {
            r.write("X1", 1);
            throw new AssertionError("X1 is not a register");
        } catch (IllegalArgumentException expected) {
            // fine
        }
    }

    static void copiesAreIndependent() {
        RegisterFile r = new RegisterFile();
        r.write("R1", 1L);
        RegisterFile c = r.copy();
        long[] values = r.intValues();
        r.write("R1", 2L);
        values[1] = 99;
        equal(1L, c.getIntRegister(1), "the copy keeps the old value");
        equal(2L, r.getIntRegister(1), "the original changed");
    }
}
