package tomasulo.engine;

import static tomasulo.testutil.Check.check;
import static tomasulo.testutil.Check.equal;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import tomasulo.api.SimMode;
import tomasulo.api.SimulationException;
import tomasulo.api.SimulationSnapshot;
import tomasulo.api.SimulationSnapshot.StationRow;
import tomasulo.api.SimulationSnapshot.TimingRow;
import tomasulo.gui.SimulationController;
import tomasulo.gui.SnapshotViews;
import tomasulo.memory.SimConfig;
import tomasulo.pipeline.ModeEngine;
import tomasulo.pipeline.RegularPipelineRunner;
import tomasulo.testing.TestRunner;
import tomasulo.testutil.Programs;

/** Tests for the cycle engine. Run main from the project folder (it reads tests/). */
public class TomasuloEngineTest {
    static final Path TESTS = Paths.get("tests");

    public static void main(String[] args) throws IOException {
        handTracedTablesMatch();
        sameCycleFinishFinalValues();
        longDivChainFinalValues();
        integerChainFinalValues();
        cycleZeroAfterLoad();
        snapshotShowsStationsBusAndRegisters();
        snapshotsAreIndependentCopies();
        stepAfterTheEndChangesNothing();
        loadStartsOver();
        pdfExampleRunsToTheEnd();
        storesReachMemory();
        loadAndStoreLatencyComeBeforeTheCache();
        mispredictedBranchLeavesNoRowBehind();
        badInputIsRejected();
        addressOutsideMemoryIsReported();
        memoryTooSmallForTheInitialDataIsRejected();
        atMostTwoMemoryAccessesAtOnce();
        aFinishedLoadWaitingForTheBusFreesItsMemorySlot();
        storesCountTowardTheMemoryLimit();
        endlessLoopStops();
        worksBehindTheGui();
        System.out.println("All TomasuloEngine tests passed.");
    }

    static TomasuloEngine loaded(SimConfig config, String program) {
        TomasuloEngine e = new TomasuloEngine();
        e.load(config, program, SimMode.TOMASULO);
        return e;
    }

    static SimulationSnapshot runToEnd(TomasuloEngine e) {
        SimulationSnapshot s = e.snapshot();
        while (!e.isFinished()) {
            s = e.step();
        }
        return s;
    }

    static SimulationSnapshot run(SimConfig config, String program) {
        return runToEnd(loaded(config, program));
    }

    /** Every tests/NAME.txt with a NAME.expected (m3_* and M1's Tomasulo table for m1_mode_comparison). */
    static void handTracedTablesMatch() throws IOException {
        RegularPipelineRunner runner = new RegularPipelineRunner(new TomasuloEngine(), SimMode.TOMASULO);
        check(new TestRunner(runner).runAll(TESTS), "every hand-traced table should match");
    }

    static void sameCycleFinishFinalValues() {
        SimConfig c = new SimConfig();
        c.setFpRegister(4, 6);
        c.setFpRegister(6, 2);
        c.setIntRegister(1, 16);
        SimulationSnapshot s = run(c, "ADD.D F2, F4, F6\nADDI R2, R1, #8\nSUB.D F10, F2, F4\nSUBI R3, R2, #4");
        equal(8.0, s.getFpRegister(2), "F2");
        equal(24L, s.getIntRegister(2), "R2");
        equal(2.0, s.getFpRegister(10), "F10");
        equal(20L, s.getIntRegister(3), "R3");
        equal(8, s.getCycle(), "last cycle");
    }

    static void longDivChainFinalValues() {
        SimConfig c = new SimConfig();
        c.setFpRegister(4, 9);
        c.setFpRegister(6, 3);
        c.setFpRegister(10, 1);
        SimulationSnapshot s = run(c, "DIV.D F2, F4, F6\nADD.D F8, F2, F10\nMUL.D F12, F8, F2\nSUB.D F14, F10, F6");
        equal(3.0, s.getFpRegister(2), "F2");
        equal(4.0, s.getFpRegister(8), "F8");
        equal(12.0, s.getFpRegister(12), "F12");
        equal(-2.0, s.getFpRegister(14), "F14");
    }

