package tomasulo.gui;

import static tomasulo.testutil.Check.check;
import static tomasulo.testutil.Check.equal;

import tomasulo.api.SimMode;
import tomasulo.api.SimulationEngine;
import tomasulo.api.SimulationSnapshot;
import tomasulo.engine.TomasuloEngine;
import tomasulo.memory.SimConfig;

/** What the user sees in each table, checked as plain text. Uses a one-instruction program with known timing. */
public class SnapshotViewsTest {
    public static void main(String[] args) {
        timingTableShowsCyclesAsTheyHappen();
        stationTableShowsBusyEntryAndOperands();
        registerTablesShowValuesAndPendingTags();
        busTextShowsTheBroadcastAndWaiters();
        cacheTableAndSummary();
        queueAndStatusLines();
        System.out.println("All SnapshotViews tests passed.");
    }

    private static SimulationSnapshot snapshotAt(String program, SimConfig config, int cycle) {
        SimulationEngine engine = new TomasuloEngine();
        engine.load(config, program, SimMode.TOMASULO);
        SimulationSnapshot s = engine.snapshot();
        for (int i = 0; i < cycle; i++) {
            s = engine.step();
        }
        return s;
    }

    private static SimConfig config() {
        SimConfig config = new SimConfig();
        config.setFpRegister(0, 1.5);
        config.setFpRegister(2, 2.25);
        return config;
    }

    static void timingTableShowsCyclesAsTheyHappen() {
        Object[][] rows = SnapshotViews.timingRows(snapshotAt("ADD.D F4, F0, F2", config(), 2));
        equal(1, rows.length, "one instruction so far");
        equal(1, rows[0][0], "row number");
        equal("ADD.D F4, F0, F2", rows[0][1], "instruction text");
        equal(1, rows[0][2], "iteration");
        equal(1, rows[0][3], "issued in cycle 1");
        equal(2, rows[0][4], "execution started in cycle 2");
        equal("", rows[0][5], "execution has not ended yet");
        equal("", rows[0][6], "result not written yet");
        check(SnapshotViews.timingRows(snapshotAt("ADD.D F4, F0, F2", config(), 0)).length == 0, "empty at cycle 0");
    }

    static void stationTableShowsBusyEntryAndOperands() {
        SimulationSnapshot s = snapshotAt("ADD.D F4, F0, F2", config(), 2);
        equal("FP add/sub", s.getGroups().get(0).getName(), "first group");
        Object[][] rows = SnapshotViews.stationRows(s.getGroups().get(0));
        equal(3, rows.length, "default 3 add stations");
        equal("Add1", rows[0][0], "tag");
        equal(SnapshotViews.YES, rows[0][1], "busy");
        equal("ADD.D", rows[0][2], "op");
        equal("1.5", rows[0][3], "Vj");
        equal("2.25", rows[0][4], "Vk");
        equal("", rows[0][5], "Qj empty because the operand was ready");
        equal(1, rows[0][8], "one execution cycle left");
        equal(SnapshotViews.NO, rows[1][1], "Add2 is free");
        equal(SnapshotViews.STATION_HEADERS.length, rows[0].length, "a value for every header");
    }

    static void registerTablesShowValuesAndPendingTags() {
        SimulationSnapshot s = snapshotAt("ADD.D F4, F0, F2", config(), 2);
        Object[][] fp = SnapshotViews.fpRegisterRows(s);
        equal(32, fp.length, "32 FP registers");
        equal("F0", fp[0][0], "name");
        equal("1.5", fp[0][1], "preloaded value");
        equal("Add1", fp[4][2], "F4 waits for Add1");
        equal("", fp[0][2], "F0 is not waiting");
        Object[][] ints = SnapshotViews.intRegisterRows(s);
        equal(32, ints.length, "32 integer registers");
        equal("R0", ints[0][0], "name");
        equal("0", ints[0][1], "R0 is zero");

        Object[][] done = SnapshotViews.fpRegisterRows(snapshotAt("ADD.D F4, F0, F2", config(), 5));
        equal("3.75", done[4][1], "result written to F4");
        equal("", done[4][2], "no longer waiting");
    }

    static void busTextShowsTheBroadcastAndWaiters() {
        equal("Bus idle", SnapshotViews.cdbText(snapshotAt("ADD.D F4, F0, F2", config(), 1)), "nothing on the bus at cycle 1");
        String atFour = SnapshotViews.cdbText(snapshotAt("ADD.D F4, F0, F2", config(), 4));
        check(atFour.startsWith("Add1 = 3.75"), "bus shows the tag and value: " + atFour);

        SimConfig c = new SimConfig();
        c.setFpAddLatency(3);
        c.setFpMulLatency(2);
        String conflict = SnapshotViews.cdbText(snapshotAt("ADD.D F2, F0, F0\nMUL.D F4, F0, F0", c, 5));
        check(conflict.contains("waiting: Mul1"), "the loser is listed: " + conflict);
    }

    static void cacheTableAndSummary() {
        SimulationSnapshot start = snapshotAt("L.D F0, 0(R1)", new SimConfig(), 0);
        Object[][] empty = SnapshotViews.cacheRows(start);
        equal(4, empty.length, "64-byte cache with 16-byte blocks has 4 lines");
        equal(SnapshotViews.NO, empty[0][1], "starts empty");
        equal("Hits: 0   Misses: 0   Hit rate: -", SnapshotViews.cacheSummary(start), "summary before any access");

        SimulationSnapshot after = snapshotAt("L.D F0, 0(R1)", new SimConfig(), 2);
        Object[][] rows = SnapshotViews.cacheRows(after);
        equal(SnapshotViews.YES, rows[0][1], "the block is now in the cache");
        equal(0, rows[0][2], "block number");
        equal("0 - 15", rows[0][3], "address range of block 0");
        check(SnapshotViews.cacheSummary(after).startsWith("Hits: 0   Misses: 1"), SnapshotViews.cacheSummary(after));
    }

    static void queueAndStatusLines() {
        SimulationSnapshot s = snapshotAt("ADD.D F4, F0, F2\nSUB.D F6, F0, F2", config(), 1);
        String[] queue = SnapshotViews.queueLines(s);
        equal(1, queue.length, "second instruction still waiting");
        equal("SUB.D F6, F0, F2", queue[0], "queue text");
        equal("Cycle 1   |   Tomasulo (out of order)", SnapshotViews.statusLine(s), "status line");
        check(SnapshotViews.eventsText(s).contains("Issued ADD.D F4, F0, F2 to Add1"), SnapshotViews.eventsText(s));
    }
}
