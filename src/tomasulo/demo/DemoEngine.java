package tomasulo.demo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import tomasulo.api.SimMode;
import tomasulo.api.SimulationEngine;
import tomasulo.api.SimulationException;
import tomasulo.api.SimulationSnapshot;
import tomasulo.api.SimulationSnapshot.CdbBroadcast;
import tomasulo.api.SimulationSnapshot.StationGroupView;
import tomasulo.api.SimulationSnapshot.StationRow;
import tomasulo.api.SimulationSnapshot.TimingRow;
import tomasulo.memory.AccessResult;
import tomasulo.memory.Cache;
import tomasulo.memory.Memory;
import tomasulo.memory.SimConfig;

/**
 * A small stand-in engine so the GUI can be built and tested before M3's real cycle engine exists.
 *
 * <p>It is NOT the project's simulator. Differences from the real one: it has no branch predictor (the front end
 * simply stops fetching until a branch resolves), it has one issue per cycle, and its parser is minimal. The GUI
 * only talks to {@link SimulationEngine}, so the real engine replaces this class without touching the GUI.
 *
 * <p>Cycle convention: an instruction issues in cycle c, starts executing in cycle c+1 at the earliest, runs for
 * its latency, and writes its result in the cycle after its last execution cycle at the earliest. A result put on
 * the bus in cycle c can be used by a dependent instruction that starts executing in cycle c+1.
 *
 * <p>A load or store takes (load or store latency) + (cache cycles). That is an assumption of this demo: M3 and
 * M4 still have to decide it (see docs/INTERFACES.md, "Open questions").
 */
public class DemoEngine implements SimulationEngine {
    private static final int ADD = 0;
    private static final int MUL = 1;
    private static final int INT = 2;
    private static final int LOAD = 3;
    private static final int STORE = 4;
    private static final String[] GROUP_NAMES = {"FP add/sub", "FP mul/div", "Integer", "Load buffers", "Store buffers"};
    private static final String[] GROUP_PREFIX = {"Add", "Mul", "Int", "Load", "Store"};
    private static final int QUEUE_PREVIEW = 8;

    /** One instruction of the program text. */
    private static final class Instr {
        int index;
        String text;
        String op;
        String dest;
        String src1;
        String src2;
        long imm;
        String target;
        int group;
        int latency;
        boolean isLoad;
        boolean isStore;
        boolean isBranch;
        int size;
    }

    /** One issued instance of an instruction, living in a station until it writes its result. */
    private static final class Entry {
        Instr instr;
        int iteration;
        int seq;
        int group;
        int slot;
        String tag;
        Number vj;
        Number vk;
        String qj;
        String qk;
        boolean started;
        boolean done;
        int remaining;
        int issue = -1;
        int execStart = -1;
        int execEnd = -1;
        int writeBack = -1;
        Number result;
        boolean taken;
        long address = -1;
        boolean hasAddress;
    }

    private SimConfig config;
    private SimMode mode = SimMode.TOMASULO;
    private List<Instr> program = new ArrayList<>();
    private Map<String, Integer> labels = new HashMap<>();

    private int cycle;
    private int pc;
    private boolean finished;
    private int nextSeq;
    private Entry blockingBranch;
    private int[] timesIssued = new int[0];
    private Entry[][] slots = new Entry[0][];
    private final List<Entry> history = new ArrayList<>();
    private long[] intRegs = new long[SimulationSnapshot.REGISTER_COUNT];
    private double[] fpRegs = new double[SimulationSnapshot.REGISTER_COUNT];
    private String[] intStatus = new String[SimulationSnapshot.REGISTER_COUNT];
    private String[] fpStatus = new String[SimulationSnapshot.REGISTER_COUNT];
    private Cache cache;
    private Memory memory;
    private final List<String> events = new ArrayList<>();
    private final List<String> cdbWaiting = new ArrayList<>();
    private CdbBroadcast cdb;

