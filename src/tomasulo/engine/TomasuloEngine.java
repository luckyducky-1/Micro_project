package tomasulo.engine;

import java.util.ArrayList;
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
import tomasulo.execution.ExecutionUnit;
import tomasulo.execution.RegisterFile;
import tomasulo.issue.BranchResolution;
import tomasulo.issue.BranchUnit;
import tomasulo.issue.Instruction;
import tomasulo.issue.InstructionQueue;
import tomasulo.issue.IssueStage;
import tomasulo.issue.RegisterStatusTable;
import tomasulo.memory.Cache;
import tomasulo.memory.Memory;
import tomasulo.memory.SimConfig;
import tomasulo.parser.ParsedProgram;
import tomasulo.parser.ProgramParser;
import tomasulo.stations.LoadStoreBuffer;
import tomasulo.stations.ReservationStation;
import tomasulo.stations.StationGroup;
import tomasulo.stations.StationGroups;

/**
 * The Tomasulo cycle engine. It puts every module together and runs them one cycle at a time.
 *
 * Order inside one cycle:
 *   1. write-back (the CDB), 2. execute, 3. issue.
 * So a result on the bus in cycle t can be used from cycle t + 1, and a station freed by
 * write-back can take a new instruction in the same cycle.
 *
 * After every step the GUI gets a snapshot: a full copy of the state that shares nothing with the engine.
 */
public class TomasuloEngine implements SimulationEngine {

    static final int MAX_CYCLES = 100000;
    private static final int QUEUE_PREVIEW = 8;

    // One row of the timing table: one issued instruction (one loop iteration of it).
    private static class Row {
        String text;
        int iteration;
        long issueOrder;
        int issueCycle;
    }

    int maxCycles = MAX_CYCLES; // tests lower it

    private SimConfig config;
    private ParsedProgram program;
    private InstructionQueue queue;
    private StationGroups stations;
    private RegisterStatusTable regStatus;
    private RegisterFile registers;
    private BranchUnit branchUnit;
    private IssueStage issueStage;
    private ExecutionUnit exec;
    private Cache cache;
    private Memory memory;

    private int cycle;
    private boolean finished;
    private final List<Row> rows = new ArrayList<>();
    private final Map<Long, Row> rowByOrder = new HashMap<>();

    // what happened in the last cycle, for the snapshot
    private CdbBroadcast cdb;
    private final List<String> cdbWaiting = new ArrayList<>();
    private final List<String> events = new ArrayList<>();

    @Override
    public void load(SimConfig config, String programText, SimMode mode) {
        List<String> errors = config.validate();
        if (!errors.isEmpty()) {
            throw new SimulationException("Invalid configuration: " + String.join(" ", errors));
        }
        ParsedProgram parsed = ProgramParser.parse(programText); // throws with line numbers if the program is bad
        Memory initialMemory; // built before anything is replaced, so a failed load leaves the engine as it was
        try {
            initialMemory = Memory.withInitialData(config.getMemorySize()); // same starting data as the regular pipeline
        } catch (IllegalArgumentException e) {
            throw new SimulationException("Memory size " + config.getMemorySize() + " is too small: the initial data "
                    + "needs at least 80 bytes.");
        }

        this.config = config;
        this.program = parsed;
        queue = new InstructionQueue(parsed.getInstructions(), parsed.getLabels(), InstructionQueue.DEFAULT_CAPACITY);
        stations = new StationGroups(config.getFpAddStations(), config.getFpMulDivStations(),
                config.getIntegerStations(), config.getLoadBuffers(), config.getStoreBuffers());
        regStatus = new RegisterStatusTable();
        registers = new RegisterFile(config);
        branchUnit = new BranchUnit();
        issueStage = new IssueStage();
        exec = new ExecutionUnit(config);
        cache = new Cache(config);
        memory = initialMemory;

        cycle = 0;
        finished = false;
        rows.clear();
        rowByOrder.clear();
        cdb = null;
        cdbWaiting.clear();
        events.clear();
    }

    @Override
    public SimulationSnapshot step() {
        if (config == null) {
            throw new SimulationException("No program loaded.");
        }
        if (finished) {
            return snapshot();
        }
        if (cycle >= maxCycles) {
            throw new SimulationException("The program did not finish after " + maxCycles
                    + " cycles. Check that its loop can end.");
        }

        cycle++;
        cdb = null;
        cdbWaiting.clear();
        events.clear();

        try {
            writeBack();
            execute();
            issue();
        } catch (IllegalArgumentException | IllegalStateException e) {
            // for example a load whose address is outside memory
            throw new SimulationException("Cycle " + cycle + ": " + e.getMessage());
        }

        if (nothingLeft()) {
            finished = true;
            events.add("Program finished.");
        }
        return snapshot();
    }

    @Override
    public boolean isFinished() {
        return finished;
    }

    // the three stages

    private void writeBack() {
        ExecutionUnit.BusResult bus = exec.writeBack(cycle, stations, regStatus, branchUnit, registers);
        if (bus == null) {
            return;
        }
        String text = textOf(bus.issueOrder);
        cdb = new CdbBroadcast(bus.tag, format(bus.value), text);
        events.add(bus.tag + " (" + text + ") put " + format(bus.value) + " on the bus.");
        for (String tag : bus.waiting) {
            cdbWaiting.add(tag);
            events.add("Bus conflict: " + tag + " waits, " + bus.tag + " is older.");
        }
    }

