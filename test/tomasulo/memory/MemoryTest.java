package tomasulo.memory;

/** Plain-Java tests for Memory. Run main; it throws on the first failure. */
public class MemoryTest {
    private static final int SIZE = 1024;

    public static void main(String[] args) {
        startsZeroed();
        intRoundTrip();
        longRoundTrip();
        floatRoundTrip();
        doubleRoundTrip();
        storesLittleEndian();
        neighbouringValuesDoNotOverlap();
        lastValidAddressWorks();
        outOfBoundsThrows();
        rejectsNonPositiveSize();
        preloadDoublesFillsConsecutiveSlots();
        copyIsDeep();
        initialDataHoldsTenDoubles();
        initialDataUsesEightLittleEndianBytesEach();
        initialDataLeavesTheRestZero();
        storeOverInitialDataChangesItsBytes();
        initialDataNeedsEightyBytes();
        System.out.println("All Memory tests passed.");
    }

    private static final double[] CLARIFICATION_VALUES = {4.0, 2.0, 3.0, 6.0, 5.0, 10.0, 7.0, 8.0, 9.0, 9.0};

    static void initialDataHoldsTenDoubles() {
        Memory memory = Memory.withInitialData(SIZE);
        check(memory.size() == SIZE, "size should be " + SIZE);
        for (int i = 0; i < CLARIFICATION_VALUES.length; i++) {
            check(memory.readDouble(i * 8) == CLARIFICATION_VALUES[i],
                    "address " + (i * 8) + " should hold " + CLARIFICATION_VALUES[i]);
        }
    }

    static void initialDataUsesEightLittleEndianBytesEach() {
        Memory memory = Memory.withInitialData(SIZE);
        for (int i = 0; i < CLARIFICATION_VALUES.length; i++) {
            check(bytesAt(memory, i * 8) == Double.doubleToLongBits(CLARIFICATION_VALUES[i]),
                    "bytes " + (i * 8) + ".." + (i * 8 + 7) + " should be the IEEE-754 bits of " + CLARIFICATION_VALUES[i]);
        }
        // 4.0 = 0x4010000000000000: the low seven bytes are 0 and the sign/exponent byte comes last.
        check(memory.getByte(7) == 0x40 && memory.getByte(6) == 0x10 && memory.getByte(0) == 0,
                "4.0 should be stored little-endian at addresses 0..7");
    }

    static void initialDataLeavesTheRestZero() {
        Memory memory = Memory.withInitialData(SIZE);
        for (int address = 80; address < SIZE; address++) {
            check(memory.getByte(address) == 0, "address " + address + " should start at 0");
        }
    }

    static void storeOverInitialDataChangesItsBytes() {
        // The clarification's example: S.D of 6.0 to address 16 replaces 3.00.
        Memory memory = Memory.withInitialData(SIZE);
        memory.writeDouble(16, 6.0);
        check(bytesAt(memory, 16) == 0x4018000000000000L, "bytes 16..23 should hold the bits of 6.0");
        check(memory.readDouble(8) == 2.0 && memory.readDouble(24) == 6.0, "neighbouring values must not change");
    }

    static void initialDataNeedsEightyBytes() {
        check(Memory.withInitialData(80).readDouble(72) == 9.0, "80 bytes should be enough for the ten doubles");
        expectThrows(() -> Memory.withInitialData(79), "Memory.withInitialData(79)");
    }

    /** Reads 8 bytes one at a time, lowest address = lowest byte, without going through readDouble. */
    private static long bytesAt(Memory memory, int address) {
        long bits = 0;
        for (int k = 7; k >= 0; k--) {
            bits = (bits << 8) | (memory.getByte(address + k) & 0xFF);
        }
        return bits;
    }

    static void copyIsDeep() {
        Memory original = new Memory(SIZE);
        original.writeDouble(0, 1.5);
        Memory copy = original.copy();
        check(copy.size() == SIZE && copy.readDouble(0) == 1.5, "the copy should hold the same bytes");

        copy.writeDouble(0, 9.0);
        check(original.readDouble(0) == 1.5, "changing the copy must not change the original");
        original.writeInt(100, 7);
        check(copy.readInt(100) == 0, "changing the original must not change the copy");
    }

    static void startsZeroed() {
        Memory memory = new Memory(SIZE);
        check(memory.size() == SIZE, "size should be " + SIZE);
        check(memory.readLong(0) == 0 && memory.readLong(SIZE - 8) == 0, "memory should start at 0");
    }

    static void intRoundTrip() {
        Memory memory = new Memory(SIZE);
        memory.writeInt(8, 42);
        check(memory.readInt(8) == 42, "readInt(8) should be 42");
        memory.writeInt(8, -7);
        check(memory.readInt(8) == -7, "readInt(8) should be -7");
    }

    static void longRoundTrip() {
        Memory memory = new Memory(SIZE);
        memory.writeLong(16, 1L << 40);
        check(memory.readLong(16) == 1L << 40, "readLong(16) should be 2^40");
    }

    static void floatRoundTrip() {
        Memory memory = new Memory(SIZE);
        memory.writeFloat(4, 1.5f);
        check(memory.readFloat(4) == 1.5f, "readFloat(4) should be 1.5");
    }

    static void doubleRoundTrip() {
        Memory memory = new Memory(SIZE);
        memory.writeDouble(16, 3.5);
        check(memory.readDouble(16) == 3.5, "readDouble(16) should be 3.5");
    }

    static void storesLittleEndian() {
        Memory memory = new Memory(SIZE);
        memory.writeInt(0, 0x01020304);
        check(memory.getByte(0) == 0x04 && memory.getByte(3) == 0x01, "lowest byte should be stored first");
    }

    static void neighbouringValuesDoNotOverlap() {
        Memory memory = new Memory(SIZE);
        memory.writeDouble(0, 1.0);
        memory.writeDouble(8, 2.0);
        check(memory.readDouble(0) == 1.0 && memory.readDouble(8) == 2.0, "adjacent doubles should not overlap");
    }

    static void lastValidAddressWorks() {
        Memory memory = new Memory(SIZE);
        memory.writeDouble(SIZE - 8, 9.25);
        check(memory.readDouble(SIZE - 8) == 9.25, "an 8-byte value ending at the last byte should work");
    }

    static void outOfBoundsThrows() {
        Memory memory = new Memory(SIZE);
        expectThrows(() -> memory.readInt(-1), "readInt(-1)");
        expectThrows(() -> memory.readInt(SIZE - 2), "readInt(size - 2)");
        expectThrows(() -> memory.writeDouble(SIZE, 1.0), "writeDouble(size)");
        expectThrows(() -> memory.readLong(Integer.MAX_VALUE), "readLong(Integer.MAX_VALUE)");
        expectThrows(() -> memory.getByte(SIZE), "getByte(size)");
    }

    static void rejectsNonPositiveSize() {
        expectThrows(() -> new Memory(0), "new Memory(0)");
    }

    static void preloadDoublesFillsConsecutiveSlots() {
        Memory memory = new Memory(SIZE);
        memory.preloadDoubles(0, 1.0, 2.0, 3.0, 4.0);
        check(memory.readDouble(0) == 1.0 && memory.readDouble(24) == 4.0, "preload should fill 0, 8, 16, 24");
        expectThrows(() -> memory.preloadDoubles(SIZE - 8, 1.0, 2.0), "preload past the end");
    }

    private static void expectThrows(Runnable action, String description) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError(description + " should throw IllegalArgumentException");
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