    static void integerChainFinalValues() {
        SimulationSnapshot s = run(new SimConfig(), "ADDI R1, R0, #2\nADDI R2, R0, #0\n"
                + "LOOP: SUBI R1, R1, #1\nADDI R2, R2, #5\nBNE R1, R0, LOOP\nSUBI R3, R2, #1");
        equal(0L, s.getIntRegister(1), "R1");
        equal(10L, s.getIntRegister(2), "R2");
        equal(9L, s.getIntRegister(3), "R3");
        equal(0L, s.getIntRegister(0), "R0 stays 0");
        equal(11, s.getCycle(), "last cycle");
    }

    static void cycleZeroAfterLoad() {
        SimConfig c = new SimConfig();
        c.setIntRegister(5, 7);
        c.setFpRegister(3, 1.5);
        TomasuloEngine e = loaded(c, "ADD.D F2, F4, F6\nSUBI R1, R5, #1");
        SimulationSnapshot s = e.snapshot();
        equal(0, s.getCycle(), "cycle");
        check(!s.isFinished() && !e.isFinished(), "not finished");
        check(s.getTiming().isEmpty(), "nothing issued yet");
        equal(2, s.getQueue().size(), "both instructions are waiting");
        equal("ADD.D F2, F4, F6", s.getQueue().get(0), "next one first");
        equal(7L, s.getIntRegister(5), "preloaded R5");
        equal(1.5, s.getFpRegister(3), "preloaded F3");
        equal(5, s.getGroups().size(), "five station groups");
        check(s.getCache() != null && s.getCdb() == null, "empty cache, nothing on the bus");
    }

    static void snapshotShowsStationsBusAndRegisters() {
        SimConfig c = new SimConfig();
        c.setIntRegister(1, 16);
        TomasuloEngine e = loaded(c, "L.D F0, 8(R1)\nADD.D F2, F0, F4\nADD.D F6, F4, F4\nADDI R2, R1, #1");

        e.step();
        SimulationSnapshot s2 = e.step(); // load started (cache miss), ADD.D waits for it
        StationRow load = s2.getGroups().get(3).getRows().get(0);
        equal("Load1", load.getTag(), "tag");
        check(load.isBusy(), "busy");
        equal("24", load.getAddress(), "A = 16 + 8");
        equal(10, load.getCyclesLeft(), "11-cycle miss, 10 left");
        StationRow add = s2.getGroups().get(0).getRows().get(0);
        equal("Load1", add.getQj(), "ADD.D waits for Load1");
        equal("", add.getVj(), "no value yet");
        equal(null, add.getCyclesLeft(), "not started");
        equal("Load1", s2.getFpStatus(0), "F0 waits for Load1");
        equal("Add1", s2.getFpStatus(2), "F2 waits for Add1");

        e.step();
        e.step();
        SimulationSnapshot s5 = e.step(); // ADD.D F6 runs 4-5, ADDI runs 5-5: both finish in cycle 5
        check(s5.getCdb() == null, "nothing on the bus yet");
        SimulationSnapshot s6 = e.step();
        equal("Add2", s6.getCdb().getTag(), "the older ADD.D goes first");
        equal("0.0", s6.getCdb().getValue(), "F4 + F4 = 0");
        equal("ADD.D F6, F4, F4", s6.getCdb().getInstruction(), "bus shows the instruction");
        check(s6.getCdbWaiting().contains("Int1"), "ADDI waits for the bus");
        SimulationSnapshot s7 = e.step();
        equal("Int1", s7.getCdb().getTag(), "ADDI goes next");
        equal(17L, s7.getIntRegister(2), "R2 = 16 + 1");
        equal("", s7.getIntStatus(2), "R2 no longer waits");
    }

    static void snapshotsAreIndependentCopies() {
        TomasuloEngine e = loaded(new SimConfig(), "ADDI R1, R0, #5\nADDI R2, R1, #1");
        SimulationSnapshot first = e.step();
        runToEnd(e);
        equal(1, first.getCycle(), "old snapshot keeps its cycle");
        equal(1, first.getTiming().size(), "old snapshot keeps its timing table");
        equal(null, first.getTiming().get(0).getWriteBack(), "and its empty cells");
        equal(0L, first.getIntRegister(1), "and its register values");
        check(first.getGroups().get(2).getRows().get(0).isBusy(), "and its stations");
    }

