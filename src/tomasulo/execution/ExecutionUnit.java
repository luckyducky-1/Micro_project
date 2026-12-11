package tomasulo.execution;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import tomasulo.issue.BranchResolution;
import tomasulo.issue.BranchUnit;
import tomasulo.issue.InstructionQueue;
import tomasulo.issue.RegisterStatusTable;
import tomasulo.memory.Cache;
import tomasulo.memory.Memory;
import tomasulo.memory.SimConfig;
import tomasulo.stations.LoadStoreBuffer;
import tomasulo.stations.ReservationStation;
import tomasulo.stations.StationGroups;

/**
 * The execute and write-back (CDB) stages.
 *
 * Every cycle the loop calls writeBack() first and execute() second, as agreed on day 1.
 * So a value that goes on the bus in cycle t can be used by a waiting instruction from cycle t + 1.
 *
 * Bus rule: if several results are ready in the same cycle, the oldest instruction
 * (smallest issue order) gets the bus. The others wait and try again next cycle.
 */
public class ExecutionUnit {

    /** How the bus writes a result into the register file. */
    public interface RegisterWriter {
        void write(String register, Number value);
    }

    /** Cycle numbers of one instruction. null means it has not happened (yet). */
    public static class Timing {
        public Integer execStart;
        public Integer execEnd;
        public Integer writeBack;

        Timing copy() {
            Timing t = new Timing();
            t.execStart = execStart;
            t.execEnd = execEnd;
            t.writeBack = writeBack;
            return t;
        }
    }

    /** What went on the bus in one cycle. */
    public static class BusResult {
        public final String tag;
        public final Number value;
        public final long issueOrder;
        public final List<String> registersWritten;
        public final List<String> waiting; // tags that had a result but lost the bus

        BusResult(String tag, Number value, long issueOrder, List<String> registersWritten, List<String> waiting) {
            this.tag = tag;
            this.value = value;
            this.issueOrder = issueOrder;
            this.registersWritten = registersWritten;
            this.waiting = waiting;
        }
    }

    // An instruction that has started executing.
    private static class Running {
        long issueOrder;
        int cyclesLeft;
        boolean done;
        Number result;

        Running copy() {
            Running r = new Running();
            r.issueOrder = issueOrder;
            r.cyclesLeft = cyclesLeft;
            r.done = done;
            r.result = result;
            return r;
        }
    }

    /** At most this many loads and stores execute at the same time. Ready ones start oldest first. */
    public static final int MAX_MEMORY_ACCESSES = 2;

    private final SimConfig config;
    private final List<Long> waitingForMemory = new ArrayList<>(); // issue orders held back this cycle
    private final List<Long> waitingForCacheBlock = new ArrayList<>();
    private final Map<String, Running> running = new HashMap<>(); // by station tag
    private final Map<Long, Timing> timings = new HashMap<>();    // by issue order
    private final Set<String> gotOperandThisCycle = new HashSet<>();

    public ExecutionUnit(SimConfig config) {
        this.config = config;
    }

    /**
     * The CDB. Picks one finished result, sends it to every station and buffer waiting for it
     * and to the registers that expect it, then frees its station.
     * Returns null if nothing was ready.
     */
    public BusResult writeBack(int cycle, StationGroups stations, RegisterStatusTable regStatus,
                               BranchUnit branchUnit, RegisterWriter registers) {
        gotOperandThisCycle.clear();
        forgetFreedStations(stations);

        List<ReservationStation> ready = new ArrayList<>();
        for (ReservationStation s : allStations(stations)) {
            Running r = running.get(s.getTag());
            if (r != null && r.done && timings.get(r.issueOrder).execEnd < cycle) {
                ready.add(s);
            }
        }
        if (ready.isEmpty()) {
            return null;
        }

        // Oldest instruction first.
        ReservationStation winner = ready.get(0);
        for (ReservationStation s : ready) {
            if (s.getIssueOrder() < winner.getIssueOrder()) {
                winner = s;
            }
        }

        String tag = winner.getTag();
        Running r = running.remove(tag);

        for (ReservationStation s : allStations(stations)) {
            if (!s.isBusy()) {
                continue;
            }
            if (tag.equals(s.getQj())) {
                s.setVj(r.result);
                s.setQj(null);
                gotOperandThisCycle.add(s.getTag());
            }
            if (tag.equals(s.getQk())) {
                s.setVk(r.result);
                s.setQk(null);
                gotOperandThisCycle.add(s.getTag());
            }
        }

        // BranchUnit takes care of WAW (an older writer does not overwrite a renamed register).
        List<String> regs = branchUnit.onCdbBroadcast(tag, regStatus);
        for (String reg : regs) {
            registers.write(reg, r.result);
        }

        timings.get(r.issueOrder).writeBack = cycle;
        winner.clear();

        List<String> waiting = new ArrayList<>();
        for (ReservationStation s : ready) {
            if (s != winner) {
                waiting.add(s.getTag());
            }
        }
        return new BusResult(tag, r.result, r.issueOrder, regs, waiting);
    }

