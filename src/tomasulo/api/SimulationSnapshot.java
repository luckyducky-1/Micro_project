package tomasulo.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import tomasulo.memory.Cache;

/**
 * The full machine state at the end of one cycle: everything the GUI draws.
 *
 * <p>Values are plain strings that the engine has already formatted, so the GUI does no arithmetic. An empty string
 * means "nothing here". Snapshots are immutable; the engine builds one per cycle with {@link Builder}.
 */
public final class SimulationSnapshot {
    public static final int REGISTER_COUNT = 32;

    /** One row of the timing table: one dynamic instruction (one loop iteration of one instruction). */
    public static final class TimingRow {
        private final String instruction;
        private final int iteration;
        private final Integer issue;
        private final Integer execStart;
        private final Integer execEnd;
        private final Integer writeBack;

        /** A cycle number that has not happened yet is null. */
        public TimingRow(String instruction, int iteration, Integer issue, Integer execStart,
                         Integer execEnd, Integer writeBack) {
            this.instruction = instruction;
            this.iteration = iteration;
            this.issue = issue;
            this.execStart = execStart;
            this.execEnd = execEnd;
            this.writeBack = writeBack;
        }

        public String getInstruction() { return instruction; }
        public int getIteration() { return iteration; }
        public Integer getIssue() { return issue; }
        public Integer getExecStart() { return execStart; }
        public Integer getExecEnd() { return execEnd; }
        public Integer getWriteBack() { return writeBack; }
    }

    /** One reservation station or load/store buffer entry, with the fields from the lectures. */
    public static final class StationRow {
        private final String tag;
        private final boolean busy;
        private final String op;
        private final String vj;
        private final String vk;
        private final String qj;
        private final String qk;
        private final String address;
        private final Integer cyclesLeft;

        public StationRow(String tag, boolean busy, String op, String vj, String vk, String qj, String qk,
                          String address, Integer cyclesLeft) {
            this.tag = tag;
            this.busy = busy;
            this.op = op;
            this.vj = vj;
            this.vk = vk;
            this.qj = qj;
            this.qk = qk;
            this.address = address;
            this.cyclesLeft = cyclesLeft;
        }

        /** A free entry. */
        public static StationRow empty(String tag) {
            return new StationRow(tag, false, "", "", "", "", "", "", null);
        }

        public String getTag() { return tag; }
        public boolean isBusy() { return busy; }
        public String getOp() { return op; }
        public String getVj() { return vj; }
        public String getVk() { return vk; }
        public String getQj() { return qj; }
        public String getQk() { return qk; }
        /** The effective address (the "A" field), or empty if it is not known yet. */
        public String getAddress() { return address; }
        /** Execution cycles still to run, or null if the entry is idle or has not started. */
        public Integer getCyclesLeft() { return cyclesLeft; }
    }

    /** All entries of one station group or buffer, for example "FP add/sub" or "Load buffers". */
    public static final class StationGroupView {
        private final String name;
        private final List<StationRow> rows;

        public StationGroupView(String name, List<StationRow> rows) {
            this.name = name;
            this.rows = Collections.unmodifiableList(new ArrayList<>(rows));
        }

        public String getName() { return name; }
        public List<StationRow> getRows() { return rows; }
    }

    /** The result that was put on the common data bus this cycle. */
    public static final class CdbBroadcast {
        private final String tag;
        private final String value;
        private final String instruction;

        public CdbBroadcast(String tag, String value, String instruction) {
            this.tag = tag;
            this.value = value;
            this.instruction = instruction;
        }

        public String getTag() { return tag; }
        public String getValue() { return value; }
        public String getInstruction() { return instruction; }
    }

    private final int cycle;
    private final SimMode mode;
    private final boolean finished;
    private final List<TimingRow> timing;
    private final List<StationGroupView> groups;
    private final List<String> queue;
    private final long[] intRegisters;
    private final double[] fpRegisters;
    private final String[] intStatus;
    private final String[] fpStatus;
    private final CdbBroadcast cdb;
    private final List<String> cdbWaiting;
    private final Cache cache;
    private final List<String> events;