    static void stepAfterTheEndChangesNothing() {
        TomasuloEngine e = loaded(new SimConfig(), "ADDI R1, R0, #5");
        SimulationSnapshot end = runToEnd(e);
        check(end.isFinished(), "finished flag");
        SimulationSnapshot again = e.step();
        equal(end.getCycle(), again.getCycle(), "no extra cycle");
        equal(5L, again.getIntRegister(1), "R1");
    }

    static void loadStartsOver() {
        TomasuloEngine e = loaded(new SimConfig(), "ADDI R1, R0, #5");
        runToEnd(e);
        e.load(new SimConfig(), "ADDI R2, R0, #3", SimMode.TOMASULO);
        SimulationSnapshot s = e.snapshot();
        equal(0, s.getCycle(), "back to cycle 0");
        equal(0L, s.getIntRegister(1), "old results are gone");
        SimulationSnapshot end = runToEnd(e);
        equal(3L, end.getIntRegister(2), "new program runs");
    }

    static void pdfExampleRunsToTheEnd() {
        SimConfig c = new SimConfig();
        c.setFpRegister(4, 2.0);
        c.setFpRegister(6, 1.0);
        TomasuloEngine e = loaded(c, Programs.PDF_EXAMPLE);
        SimulationSnapshot s = runToEnd(e);
        equal(32L, s.getIntRegister(1), "R1 after four iterations");
        equal(2 + 6 * 4, s.getTiming().size(), "2 setup rows + 6 per iteration, flushed ones removed");
        int lastIteration = 0;
        for (TimingRow r : s.getTiming()) {
            check(r.getIssue() != null && r.getExecEnd() != null, r.getInstruction() + " should have run");
            lastIteration = Math.max(lastIteration, r.getIteration());
        }
        equal(4, lastIteration, "four iterations");
        // memory starts with the initial data (4, 2, 3, 6 at addresses 0-24), so each store writes x * 2 + 1
        double[] initial = {4.0, 2.0, 3.0, 6.0};
        for (int i = 0; i < initial.length; i++) {
            int a = i * 8;
            equal(initial[i] * 2 + 1, e.memory().readDouble(a), "memory[" + a + "] = " + initial[i] + " * 2 + 1");
        }
        equal(13.0, s.getFpRegister(2), "F2 after the last iteration = 6 * 2 + 1, the same as the regular pipeline");
        check(s.getMemory() != null, "the snapshot carries a copy of memory");
    }

    /** Load/store latency is the address calculation; the cache time (hit latency + miss penalty) comes after it. */
    static void loadAndStoreLatencyComeBeforeTheCache() {
        SimConfig c = new SimConfig();
        c.setLoadLatency(3);
        c.setStoreLatency(2);
        SimulationSnapshot s = run(c, "L.D F0, 0(R0)\nS.D F0, 8(R0)");
        List<TimingRow> t = s.getTiming();
        // L.D: 3 address cycles + 1 hit + 10 miss penalty = 14 cycles, 2-15, on the bus in 16
        equal(2, t.get(0).getExecStart(), "L.D starts");
        equal(15, t.get(0).getExecEnd(), "L.D = 3 + (1 + 10) cycles");
        equal(16, t.get(0).getWriteBack(), "L.D writes back");
        // S.D gets F0 from the bus in 16, starts in 17: 2 address cycles + 1 hit (same block) = 3 cycles
        equal(17, t.get(1).getExecStart(), "S.D starts after the bus");
        equal(19, t.get(1).getExecEnd(), "S.D = 2 + 1 cycles");
        equal(4.0, s.getMemory().readDouble(8), "S.D wrote the loaded value");

        SimulationSnapshot d = run(new SimConfig(), "L.D F0, 0(R0)");
        equal(12, d.getTiming().get(0).getExecEnd(), "default latency 0: the load takes only the cache time (2-12)");
    }