    /**
     * Starts every instruction whose operands are ready, counts down the running ones,
     * and finishes those that reach zero. Branch outcomes go to the BranchUnit.
     * Returns the branch resolution if a branch finished this cycle, otherwise null.
     */
    public BranchResolution execute(int cycle, StationGroups stations, RegisterStatusTable regStatus,
                                    BranchUnit branchUnit, InstructionQueue queue, Cache cache, Memory memory) {
        forgetFreedStations(stations);
        List<ReservationStation> all = allStations(stations);

        // Decide who starts before anything finishes, so the order we loop in doesn't matter.
        List<ReservationStation> starting = new ArrayList<>();
        for (ReservationStation s : all) {
            if (s.isBusy() && !running.containsKey(s.getTag())
                    && !gotOperandThisCycle.contains(s.getTag())
                    && branchUnit.canExecute(s)
                    && operandsReady(s, stations)) {
                starting.add(s);
            }
        }
        limitMemoryAccesses(starting, all);

        for (ReservationStation s : starting) {
            Running r = new Running();
            r.issueOrder = s.getIssueOrder();
            if (s instanceof LoadStoreBuffer) {
                // address calculation (the load/store latency, 0 by default), then the cache access
                int addressCycles = isStore(s.getOp()) ? config.getStoreLatency() : config.getLoadLatency();
                r.cyclesLeft = addressCycles
                        + ((LoadStoreBuffer) s).startMemoryAccess(cache, memory, cycle + addressCycles);
            } else {
                r.cyclesLeft = latency(s.getOp());
            }
            running.put(s.getTag(), r);

            Timing t = new Timing();
            t.execStart = cycle;
            timings.put(r.issueOrder, t);
        }

        List<ReservationStation> finished = new ArrayList<>();
        for (ReservationStation s : all) {
            Running r = running.get(s.getTag());
            if (r != null && !r.done) {
                r.cyclesLeft--;
                if (r.cyclesLeft == 0) {
                    r.done = true;
                    timings.get(r.issueOrder).execEnd = cycle;
                    finished.add(s);
                }
            }
        }

        BranchResolution resolution = null;
        for (ReservationStation s : finished) {
            Running r = running.get(s.getTag());
            String op = s.getOp();

            if (s instanceof LoadStoreBuffer) {
                Number loaded = ((LoadStoreBuffer) s).completeMemoryAccess(memory);
                if (isStore(op)) {
                    // stores don't use the bus, they are done once memory is written
                    running.remove(s.getTag());
                    s.clear();
                } else {
                    r.result = loaded;
                }
            } else if (op.equals("BNE") || op.equals("BEQ")) {
                boolean taken = BranchUnit.evaluate(op, s.getVj(), s.getVk());
                running.remove(s.getTag());
                resolution = branchUnit.resolveBranch(s.getTag(), taken, stations, regStatus, queue);
                s.clear();
            } else {
                r.result = compute(op, s.getVj(), s.getVk());
            }
        }
        return resolution;
    }

    /**
     * Keeps at most MAX_MEMORY_ACCESSES loads and stores executing. A load or store counts from its first
     * execution cycle to its last (address calculation and cache access); a finished load waiting for the bus
     * and a store still waiting for its value do not count. Ready ones are considered oldest first and may only use blocks not already active.
     */
    private void limitMemoryAccesses(List<ReservationStation> starting, List<ReservationStation> all) {
        waitingForMemory.clear();
        waitingForCacheBlock.clear();
        List<LoadStoreBuffer> active = new ArrayList<>();
        for (ReservationStation s : all) {
            Running r = running.get(s.getTag());
            if (s instanceof LoadStoreBuffer && r != null && !r.done) {
                active.add((LoadStoreBuffer) s);
            }
        }
        List<LoadStoreBuffer> memoryReady = new ArrayList<>();
        for (ReservationStation s : starting) {
            if (s instanceof LoadStoreBuffer) {
                memoryReady.add((LoadStoreBuffer) s);
            }
        }
        memoryReady.sort(Comparator.comparingLong(ReservationStation::getIssueOrder));
        for (LoadStoreBuffer candidate : memoryReady) {
            if (active.size() >= MAX_MEMORY_ACCESSES) {
                starting.remove(candidate);
                waitingForMemory.add(candidate.getIssueOrder());
            } else if (sharesActiveBlock(candidate, active)) {
                starting.remove(candidate);
                waitingForCacheBlock.add(candidate.getIssueOrder());
            } else {
                active.add(candidate);
            }
        }
    }