    @Override
    public void load(SimConfig config, String programText, SimMode mode) {
        List<String> errors = config.validate();
        if (!errors.isEmpty()) {
            throw new SimulationException(errors.get(0));
        }
        this.config = config;
        this.mode = mode;
        parse(programText);

        cycle = 0;
        pc = 0;
        nextSeq = 0;
        blockingBranch = null;
        timesIssued = new int[program.size()];
        slots = new Entry[][] {
            new Entry[config.getFpAddStations()],
            new Entry[config.getFpMulDivStations()],
            new Entry[config.getIntegerStations()],
            new Entry[config.getLoadBuffers()],
            new Entry[config.getStoreBuffers()]
        };
        history.clear();
        for (int i = 0; i < SimulationSnapshot.REGISTER_COUNT; i++) {
            intRegs[i] = config.getIntRegister(i);
            fpRegs[i] = config.getFpRegister(i);
        }
        Arrays.fill(intStatus, "");
        Arrays.fill(fpStatus, "");
        cache = new Cache(config);
        memory = new Memory(config.getMemorySize());
        events.clear();
        cdbWaiting.clear();
        cdb = null;
        finished = program.isEmpty();
    }

    @Override
    public SimulationSnapshot snapshot() {
        SimulationSnapshot.Builder b = SimulationSnapshot.builder().cycle(cycle).mode(mode).finished(finished);
        for (Entry e : history) {
            b.addTiming(new TimingRow(e.instr.text, e.iteration, cycleOrNull(e.issue), cycleOrNull(e.execStart),
                    cycleOrNull(e.execEnd), cycleOrNull(e.writeBack)));
        }
        for (int g = 0; g < slots.length; g++) {
            List<StationRow> rows = new ArrayList<>();
            for (int s = 0; s < slots[g].length; s++) {
                Entry e = slots[g][s];
                rows.add(e == null ? StationRow.empty(GROUP_PREFIX[g] + (s + 1)) : rowOf(e));
            }
            b.addGroup(new StationGroupView(GROUP_NAMES[g], rows));
        }
        for (int i = pc; i < program.size() && i < pc + QUEUE_PREVIEW; i++) {
            b.addQueue(program.get(i).text);
        }
        b.intRegisters(intRegs.clone()).fpRegisters(fpRegs.clone());
        b.intStatus(intStatus.clone()).fpStatus(fpStatus.clone());
        b.cdb(cdb);
        for (String tag : cdbWaiting) {
            b.addCdbWaiting(tag);
        }
        b.cache(cache == null ? null : cache.copy());
        for (String event : events) {
            b.addEvent(event);
        }
        return b.build();
    }

    @Override
    public SimulationSnapshot step() {
        if (config == null) {
            throw new SimulationException("No program loaded.");
        }
        if (finished) {
            return snapshot();
        }
        cycle++;
        events.clear();
        cdbWaiting.clear();
        cdb = null;

        executePhase();
        writeBackPhase();
        issuePhase();

        if (pc >= program.size() && blockingBranch == null && busyEntries().isEmpty()) {
            finished = true;
            events.add("Program finished.");
        }
        return snapshot();
    }

    @Override
    public boolean isFinished() {
        return finished;
    }

    // ---------------------------------------------------------------- the three stages

    private void executePhase() {
        for (Entry e : busyEntries()) {
            if (e.done) {
                continue;
            }
            if (!e.started) {
                if (e.issue >= cycle || e.qj != null || e.qk != null) {
                    continue;
                }
                if (mode == SimMode.REGULAR_PIPELINE && !allOlderStarted(e)) {
                    continue;
                }
                if ((e.instr.isLoad || e.instr.isStore) && !memoryMayStart(e)) {
                    events.add(e.tag + " waits: an older access to the same address is still pending.");
                    continue;
                }
                start(e);
            }
            e.remaining--;
            if (e.remaining == 0) {
                finish(e);
            }
        }
    }