    static void storesReachMemory() {
        SimConfig c = new SimConfig();
        c.setFpRegister(2, 2.5);
        c.setIntRegister(1, 40);
        TomasuloEngine e = loaded(c, "S.D F2, 0(R1)\nL.D F4, 0(R1)\nADD.D F6, F4, F4");
        SimulationSnapshot s = runToEnd(e);
        equal(2.5, e.memory().readDouble(40), "the store wrote memory");
        equal(2.5, s.getFpRegister(4), "the load waited for the store and read its value");
        equal(5.0, s.getFpRegister(6), "and the add used it");
        equal(null, s.getTiming().get(0).getWriteBack(), "stores have no write-back");
    }

    static void mispredictedBranchLeavesNoRowBehind() {
        // BEQ is guessed taken (initial state 11); ADD.D at END issues speculatively while R1 is computed, then is flushed.
        SimConfig c = new SimConfig();
        c.setIntRegister(1, 1);
        SimulationSnapshot s = run(c, "ADDI R1, R1, #1\nBEQ R1, R0, END\nSUBI R3, R1, #1\nBEQ R0, R0, DONE\nEND: ADD.D F2, F4, F6\nDONE:");
        for (TimingRow r : s.getTiming()) {
            check(!r.getInstruction().contains("ADD.D"), "the wrong-path ADD.D must not stay in the table");
        }
        equal(0.0, s.getFpRegister(2), "and must not change F2");
        equal(1L, s.getIntRegister(3), "the right path ran: R3 = 2 - 1");
    }

    static void badInputIsRejected() {
        try {
            loaded(new SimConfig(), "FOO R1, R2, R3");
            throw new AssertionError("a bad opcode should be rejected");
        } catch (SimulationException expected) {
            check(expected.getMessage().contains("1"), "the message names the line");
        }
        SimConfig bad = new SimConfig();
        bad.setBlockSize(12);
        try {
            loaded(bad, "ADDI R1, R0, #1");
            throw new AssertionError("a bad configuration should be rejected");
        } catch (SimulationException expected) {
            check(expected.getMessage().contains("Block size"), expected.getMessage());
        }
        try {
            new TomasuloEngine().step();
            throw new AssertionError("step before load should fail");
        } catch (SimulationException expected) {
            // fine
        }
    }

    static void addressOutsideMemoryIsReported() {
        SimConfig c = new SimConfig();
        c.setIntRegister(1, 5000);
        TomasuloEngine e = loaded(c, "L.D F0, 0(R1)");
        try {
            runToEnd(e);
            throw new AssertionError("address 5000 is outside 1024 bytes of memory");
        } catch (SimulationException expected) {
            check(expected.getMessage().startsWith("Cycle 2"), expected.getMessage());
        }
    }

    static void memoryTooSmallForTheInitialDataIsRejected() {
        SimConfig ok = new SimConfig();
        TomasuloEngine e = loaded(ok, "ADDI R1, R0, #7");
        SimConfig small = new SimConfig();
        small.setMemorySize(64);
        try {
            e.load(small, "ADDI R1, R0, #1", SimMode.TOMASULO);
            throw new AssertionError("64 bytes cannot hold the 80 bytes of initial data");
        } catch (SimulationException expected) {
            equal("Memory size 64 is too small: the initial data needs at least 80 bytes.", expected.getMessage(),
                    "same message as the regular pipeline");
        }
        equal(7L, runToEnd(e).getIntRegister(1), "a failed load leaves the previous program loaded");
        SimConfig exact = new SimConfig();
        exact.setMemorySize(80);
        equal(80, loaded(exact, "ADDI R1, R0, #1").snapshot().getMemory().size(), "80 bytes is enough");
    }