    private boolean sharesActiveBlock(LoadStoreBuffer candidate, List<LoadStoreBuffer> active) {
        int blockSize = config.getBlockSize();
        long address = candidate.effectiveAddress();
        long first = Math.floorDiv(address, blockSize);
        long last = Math.floorDiv(address + candidate.accessSize() - 1L, blockSize);

        for (LoadStoreBuffer other : active) {
            long otherAddress = other.effectiveAddress();
            long otherFirst = Math.floorDiv(otherAddress, blockSize);
            long otherLast = Math.floorDiv(otherAddress + other.accessSize() - 1L, blockSize);
            if (first <= otherLast && otherFirst <= last) {
                return true;
            }
        }
        return false;
    }

    /** Issue orders of the loads and stores that were ready but had to wait for a free memory slot this cycle. */
    public List<Long> waitingForMemory() {
        return new ArrayList<>(waitingForMemory);
    }

    public List<Long> waitingForCacheBlock() {
        return new ArrayList<>(waitingForCacheBlock);
    }

    private boolean operandsReady(ReservationStation s, StationGroups stations) {
        if (s instanceof LoadStoreBuffer) {
            // address known, store value ready, and no clash with older loads/stores
            return stations.canStartMemoryAccess((LoadStoreBuffer) s);
        }
        return s.getQj() == null && s.getQk() == null && s.getVj() != null && s.getVk() != null;
    }

    private int latency(String op) {
        switch (op) {
            case "ADD.D":
            case "SUB.D":
            case "ADD.S":
            case "SUB.S":
                return config.getFpAddLatency();
            case "MUL.D":
            case "MUL.S":
                return config.getFpMulLatency();
            case "DIV.D":
            case "DIV.S":
                return config.getFpDivLatency();
            case "ADDI":
            case "SUBI":
                return config.getIntAluLatency();
            case "BNE":
            case "BEQ":
                return config.getBranchLatency();
            default:
                throw new IllegalStateException("No latency for " + op);
        }
    }

    static Number compute(String op, Number a, Number b) {
        switch (op) {
            case "ADD.D": return a.doubleValue() + b.doubleValue();
            case "SUB.D": return a.doubleValue() - b.doubleValue();
            case "MUL.D": return a.doubleValue() * b.doubleValue();
            case "DIV.D": return a.doubleValue() / b.doubleValue();
            // single precision: do the math in float, keep it as a double for the register file
            case "ADD.S": return (double) (a.floatValue() + b.floatValue());
            case "SUB.S": return (double) (a.floatValue() - b.floatValue());
            case "MUL.S": return (double) (a.floatValue() * b.floatValue());
            case "DIV.S": return (double) (a.floatValue() / b.floatValue());
            case "ADDI": return a.longValue() + b.longValue();
            case "SUBI": return a.longValue() - b.longValue();
            default:
                throw new IllegalStateException("Can't execute " + op);
        }
    }

    private static boolean isStore(String op) {
        return op.equals("SW") || op.equals("SD") || op.equals("S.S") || op.equals("S.D");
    }

    private static List<ReservationStation> allStations(StationGroups stations) {
        List<ReservationStation> all = new ArrayList<>();
        all.addAll(stations.fpAddStations.entries());
        all.addAll(stations.fpMulDivStations.entries());
        all.addAll(stations.integerStations.entries());
        all.addAll(stations.loadBuffers.entries());
        all.addAll(stations.storeBuffers.entries());
        return all;
    }

    // A station can be cleared by someone else (a branch flush). Drop anything we still have for it.
    private void forgetFreedStations(StationGroups stations) {
        Map<String, ReservationStation> byTag = new HashMap<>();
        for (ReservationStation s : allStations(stations)) {
            byTag.put(s.getTag(), s);
        }
        running.entrySet().removeIf(e -> {
            ReservationStation s = byTag.get(e.getKey());
            return s == null || !s.isBusy() || s.getIssueOrder() != e.getValue().issueOrder;
        });
    }

    /** Cycles left for the instruction in this station, or null if it hasn't started. For the GUI. */
    public Integer cyclesLeft(String tag) {
        Running r = running.get(tag);
        return r == null ? null : r.cyclesLeft;
    }

    /** Execute and write-back cycles of an instruction, or null if it never started executing. */
    public Timing timing(long issueOrder) {
        return timings.get(issueOrder);
    }

    /** Copy for the per-cycle snapshots (step back). */
    public ExecutionUnit copy() {
        ExecutionUnit c = new ExecutionUnit(config);
        for (Map.Entry<String, Running> e : running.entrySet()) {
            c.running.put(e.getKey(), e.getValue().copy());
        }
        for (Map.Entry<Long, Timing> e : timings.entrySet()) {
            c.timings.put(e.getKey(), e.getValue().copy());
        }
        c.gotOperandThisCycle.addAll(gotOperandThisCycle);
        return c;
    }
}
