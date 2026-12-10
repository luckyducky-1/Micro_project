package tomasulo.pipeline;

import java.util.ArrayList;
import java.util.List;

import tomasulo.api.SimMode;
import tomasulo.api.SimulationEngine;
import tomasulo.api.SimulationException;
import tomasulo.api.SimulationSnapshot;
import tomasulo.api.SimulationSnapshot.CdbBroadcast;
import tomasulo.api.SimulationSnapshot.StationGroupView;
import tomasulo.api.SimulationSnapshot.StationRow;
import tomasulo.api.SimulationSnapshot.TimingRow;
import tomasulo.issue.BranchUnit;
import tomasulo.issue.Instruction;
import tomasulo.memory.AccessResult;
import tomasulo.memory.Cache;
import tomasulo.memory.Memory;
import tomasulo.memory.SimConfig;
import tomasulo.parser.IsaTable;
import tomasulo.parser.ParsedProgram;
import tomasulo.parser.ProgramParser;

/**
 * The regular (in-order) pipeline: the same program, latencies and cache as the Tomasulo mode, but nothing runs out
 * of order. It fills the same timing table (issue, execute start, execute end, write-back), so both modes can be
 * compared cycle by cycle.
 *
 * <h3>The rules</h3>
 * Every cycle runs write-back, then execute, then issue (the same order as the Tomasulo engine).
 * <ol>
 *   <li><b>Issue.</b> One instruction per cycle, in program order, into a single issue slot. The slot must be empty:
 *       an instruction that cannot start executing holds the slot and everything behind it waits. (The previous
 *       instruction may start executing in the same cycle the next one issues.) After a {@code BNE}/{@code BEQ}
 *       nothing issues until the branch has finished executing, because there is no prediction; the next
 *       instruction, from the target or the fall-through, issues the cycle after the branch ends.</li>
 *   <li><b>Start.</b> The instruction in the issue slot starts executing in the first cycle that is after its issue
 *       cycle and in which: (a) every source value is available (RAW stall). Results are <em>forwarded</em>: a
 *       dependent instruction does not wait for the register write-back, it may start the cycle after the producer
 *       finished executing and takes the value straight from it, and (b) for a load or
 *       store, the memory port is free: the previous load or store has finished executing in an earlier cycle.
 *       Because of the single slot, instructions always <em>start</em> in program order.</li>
 *   <li><b>Execute.</b> Arithmetic, integer and branch instructions take their configured latency. A load or store
 *       takes its load/store latency (address calculation, 0 by default) plus what the cache returns (hit latency,
 *       plus the miss penalty per missing block), exactly as in the Tomasulo mode. The cycle in which an instruction starts is its first execution cycle. Functional units are
 *       pipelined, so independent instructions may overlap in execution.</li>
 *   <li><b>Write-back.</b> One register write per cycle, in program order: an instruction writes its register in the
 *       first cycle after it finished executing in which every older register-writing instruction has already
 *       written. Stores and branches do not write registers and have no write-back cycle. In-order write-back
 *       means WAR and WAW hazards cannot happen, and no renaming is needed.</li>
 * </ol>
 * Operands are read when the instruction starts executing, from the register file or forwarded from a producer that
 * has finished but not written back yet. Results are computed when an instruction finishes.
 */
public class RegularPipelineEngine implements SimulationEngine {
    /** A program that runs this long is assumed to loop forever. */
    static final int MAX_CYCLES = 100_000;
    private static final int QUEUE_PREVIEW = 8;

    /** One dynamic instruction: one fetch of one static instruction (so a loop body appears once per iteration). */
    private static final class Dyn {
        final Instruction in;
        final IsaTable.Entry entry;
        final int index;
        final int iteration;
        final int order;
        final boolean writesRegister;
        final List<Dyn> producers = new ArrayList<>();
        Integer issue;
        Integer execStart;
        Integer execEnd;
        Integer writeBack;
        int remaining;
        Long address;
        Number vj;
        Number vk;
        Number result;

        Dyn(Instruction in, int index, int iteration, int order) {
            this.in = in;
            this.entry = IsaTable.lookup(in.getOpcode());
            this.index = index;
            this.iteration = iteration;
            this.order = order;
            this.writesRegister = entry.writesRegister();
        }

        String tag() {
            return "I" + order;
        }

        boolean running() {
            return execStart != null && execEnd == null;
        }

    }

