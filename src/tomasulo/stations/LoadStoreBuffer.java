package tomasulo.stations;
import tomasulo.memory.Cache;
import tomasulo.memory.Memory;
public class LoadStoreBuffer extends ReservationStation {
    int offset;
    LoadStoreBuffer(String tag) {
        super(tag);
    }

    public int getOffset() { return offset; }
    public void setOffset(int offset) { this.offset = offset; }

    @Override
    public void clear() {
        super.clear();
        offset = 0;
    }

    public Long effectiveAddress() {
        if (qj != null || vj == null) {
            return null;
        }

        return vj.longValue() + offset;
    }
    private boolean isStore() {
        return op != null && op.startsWith("S");
    }

    boolean canAccessMemory(LoadStoreBuffer... buffers) {
        return canAccessMemory(java.util.Arrays.asList(buffers));
    }

    boolean canAccessMemory(Iterable<LoadStoreBuffer> buffers) {
        Long address = effectiveAddress();
        if (!busy || address == null) {
            return false;
        }

        if (isStore() && (qk != null || vk == null)) {
            return false;
        }

        for (LoadStoreBuffer older : buffers) {
            if (!older.busy || older.issueOrder >= issueOrder) {
                continue;
            }

            if (!isStore() && !older.isStore()) {
                continue;
            }

            Long olderAddress = older.effectiveAddress();
            if (olderAddress == null || address.equals(olderAddress)) {
                return false;
            }
        }

        return true;
    }
    private int accessSize() {
        switch (op) {
            case "LW":
            case "SW":
            case "L.S":
            case "S.S":
                return 4;

            case "LD":
            case "SD":
            case "L.D":
            case "S.D":
                return 8;

            default:
                throw new IllegalStateException("Unsupported memory opcode: " + op);}
        }
        private int checkedAddress(Memory memory, int size) {
            Long address = effectiveAddress();

            if (address == null) {
                throw new IllegalStateException("Effective address is still pending.");
            }

            if (address < 0 || address > (long) memory.size() - size) {
                throw new IllegalArgumentException("Memory access out of range at " + address);
            }

            return address.intValue();
        }

        public int startMemoryAccess(Cache cache, Memory memory, int cycle) {
            int size = accessSize();
            int address = checkedAddress(memory, size);

            return cache.access(address, size, isStore(), cycle).getCycles();
        }
        public Number completeMemoryAccess(Memory memory) {
            int address = checkedAddress(memory, accessSize());

            switch (op) {
                case "LW":
                    return (long) memory.readInt(address);
                case "LD":
                    return memory.readLong(address);
                case "L.S":
                    return memory.readFloat(address);
                case "L.D":
                    return memory.readDouble(address);
                case "SW":
                    memory.writeInt(address, vk.intValue());
                    return null;
                case "SD":
                    memory.writeLong(address, vk.longValue());
                    return null;
                case "S.S":
                    memory.writeFloat(address, vk.floatValue());
                    return null;
                case "S.D":
                    memory.writeDouble(address, vk.doubleValue());
                    return null;
                default:
                    throw new IllegalStateException("Unsupported memory opcode: " + op);
            }
        }

    public static void main(String[] args) {
        LoadStoreBuffer store = new LoadStoreBuffer("Store1");
        store.busy = true;
        store.op = "S.D";
        store.issueOrder = 1;
        store.vj = 32L;
        store.vk = 5.0;

        LoadStoreBuffer load = new LoadStoreBuffer("Load1");
        load.busy = true;
        load.op = "L.D";
        load.issueOrder = 2;
        load.vj = 32L;

        System.out.println("Same address: " + load.canAccessMemory(store));

        load.offset = 8;
        System.out.println("Different addresses: " + load.canAccessMemory(store));

        load.offset = 0;
        store.busy = false; // Simulate the older store completing.
        System.out.println("After store completes: " + load.canAccessMemory(store));
        tomasulo.memory.SimConfig config = new tomasulo.memory.SimConfig();
        Cache cache = new Cache(config);
        Memory memory = new Memory(config.getMemorySize());
        memory.writeDouble(32, 2.0);

        LoadStoreBuffer testStore = new LoadStoreBuffer("Store1");
        testStore.busy = true;
        testStore.op = "S.D";
        testStore.vj = 32L;
        testStore.vk = 5.0;

        int cacheCycles = testStore.startMemoryAccess(cache, memory, 1);
        System.out.println("Cold store cache cycles: " + cacheCycles);
        System.out.println("Before completion: " + memory.readDouble(32));

        testStore.completeMemoryAccess(memory);
        System.out.println("After completion: " + memory.readDouble(32));
        System.out.println("Warm load cache cycles: "
                + load.startMemoryAccess(cache, memory, 20));
        System.out.println("Loaded value: " + load.completeMemoryAccess(memory));
    }
}