    private void execute() {
        BranchResolution res = exec.execute(cycle, stations, regStatus, branchUnit, queue, cache, memory);

        for (Row r : rows) {
            ExecutionUnit.Timing t = exec.timing(r.issueOrder);
            if (t != null && t.execStart != null && t.execStart == cycle) {
                events.add(r.text + " started executing.");
            }
        }

        for (Long order : exec.waitingForMemory()) {
            events.add(textOf(order) + " waits: " + ExecutionUnit.MAX_MEMORY_ACCESSES
                    + " loads/stores are already executing.");
        }
        for (Long order : exec.waitingForCacheBlock()) {
            events.add(textOf(order) + " waits: a cache block is busy.");
        }

        if (res == null) {
            return;
        }
        String branch = textOf(res.getBranchIssueOrder());
        events.add(branch + " is " + (res.isActuallyTaken() ? "taken" : "not taken")
                + (res.isMispredicted() ? ", the guess was wrong." : ", the guess was right."));

        if (res.isMispredicted()) {
            // flushed instructions never ran, so they leave the timing table
            for (Long order : res.getFlushedIssueOrders()) {
                Row r = rowByOrder.remove(order);
                rows.remove(r);
            }
            if (!res.getFlushedStationTags().isEmpty()) {
                events.add("Flushed " + String.join(", ", res.getFlushedStationTags()) + ".");
            }
        }
    }

    private void issue() {
        IssueStage.IssueResult r = issueStage.tryIssue(queue, stations, regStatus, registers, branchUnit);
        if (r.isIssued()) {
            Row row = new Row();
            row.text = r.getFetchedInstruction().getInstruction().getText();
            row.iteration = r.getFetchedInstruction().getIteration();
            row.issueOrder = r.getIssueOrder();
            row.issueCycle = cycle;
            rows.add(row);
            rowByOrder.put(row.issueOrder, row);

            String guess = "";
            if (r.getBranchCheckpoint() != null) {
                guess = r.getBranchCheckpoint().isPredictedTaken() ? ", predicted taken" : ", predicted not taken";
            }
            events.add("Issued " + row.text + " to " + r.getStationTag() + guess + ".");
        } else if (r.getStallReason() == IssueStage.StallReason.NO_FREE_STATION) {
            events.add("Issue stalled: no free station for " + r.getFetchedInstruction().getInstruction().getText() + ".");
        }
    }

    private boolean nothingLeft() {
        if (!queue.isEmpty() || !queue.isEndOfProgram() || branchUnit.hasUnresolvedBranch()) {
            return false;
        }
        for (ReservationStation s : allStations()) {
            if (s.isBusy()) {
                return false;
            }
        }
        return true;
    }

    // snapshot

    @Override
    public SimulationSnapshot snapshot() {
        if (config == null) {
            throw new SimulationException("No program loaded.");
        }
        SimulationSnapshot.Builder b = SimulationSnapshot.builder()
                .cycle(cycle).mode(SimMode.TOMASULO).finished(finished);

        for (Row r : rows) {
            ExecutionUnit.Timing t = exec.timing(r.issueOrder);
            b.addTiming(new TimingRow(r.text, r.iteration, r.issueCycle,
                    t == null ? null : t.execStart,
                    t == null ? null : t.execEnd,
                    t == null ? null : t.writeBack));
        }

        b.addGroup(view("FP add/sub", stations.fpAddStations));
        b.addGroup(view("FP mul/div", stations.fpMulDivStations));
        b.addGroup(view("Integer", stations.integerStations));
        b.addGroup(view("Load buffers", stations.loadBuffers));
        b.addGroup(view("Store buffers", stations.storeBuffers));

        // what is waiting in the queue, then what will be fetched next
        int shown = 0;
        for (String text : queue.formatQueue()) {
            b.addQueue(text);
            shown++;
        }
        List<Instruction> code = program.getInstructions();
        for (int pc = queue.getPc(); pc < code.size() && shown < QUEUE_PREVIEW; pc++, shown++) {
            b.addQueue(code.get(pc).getText());
        }

        b.intRegisters(registers.intValues()).fpRegisters(registers.fpValues());
        b.intStatus(regStatus.toIntStatusArray()).fpStatus(regStatus.toFpStatusArray());
        b.cdb(cdb);
        for (String tag : cdbWaiting) {
            b.addCdbWaiting(tag);
        }
        b.cache(cache.copy());
        b.memory(memory.copy());
        for (String e : events) {
            b.addEvent(e);
        }
        return b.build();
    }

    private StationGroupView view(String name, StationGroup<? extends ReservationStation> group) {
        List<StationRow> list = new ArrayList<>();
        for (ReservationStation s : group.entries()) {
            if (!s.isBusy()) {
                list.add(StationRow.empty(s.getTag()));
                continue;
            }
            String address = "";
            if (s instanceof LoadStoreBuffer) {
                Long a = ((LoadStoreBuffer) s).effectiveAddress();
                address = a == null ? "" : a.toString();
            }
            list.add(new StationRow(s.getTag(), true, s.getOp(), format(s.getVj()), format(s.getVk()),
                    s.getQj() == null ? "" : s.getQj(), s.getQk() == null ? "" : s.getQk(),
                    address, exec.cyclesLeft(s.getTag())));
        }
        return new StationGroupView(name, list);
    }

    // helpers

    private List<ReservationStation> allStations() {
        List<ReservationStation> all = new ArrayList<>();
        all.addAll(stations.fpAddStations.entries());
        all.addAll(stations.fpMulDivStations.entries());
        all.addAll(stations.integerStations.entries());
        all.addAll(stations.loadBuffers.entries());
        all.addAll(stations.storeBuffers.entries());
        return all;
    }

    private String textOf(long issueOrder) {
        Row r = rowByOrder.get(issueOrder);
        return r == null ? "?" : r.text;
    }

    private static String format(Number n) {
        return n == null ? "" : String.valueOf(n);
    }

    /** Memory of this run, so tests can check what stores wrote. */
    Memory memory() {
        return memory;
    }
}