    /** Three ready loads: the third waits until one of the first two has finished executing. */
    static void atMostTwoMemoryAccessesAtOnce() {
        TomasuloEngine e = loaded(new SimConfig(), "L.D F0, 0(R0)\nL.D F2, 16(R0)\nL.D F4, 32(R0)");
        boolean waitShown = false;
        SimulationSnapshot s = e.snapshot();
        while (!e.isFinished()) {
            s = e.step();
            if (s.getCycle() == 4) {
                waitShown = String.join(" ", s.getEvents()).contains("L.D F4, 32(R0) waits: 2 loads/stores");
            }
        }
        check(waitShown, "the GUI's event log says why the third load waits");
        List<TimingRow> t = s.getTiming();
        equal(2, t.get(0).getExecStart(), "first load");
        equal(12, t.get(0).getExecEnd(), "first load misses: 2-12");
        equal(3, t.get(1).getExecStart(), "second load runs alongside it");
        equal(13, t.get(2).getExecStart(), "third load ready in 4, starts once the first has finished");
        equal(23, t.get(2).getExecEnd(), "third load misses: 13-23");
        equal(5.0, s.getFpRegister(4), "and still loads the right value");
        equal(24, s.getCycle(), "ends in cycle 24");
    }

    /** m5_lru_eviction with a 2-line cache: a load that finished and waits for the bus no longer holds a slot. */
    static void aFinishedLoadWaitingForTheBusFreesItsMemorySlot() {
        SimConfig c = new SimConfig();
        c.setCacheSize(32);
        List<TimingRow> t = run(c, "L.D F0, 0(R0)\nL.D F2, 16(R0)\nL.D F4, 0(R0)\nL.D F6, 32(R0)\nL.D F8, 16(R0)")
                .getTiming();
        equal(13, t.get(2).getExecStart(), "L.D F4 waits for a slot, then hits");
        equal(15, t.get(2).getWriteBack(), "and loses the bus to the older load in 14");
        equal(14, t.get(3).getExecStart(), "L.D F6 starts in 14 although L.D F4 still waits for the bus");
        equal(15, t.get(4).getExecStart(), "L.D F8 is the second access running");
        equal(25, t.get(4).getExecEnd(), "block 16 was evicted (LRU), so it misses again");
    }

    static void storesCountTowardTheMemoryLimit() {
        SimConfig c = new SimConfig();
        c.setFpRegister(2, 1.5);
        List<TimingRow> t = run(c, "S.D F2, 0(R0)\nS.D F2, 16(R0)\nL.D F4, 32(R0)").getTiming();
        equal(2, t.get(0).getExecStart(), "first store");
        equal(3, t.get(1).getExecStart(), "second store");
        equal(13, t.get(2).getExecStart(), "the load waits until the first store has finished (2-12)");
    }

    static void endlessLoopStops() {
        TomasuloEngine e = loaded(new SimConfig(), "LOOP: ADDI R1, R1, #1\nBEQ R0, R0, LOOP");
        e.maxCycles = 200;
        try {
            runToEnd(e);
            throw new AssertionError("an endless loop should stop");
        } catch (SimulationException expected) {
            check(expected.getMessage().contains("200"), expected.getMessage());
        }
    }

    /** The GUI's controller and M1's mode switch drive this engine without changes. */
    static void worksBehindTheGui() {
        SimulationController ui = new SimulationController(new ModeEngine(new TomasuloEngine()));
        ui.load(new SimConfig(), Programs.PDF_EXAMPLE, SimMode.TOMASULO);
        for (int i = 0; i < 20; i++) {
            ui.next();
        }
        SimulationSnapshot at20 = ui.current();
        equal(SimMode.TOMASULO, at20.getMode(), "mode");
        ui.previous();
        ui.next();
        equal(20, ui.current().getCycle(), "back and forward again");
        equal(at20.getTiming().size(), ui.current().getTiming().size(), "same state");

        // every view the window draws can be built from the snapshot
        SimulationSnapshot s = ui.current();
        check(SnapshotViews.timingRows(s).length == s.getTiming().size(), "timing view");
        check(SnapshotViews.stationRows(s.getGroups().get(0)).length == 3, "station view");
        check(SnapshotViews.intRegisterRows(s).length == 32 && SnapshotViews.fpRegisterRows(s).length == 32, "registers");
        check(SnapshotViews.cacheRows(s).length == 4, "cache view");
        check(SnapshotViews.statusLine(s) != null && SnapshotViews.eventsText(s) != null, "text views");
        List<String> queue = s.getQueue();
        check(queue.size() <= 8, "queue preview");
    }
}