    private void writeBackPhase() {
        List<Entry> candidates = new ArrayList<>();
        for (Entry e : busyEntries()) {
            if (!e.done || e.execEnd >= cycle) {
                continue;
            }
            if (e.instr.isStore) {
                storeToMemory(e);
                events.add(e.tag + " (" + e.instr.text + ") wrote memory at address " + e.address + ".");
                complete(e);
            } else if (e.instr.isBranch) {
                resolveBranch(e);
                complete(e);
            } else {
                candidates.add(e);
            }
        }
        if (candidates.isEmpty()) {
            return;
        }
        Entry winner = candidates.get(0);
        for (int i = 1; i < candidates.size(); i++) {
            cdbWaiting.add(candidates.get(i).tag);
            events.add("Bus conflict: " + candidates.get(i).tag + " waits, " + winner.tag + " is older.");
        }
        broadcast(winner);
    }

    private void issuePhase() {
        if (blockingBranch != null || pc >= program.size()) {
            return;
        }
        Instr in = program.get(pc);
        int slot = freeSlot(in.group);
        if (slot < 0) {
            events.add("Issue stalled: no free " + GROUP_NAMES[in.group] + " entry for " + in.text + ".");
            return;
        }
        Entry e = new Entry();
        e.instr = in;
        e.group = in.group;
        e.slot = slot;
        e.tag = GROUP_PREFIX[in.group] + (slot + 1);
        e.seq = nextSeq++;
        e.iteration = ++timesIssued[in.index];
        e.issue = cycle;

        readOperands(e);
        if (in.dest != null && !in.dest.equals("R0")) {
            setStatus(in.dest, e.tag);
        }
        slots[in.group][slot] = e;
        history.add(e);
        pc++;
        if (in.isBranch) {
            blockingBranch = e;
        }
        events.add("Issued " + in.text + " to " + e.tag + ".");
    }

    // ---------------------------------------------------------------- stage helpers

    private void readOperands(Entry e) {
        Instr in = e.instr;
        if (in.src1 != null) {
            Object operand = operand(in.src1);
            if (operand instanceof String) {
                e.qj = (String) operand;
            } else {
                e.vj = (Number) operand;
            }
        }
        if (in.src2 != null) {
            Object operand = operand(in.src2);
            if (operand instanceof String) {
                e.qk = (String) operand;
            } else {
                e.vk = (Number) operand;
            }
        }
    }

    /** Returns the register's value, or the tag of the station that will produce it. */
    private Object operand(String reg) {
        if (reg.equals("R0")) {
            return Long.valueOf(0L);
        }
        String producer = getStatus(reg);
        if (!producer.isEmpty()) {
            return producer;
        }
        int i = Integer.parseInt(reg.substring(1));
        return reg.charAt(0) == 'R' ? (Number) Long.valueOf(intRegs[i]) : (Number) Double.valueOf(fpRegs[i]);
    }

    private void start(Entry e) {
        e.started = true;
        e.execStart = cycle;
        int latency = e.instr.latency;
        if (e.instr.isLoad || e.instr.isStore) {
            e.address = e.vj.longValue() + e.instr.imm;
            e.hasAddress = true;
            if (e.address < 0 || e.address + e.instr.size > memory.size()) {
                throw new SimulationException("Cycle " + cycle + ": " + e.instr.text + " uses address "
                        + e.address + ", outside the " + memory.size() + "-byte memory.");
            }
            AccessResult access = cache.access((int) e.address, e.instr.size, e.instr.isStore, cycle);
            latency += access.getCycles();
            events.add(e.tag + " (" + e.instr.text + ") accesses address " + e.address + ": cache "
                    + (access.isHit() ? "hit" : "miss") + ", " + access.getCycles() + " cycles.");
        }
        e.remaining = latency;
    }