    /** The cycle limit for this engine; tests lower it. */
    int maxCycles = MAX_CYCLES;
    private SimConfig config = new SimConfig();
    private ParsedProgram program;
    private Cache cache;
    private Memory memory;
    private long[] intRegs = new long[SimulationSnapshot.REGISTER_COUNT];
    private double[] fpRegs = new double[SimulationSnapshot.REGISTER_COUNT];
    private final List<Dyn> dyns = new ArrayList<>();
    private int[] fetchCount;
    private Dyn waiting;
    private Dyn pendingBranch;
    private int pc;
    private int cycle;
    private int fetchResumeCycle = 1;
    private boolean loaded;
    private CdbBroadcast cdb;
    private final List<String> cdbWaiting = new ArrayList<>();
    private final List<String> events = new ArrayList<>();

    @Override
    public void load(SimConfig config, String programText, SimMode mode) {
        List<String> errors = config.validate();
        if (!errors.isEmpty()) {
            throw new SimulationException("Invalid configuration: " + String.join(" ", errors));
        }
        ParsedProgram parsed = ProgramParser.parse(programText);

        this.config = config;
        this.program = parsed;
        this.cache = new Cache(config);
        try {
            this.memory = Memory.withInitialData(config.getMemorySize());
        } catch (IllegalArgumentException ex) {
            throw new SimulationException("Memory size " + config.getMemorySize() + " is too small: the initial data "
                    + "needs at least 80 bytes.");
        }
        this.intRegs = new long[SimulationSnapshot.REGISTER_COUNT];
        this.fpRegs = new double[SimulationSnapshot.REGISTER_COUNT];
        for (int i = 0; i < SimulationSnapshot.REGISTER_COUNT; i++) {
            intRegs[i] = i == 0 ? 0 : config.getIntRegister(i);
            fpRegs[i] = config.getFpRegister(i);
        }
        dyns.clear();
        fetchCount = new int[parsed.size()];
        waiting = null;
        pendingBranch = null;
        pc = 0;
        cycle = 0;
        fetchResumeCycle = 1;
        cdb = null;
        cdbWaiting.clear();
        events.clear();
        loaded = true;
    }

    @Override
    public SimulationSnapshot snapshot() {
        requireLoaded();
        SimulationSnapshot.Builder b = SimulationSnapshot.builder()
                .cycle(cycle).mode(SimMode.REGULAR_PIPELINE).finished(isFinished())
                .intRegisters(intRegs.clone()).fpRegisters(fpRegs.clone())
                .cdb(cdb).cache(cache.copy()).memory(memory.copy());

        for (Dyn d : dyns) {
            b.addTiming(new TimingRow(d.in.getText(), d.iteration, d.issue, d.execStart, d.execEnd, d.writeBack));
        }
        b.addGroup(new StationGroupView("Pipeline", pipelineRows()));
        for (int i = pc; i < Math.min(program.size(), pc + QUEUE_PREVIEW); i++) {
            b.addQueue(program.getInstructions().get(i).getText());
        }
        String[] intStatus = emptyStatus();
        String[] fpStatus = emptyStatus();
        for (Dyn d : dyns) {
            if (d.writesRegister && d.writeBack == null) {
                String dest = d.in.getDest();
                int n = Integer.parseInt(dest.substring(1));
                if (dest.charAt(0) == 'R') {
                    if (n != 0) {
                        intStatus[n] = d.tag();
                    }
                } else {
                    fpStatus[n] = d.tag();
                }
            }
        }
        b.intStatus(intStatus).fpStatus(fpStatus);
        for (String tag : cdbWaiting) {
            b.addCdbWaiting(tag);
        }
        for (String e : events) {
            b.addEvent(e);
        }
        return b.build();
    }

    @Override
    public SimulationSnapshot step() {
        requireLoaded();
        if (isFinished()) {
            return snapshot();
        }
        if (cycle >= maxCycles) {
            throw new SimulationException("The program did not finish after " + maxCycles
                    + " cycles. Check that its loop can end.");
        }
        cycle++;
        events.clear();
        cdb = null;
        cdbWaiting.clear();

        writeBack();
        execute();
        issue();
        return snapshot();
    }