    private SimulationSnapshot(Builder b) {
        this.cycle = b.cycle;
        this.mode = b.mode;
        this.finished = b.finished;
        this.timing = Collections.unmodifiableList(new ArrayList<>(b.timing));
        this.groups = Collections.unmodifiableList(new ArrayList<>(b.groups));
        this.queue = Collections.unmodifiableList(new ArrayList<>(b.queue));
        this.intRegisters = b.intRegisters.clone();
        this.fpRegisters = b.fpRegisters.clone();
        this.intStatus = b.intStatus.clone();
        this.fpStatus = b.fpStatus.clone();
        this.cdb = b.cdb;
        this.cdbWaiting = Collections.unmodifiableList(new ArrayList<>(b.cdbWaiting));
        this.cache = b.cache;
        this.events = Collections.unmodifiableList(new ArrayList<>(b.events));
    }

    public int getCycle() { return cycle; }
    public SimMode getMode() { return mode; }
    public boolean isFinished() { return finished; }
    public List<TimingRow> getTiming() { return timing; }
    public List<StationGroupView> getGroups() { return groups; }
    /** Instructions waiting to be issued, next one first. */
    public List<String> getQueue() { return queue; }
    public long getIntRegister(int i) { return intRegisters[i]; }
    public double getFpRegister(int i) { return fpRegisters[i]; }
    /** The tag of the station that will produce the register's next value, or empty if none. */
    public String getIntStatus(int i) { return intStatus[i]; }
    public String getFpStatus(int i) { return fpStatus[i]; }
    /** What went on the bus this cycle, or null if nothing did. */
    public CdbBroadcast getCdb() { return cdb; }
    /** Tags that had a result ready this cycle but lost the bus arbitration. */
    public List<String> getCdbWaiting() { return cdbWaiting; }
    /** A copy of the data cache for this cycle (M5's class), or null if the engine has no cache. */
    public Cache getCache() { return cache; }
    /** Short sentences describing what happened this cycle, oldest first. */
    public List<String> getEvents() { return events; }

    public static Builder builder() {
        return new Builder();
    }

    /** Collects the pieces of a snapshot. All lists are copied by {@link #build()}. */
    public static final class Builder {
        private int cycle;
        private SimMode mode = SimMode.TOMASULO;
        private boolean finished;
        private final List<TimingRow> timing = new ArrayList<>();
        private final List<StationGroupView> groups = new ArrayList<>();
        private final List<String> queue = new ArrayList<>();
        private long[] intRegisters = new long[REGISTER_COUNT];
        private double[] fpRegisters = new double[REGISTER_COUNT];
        private String[] intStatus = emptyStatus();
        private String[] fpStatus = emptyStatus();
        private CdbBroadcast cdb;
        private final List<String> cdbWaiting = new ArrayList<>();
        private Cache cache;
        private final List<String> events = new ArrayList<>();

        private static String[] emptyStatus() {
            String[] status = new String[REGISTER_COUNT];
            java.util.Arrays.fill(status, "");
            return status;
        }

        public Builder cycle(int cycle) { this.cycle = cycle; return this; }
        public Builder mode(SimMode mode) { this.mode = mode; return this; }
        public Builder finished(boolean finished) { this.finished = finished; return this; }
        public Builder addTiming(TimingRow row) { timing.add(row); return this; }
        public Builder addGroup(StationGroupView group) { groups.add(group); return this; }
        public Builder addQueue(String instruction) { queue.add(instruction); return this; }
        public Builder intRegisters(long[] values) { this.intRegisters = values; return this; }
        public Builder fpRegisters(double[] values) { this.fpRegisters = values; return this; }
        public Builder intStatus(String[] tags) { this.intStatus = tags; return this; }
        public Builder fpStatus(String[] tags) { this.fpStatus = tags; return this; }
        public Builder cdb(CdbBroadcast cdb) { this.cdb = cdb; return this; }
        public Builder addCdbWaiting(String tag) { cdbWaiting.add(tag); return this; }
        public Builder cache(Cache cache) { this.cache = cache; return this; }
        public Builder addEvent(String event) { events.add(event); return this; }

        public SimulationSnapshot build() {
            if (intRegisters.length != REGISTER_COUNT || fpRegisters.length != REGISTER_COUNT
                    || intStatus.length != REGISTER_COUNT || fpStatus.length != REGISTER_COUNT) {
                throw new IllegalStateException("Each register array must have " + REGISTER_COUNT + " entries.");
            }
            return new SimulationSnapshot(this);
        }
    }
}