    private void finish(Entry e) {
        e.done = true;
        e.execEnd = cycle;
        Instr in = e.instr;
        switch (in.op) {
            case "ADD.D": e.result = e.vj.doubleValue() + e.vk.doubleValue(); break;
            case "SUB.D": e.result = e.vj.doubleValue() - e.vk.doubleValue(); break;
            case "MUL.D": e.result = e.vj.doubleValue() * e.vk.doubleValue(); break;
            case "DIV.D": e.result = e.vj.doubleValue() / e.vk.doubleValue(); break;
            case "ADD.S": e.result = (double) (e.vj.floatValue() + e.vk.floatValue()); break;
            case "SUB.S": e.result = (double) (e.vj.floatValue() - e.vk.floatValue()); break;
            case "MUL.S": e.result = (double) (e.vj.floatValue() * e.vk.floatValue()); break;
            case "DIV.S": e.result = (double) (e.vj.floatValue() / e.vk.floatValue()); break;
            case "ADDI": e.result = e.vj.longValue() + in.imm; break;
            case "SUBI": e.result = e.vj.longValue() - in.imm; break;
            case "LW": e.result = (long) memory.readInt((int) e.address); break;
            case "LD": e.result = memory.readLong((int) e.address); break;
            case "L.S": e.result = (double) memory.readFloat((int) e.address); break;
            case "L.D": e.result = memory.readDouble((int) e.address); break;
            case "BNE": e.taken = e.vj.longValue() != e.vk.longValue(); break;
            case "BEQ": e.taken = e.vj.longValue() == e.vk.longValue(); break;
            default: break; // stores have nothing to compute
        }
    }

    private void storeToMemory(Entry e) {
        int a = (int) e.address;
        switch (e.instr.op) {
            case "SW": memory.writeInt(a, (int) e.vk.longValue()); break;
            case "SD": memory.writeLong(a, e.vk.longValue()); break;
            case "S.S": memory.writeFloat(a, e.vk.floatValue()); break;
            default: memory.writeDouble(a, e.vk.doubleValue()); break;
        }
    }

    private void resolveBranch(Entry e) {
        events.add(e.tag + " (" + e.instr.text + ") resolved: " + (e.taken ? "taken" : "not taken") + ".");
        if (blockingBranch == e) {
            blockingBranch = null;
            if (e.taken) {
                pc = labels.get(e.instr.target);
            }
        }
    }

    private void broadcast(Entry winner) {
        Instr in = winner.instr;
        for (Entry other : busyEntries()) {
            if (winner.tag.equals(other.qj)) {
                other.vj = winner.result;
                other.qj = null;
            }
            if (winner.tag.equals(other.qk)) {
                other.vk = winner.result;
                other.qk = null;
            }
        }
        if (in.dest != null && !in.dest.equals("R0") && getStatus(in.dest).equals(winner.tag)) {
            int i = Integer.parseInt(in.dest.substring(1));
            if (in.dest.charAt(0) == 'R') {
                intRegs[i] = winner.result.longValue();
            } else {
                fpRegs[i] = winner.result.doubleValue();
            }
            setStatus(in.dest, "");
        }
        cdb = new CdbBroadcast(winner.tag, format(winner.result), in.text);
        events.add(winner.tag + " (" + in.text + ") wrote " + format(winner.result) + " on the bus.");
        complete(winner);
    }

    private void complete(Entry e) {
        e.writeBack = cycle;
        slots[e.group][e.slot] = null;
    }

    private boolean allOlderStarted(Entry e) {
        for (Entry other : busyEntries()) {
            if (other.seq < e.seq && !other.started) {
                return false;
            }
        }
        return true;
    }

    /** The address clash rule: wait for an older store to the same address, or for any older access if this is a store. */
    private boolean memoryMayStart(Entry e) {
        long mine = e.vj.longValue() + e.instr.imm;
        for (Entry older : busyEntries()) {
            if (older.seq >= e.seq || !(older.instr.isLoad || older.instr.isStore)) {
                continue;
            }
            if (!e.instr.isStore && !older.instr.isStore) {
                continue;
            }
            if (older.vj == null || older.vj.longValue() + older.instr.imm == mine) {
                return false;
            }
        }
        return true;
    }