    @Override
    public boolean isFinished() {
        requireLoaded();
        if (pc < program.size() || pendingBranch != null || waiting != null) {
            return false;
        }
        for (Dyn d : dyns) {
            if (d.execEnd == null || (d.writesRegister && d.writeBack == null)) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ the three stages

    /** One register write per cycle, oldest instruction first, only once that instruction has finished executing. */
    private void writeBack() {
        Dyn next = null;
        for (Dyn d : dyns) {
            if (d.writesRegister && d.writeBack == null) {
                next = d;
                break;
            }
        }
        if (next != null && next.execEnd != null && next.execEnd < cycle) {
            next.writeBack = cycle;
            String dest = next.in.getDest();
            int n = Integer.parseInt(dest.substring(1));
            if (dest.charAt(0) == 'R') {
                if (n != 0) {
                    intRegs[n] = next.result.longValue();
                }
            } else {
                fpRegs[n] = next.result.doubleValue();
            }
            cdb = new CdbBroadcast(next.tag(), format(next.result), next.in.getText());
            events.add(next.tag() + " writes " + format(next.result) + " to " + dest + ".");
        }
        for (Dyn d : dyns) {
            if (d.writesRegister && d.writeBack == null && d.execEnd != null && d.execEnd < cycle) {
                cdbWaiting.add(d.tag());
                events.add(d.tag() + " has finished but waits for an older instruction to write back first.");
            }
        }
    }

    private void execute() {
        if (waiting != null && waiting.issue < cycle) {
            String why = stallReason(waiting);
            if (why == null) {
                start(waiting);
                waiting = null;
            } else {
                events.add(waiting.tag() + " (" + waiting.in.getText() + ") cannot start: " + why + ".");
            }
        }
        for (Dyn d : dyns) {
            if (d.running()) {
                d.remaining--;
                if (d.remaining == 0) {
                    finish(d);
                }
            }
        }
    }

    private void issue() {
        if (pc >= program.size()) {
            return;
        }
        if (pendingBranch != null) {
            events.add("Issue stalls: no prediction in this mode, so it waits for branch " + pendingBranch.tag()
                    + " to finish.");
            return;
        }
        if (cycle < fetchResumeCycle) {
            return;
        }
        if (waiting != null) {
            events.add("Issue stalls: " + waiting.tag() + " is still in the issue slot.");
            return;
        }
        Instruction in = program.getInstructions().get(pc);
        Dyn d = new Dyn(in, pc, ++fetchCount[pc], dyns.size() + 1);
        d.issue = cycle;
        addProducer(d, in.getSrc1());
        addProducer(d, in.getSrc2());
        dyns.add(d);
        waiting = d;
        if (in.isBranch()) {
            pendingBranch = d;
        }
        pc++;
        events.add(d.tag() + " (" + in.getText() + ") issued.");
    }

    /** The youngest older instruction that writes this register must have written back before d may start. */
    private void addProducer(Dyn d, String reg) {
        if (reg == null || reg.equals("R0")) {
            return;
        }
        for (int i = dyns.size() - 1; i >= 0; i--) {
            Dyn older = dyns.get(i);
            if (older.writesRegister && reg.equals(older.in.getDest())) {
                if (!d.producers.contains(older)) {
                    d.producers.add(older);
                }
                return;
            }
        }
    }

    /** Null if d may start now; otherwise the reason it cannot. */
    private String stallReason(Dyn d) {
        for (Dyn p : d.producers) {
            if (p.execEnd == null || p.execEnd >= cycle) {
                return "it needs " + p.in.getDest() + " from " + p.tag() + ", which has not finished executing yet";
            }
        }
        if (d.entry.isMemory()) {
            for (Dyn other : dyns) {
                if (other != d && other.entry.isMemory() && other.running()) {
                    return "the memory port is busy with " + other.tag();
                }
            }
        }
        return null;
    }

    private void start(Dyn d) {
        d.execStart = cycle;
        d.vj = operand(d, d.in.getSrc1());
        d.vk = operand(d, d.in.getSrc2());
        int latency;
        if (d.entry.isMemory()) {
            long address = d.vj.longValue() + d.in.getImmediate();
            int size = d.entry.getDataSizeBytes();
            if (address < 0 || address + size > memory.size()) {
                throw new SimulationException(d.in.getText() + " uses address " + address + ", but memory only has "
                        + "addresses 0 to " + (memory.size() - 1) + " (an " + size + "-byte access needs room for "
                        + "all its bytes).");
            }
            d.address = address;
            int addressCycles = d.entry.latency(config); // load/store latency: address calculation, 0 by default
            AccessResult r = cache.access((int) address, size, d.entry.isStore(), cycle + addressCycles);
            latency = addressCycles + r.getCycles();
        } else {
            latency = d.entry.latency(config);
        }
        d.remaining = latency;
        events.add(d.tag() + " starts executing (" + latency + (latency == 1 ? " cycle" : " cycles") + ").");
    }

    private void finish(Dyn d) {
        d.execEnd = cycle;
        String op = d.in.getOpcode();
        if (d.entry.isLoad()) {
            int a = (int) d.address.longValue();
            switch (op) {
                case "LW": d.result = (long) memory.readInt(a); break;
                case "LD": d.result = memory.readLong(a); break;
                case "L.S": d.result = (double) memory.readFloat(a); break;
                default: d.result = memory.readDouble(a); break;
            }
        } else if (d.entry.isStore()) {
            int a = (int) d.address.longValue();
            switch (op) {
                case "SW": memory.writeInt(a, (int) d.vk.longValue()); break;
                case "SD": memory.writeLong(a, d.vk.longValue()); break;
                case "S.S": memory.writeFloat(a, (float) d.vk.doubleValue()); break;
                default: memory.writeDouble(a, d.vk.doubleValue()); break;
            }
            events.add(d.tag() + " writes memory at address " + d.address + ".");
        } else if (d.entry.isBranch()) {
            boolean taken = BranchUnit.evaluate(op, d.vj, d.vk);
            if (taken) {
                pc = program.getLabels().get(d.in.getTargetLabel());
            }
            pendingBranch = null;
            fetchResumeCycle = cycle + 1;
            events.add(d.tag() + " resolved " + (taken ? "taken: fetch continues at " + d.in.getTargetLabel()
                    : "not taken: fetch continues after the branch") + ".");
        } else {
            d.result = compute(op, d);
        }
        events.add(d.tag() + " finished executing.");
    }

    private static Number compute(String op, Dyn d) {
        if (op.equals("ADDI")) {
            return d.vj.longValue() + d.in.getImmediate();
        }
        if (op.equals("SUBI")) {
            return d.vj.longValue() - d.in.getImmediate();
        }
        double a = d.vj.doubleValue();
        double b = d.vk.doubleValue();
        boolean single = op.endsWith(".S");
        if (single) {
            float x = (float) a;
            float y = (float) b;
            switch (op.substring(0, 3)) {
                case "ADD": return (double) (x + y);
                case "SUB": return (double) (x - y);
                case "MUL": return (double) (x * y);
                default: return (double) (x / y);
            }
        }
        switch (op.substring(0, 3)) {
            case "ADD": return a + b;
            case "SUB": return a - b;
            case "MUL": return a * b;
            default: return a / b;
        }
    }

    // ------------------------------------------------------------------ helpers

    /** The value d reads for a source register: forwarded from the producer's result, or from the register file. */
    private Number operand(Dyn d, String reg) {
        Dyn producer = producerOf(d, reg);
        return producer != null && producer.result != null ? producer.result : valueOf(reg);
    }

    private Number valueOf(String reg) {
        if (reg == null) {
            return null;
        }
        int n = Integer.parseInt(reg.substring(1));
        return reg.charAt(0) == 'R' ? (Number) Long.valueOf(n == 0 ? 0 : intRegs[n]) : (Number) Double.valueOf(fpRegs[n]);
    }

    private List<StationRow> pipelineRows() {
        List<StationRow> rows = new ArrayList<>();
        if (waiting == null) {
            rows.add(StationRow.empty("Issue slot"));
        } else {
            rows.add(row("Issue slot", waiting));
        }
        for (Dyn d : dyns) {
            if (d.running()) {
                rows.add(row("Execute " + d.tag(), d));
            }
        }
        return rows;
    }

    /** A pipeline row: Vj/Vk show a ready operand's value, Qj/Qk the instruction it is still waiting for. */
    private StationRow row(String tag, Dyn d) {
        String vj = "";
        String vk = "";
        String qj = "";
        String qk = "";
        if (d.execStart == null) {
            Dyn pj = producerOf(d, d.in.getSrc1());
            Dyn pk = producerOf(d, d.in.getSrc2());
            if (d.in.getSrc1() != null) {
                if (pj != null && pj.execEnd == null) { qj = pj.tag(); } else { vj = format(operand(d, d.in.getSrc1())); }
            }
            if (d.in.getSrc2() != null) {
                if (pk != null && pk.execEnd == null) { qk = pk.tag(); } else { vk = format(operand(d, d.in.getSrc2())); }
            }
        } else {
            vj = format(d.vj);
            vk = format(d.vk);
        }
        String address = d.address == null ? "" : String.valueOf(d.address);
        return new StationRow(tag, true, d.in.getOpcode(), vj, vk, qj, qk, address,
                d.execStart == null ? null : Integer.valueOf(d.remaining));
    }

    private static Dyn producerOf(Dyn d, String reg) {
        for (Dyn p : d.producers) {
            if (p.in.getDest().equals(reg)) {
                return p;
            }
        }
        return null;
    }

    private static String[] emptyStatus() {
        String[] status = new String[SimulationSnapshot.REGISTER_COUNT];
        java.util.Arrays.fill(status, "");
        return status;
    }

    private static String format(Number n) {
        if (n == null) {
            return "";
        }
        if (n instanceof Double) {
            double v = n.doubleValue();
            return v == Math.rint(v) && !Double.isInfinite(v) && Math.abs(v) < 1e15 ? String.valueOf((long) v) : String.valueOf(v);
        }
        return String.valueOf(n);
    }

    private void requireLoaded() {
        if (!loaded) {
            throw new IllegalStateException("No program loaded: call load() first.");
        }
    }
}