    private List<Entry> busyEntries() {
        List<Entry> busy = new ArrayList<>();
        for (Entry[] group : slots) {
            for (Entry e : group) {
                if (e != null) {
                    busy.add(e);
                }
            }
        }
        Collections.sort(busy, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return Integer.compare(a.seq, b.seq);
            }
        });
        return busy;
    }

    private int freeSlot(int group) {
        for (int i = 0; i < slots[group].length; i++) {
            if (slots[group][i] == null) {
                return i;
            }
        }
        return -1;
    }

    private String getStatus(String reg) {
        int i = Integer.parseInt(reg.substring(1));
        return reg.charAt(0) == 'R' ? intStatus[i] : fpStatus[i];
    }

    private void setStatus(String reg, String tag) {
        int i = Integer.parseInt(reg.substring(1));
        if (reg.charAt(0) == 'R') {
            intStatus[i] = tag;
        } else {
            fpStatus[i] = tag;
        }
    }

    // ---------------------------------------------------------------- snapshot helpers

    private StationRow rowOf(Entry e) {
        Integer left = e.started && !e.done ? Integer.valueOf(e.remaining) : null;
        return new StationRow(e.tag, true, e.instr.op, format(e.vj), format(e.vk),
                e.qj == null ? "" : e.qj, e.qk == null ? "" : e.qk,
                e.hasAddress ? String.valueOf(e.address) : "", left);
    }

    private static Integer cycleOrNull(int cycle) {
        return cycle < 0 ? null : Integer.valueOf(cycle);
    }

    private static String format(Number n) {
        return n == null ? "" : String.valueOf(n);
    }

    // ---------------------------------------------------------------- parsing

    private void parse(String text) {
        program = new ArrayList<>();
        labels = new HashMap<>();
        String[] lines = text.split("\\r?\\n", -1);
        for (int n = 0; n < lines.length; n++) {
            String line = stripComment(lines[n]).trim();
            int colon = line.indexOf(':');
            while (colon >= 0) {
                String label = line.substring(0, colon).trim();
                if (!label.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                    throw error(n + 1, "bad label '" + label + "'");
                }
                if (labels.put(label.toUpperCase(), program.size()) != null) {
                    throw error(n + 1, "label '" + label + "' is defined twice");
                }
                line = line.substring(colon + 1).trim();
                colon = line.indexOf(':');
            }
            if (!line.isEmpty()) {
                Instr in = parseInstruction(line, n + 1);
                in.index = program.size();
                program.add(in);
            }
        }
        for (Instr in : program) {
            if (in.isBranch && !labels.containsKey(in.target)) {
                throw new SimulationException("Branch '" + in.text + "' jumps to unknown label '" + in.target + "'.");
            }
        }
    }

    private static String stripComment(String line) {
        int cut = line.length();
        for (String marker : new String[] {"//", ";"}) {
            int at = line.indexOf(marker);
            if (at >= 0 && at < cut) {
                cut = at;
            }
        }
        return line.substring(0, cut);
    }

    private Instr parseInstruction(String line, int lineNo) {
        String[] head = line.split("\\s+", 2);
        String op = head[0].toUpperCase();
        String[] args = head.length > 1 ? head[1].trim().split("\\s*,\\s*") : new String[0];

        Instr in = new Instr();
        in.text = op + (args.length > 0 ? " " + join(args) : "");
        in.op = op;
        in.size = 8;
        switch (op) {
            case "ADD.D": case "SUB.D": case "ADD.S": case "SUB.S":
                fpArithmetic(in, args, lineNo, ADD, config.getFpAddLatency());
                break;
            case "MUL.D": case "MUL.S":
                fpArithmetic(in, args, lineNo, MUL, config.getFpMulLatency());
                break;
            case "DIV.D": case "DIV.S":
                fpArithmetic(in, args, lineNo, MUL, config.getFpDivLatency());
                break;
            case "ADDI": case "SUBI":
                need(args, 3, lineNo, op);
                in.group = INT;
                in.latency = config.getIntAluLatency();
                in.dest = reg(args[0], 'R', lineNo);
                in.src1 = reg(args[1], 'R', lineNo);
                in.imm = immediate(args[2], lineNo);
                break;
            case "BNE": case "BEQ":
                need(args, 3, lineNo, op);
                in.group = INT;
                in.latency = config.getBranchLatency();
                in.isBranch = true;
                in.src1 = reg(args[0], 'R', lineNo);
                in.src2 = reg(args[1], 'R', lineNo);
                in.target = args[2].trim().toUpperCase();
                break;
            case "LW": case "LD": case "L.S": case "L.D":
                need(args, 2, lineNo, op);
                in.group = LOAD;
                in.isLoad = true;
                in.latency = config.getLoadLatency();
                in.size = (op.equals("LW") || op.equals("L.S")) ? 4 : 8;
                in.dest = reg(args[0], op.startsWith("L.") ? 'F' : 'R', lineNo);
                memoryOperand(in, args[1], lineNo);
                break;
            case "SW": case "SD": case "S.S": case "S.D":
                need(args, 2, lineNo, op);
                in.group = STORE;
                in.isStore = true;
                in.latency = config.getStoreLatency();
                in.size = (op.equals("SW") || op.equals("S.S")) ? 4 : 8;
                in.src2 = reg(args[0], op.startsWith("S.") ? 'F' : 'R', lineNo);
                memoryOperand(in, args[1], lineNo);
                break;
            default:
                throw error(lineNo, "unknown instruction '" + head[0] + "'");
        }
        return in;
    }

    private void fpArithmetic(Instr in, String[] args, int lineNo, int group, int latency) {
        need(args, 3, lineNo, in.op);
        in.group = group;
        in.latency = latency;
        in.dest = reg(args[0], 'F', lineNo);
        in.src1 = reg(args[1], 'F', lineNo);
        in.src2 = reg(args[2], 'F', lineNo);
    }

    private void memoryOperand(Instr in, String text, int lineNo) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^\\s*(-?(?:0[xX][0-9a-fA-F]+|\\d+))\\s*\\(\\s*([Rr]\\d+)\\s*\\)\\s*$").matcher(text);
        if (!m.matches()) {
            throw error(lineNo, "expected offset(base) such as 0(R1), got '" + text + "'");
        }
        in.imm = Long.decode(m.group(1));
        in.src1 = reg(m.group(2), 'R', lineNo);
    }

    private static void need(String[] args, int count, int lineNo, String op) {
        if (args.length != count || Arrays.asList(args).contains("")) {
            throw error(lineNo, op + " needs " + count + " operands");
        }
    }

    private static String reg(String text, char kind, int lineNo) {
        String t = text.trim().toUpperCase();
        if (!t.matches("[RF]\\d+") || Integer.parseInt(t.substring(1)) >= SimulationSnapshot.REGISTER_COUNT) {
            throw error(lineNo, "'" + text.trim() + "' is not a register between " + kind + "0 and " + kind + "31");
        }
        if (t.charAt(0) != kind) {
            throw error(lineNo, "expected " + (kind == 'R' ? "an integer (R)" : "a floating-point (F)")
                    + " register, got '" + text.trim() + "'");
        }
        return t;
    }

    private static long immediate(String text, int lineNo) {
        String t = text.trim();
        if (t.startsWith("#")) {
            t = t.substring(1);
        }
        try {
            return Long.decode(t);
        } catch (NumberFormatException ex) {
            throw error(lineNo, "'" + text.trim() + "' is not a number");
        }
    }

    private static String join(String[] args) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < args.length; i++) {
            sb.append(i == 0 ? "" : ", ").append(args[i].trim());
        }
        return sb.toString();
    }

    private static SimulationException error(int lineNo, String message) {
        return new SimulationException("Line " + lineNo + ": " + message + ".");
    }
}
