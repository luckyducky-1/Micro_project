package tomasulo.pipeline;

import static tomasulo.testutil.Check.check;
import static tomasulo.testutil.Check.equal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import tomasulo.api.SimMode;
import tomasulo.api.SimulationEngine;
import tomasulo.api.SimulationException;
import tomasulo.api.SimulationSnapshot;
import tomasulo.engine.TomasuloEngine;
import tomasulo.memory.SimConfig;
import tomasulo.parser.ParseException;
import tomasulo.testing.TestRunner;

/** Tests for the regular pipeline, the mode switch and the M1 test programs. Run main; it throws on failure. */
public class RegularPipelineEngineTest {
    static final Path TESTS = Paths.get("tests");

    public static void main(String[] args) throws IOException {
        pdfExampleMatchesTheHandTracedTable();
        modeComparisonMatchesTheHandTracedTable();
        modeComparisonRegularIsSlowerThanTomasulo();
        rawHazardStallsUntilTheProducerHasWrittenBack();
        writeBackIsInProgramOrder();
        divisionsArePipelined();
        forwardedValueIsUsedBeforeTheRegisterIsWritten();
        loadResultIsForwardedToo();
        nothingIssuesBehindABranchUntilItEnds();
        memoryOperationsUseOneMemoryPortInOrder();
        storeThenLoadGivesTheStoredValue();
        loadAndStoreLatencyComeBeforeTheCache();
        singleAndDoublePrecisionAndIntegerResults();
        anOperandIsReadWhenTheInstructionStarts();
        startsWithTheSharedInitialMemory();
        snapshotShowsMemoryChangingAfterAStore();
        memoryTooSmallForTheInitialDataIsRejected();
        snapshotsStepOneCycleAtATimeAndStayFinished();
        snapshotShowsStallsAndStatus();
        badProgramsAndBadConfigurationAreRejected();
        addressOutsideMemoryIsReported();
        endlessLoopStops();
        modeEngineChoosesTheEngineByMode();
        System.out.println("All regular pipeline tests passed.");
    }

    static String read(String name) throws IOException {
        return new String(Files.readAllBytes(TESTS.resolve(name)), StandardCharsets.UTF_8);
    }

    static List<TestRunner.Row> runRegular(SimConfig config, String program) {
        return new RegularPipelineRunner().run(config, program);
    }

    static SimulationSnapshot runToEnd(SimConfig config, String program) {
        RegularPipelineEngine engine = new RegularPipelineEngine();
        engine.load(config, program, SimMode.REGULAR_PIPELINE);
        SimulationSnapshot last = engine.snapshot();
        while (!engine.isFinished()) {
            last = engine.step();
        }
        return last;
    }

    /** Same rule as Tomasulo mode: load/store latency (address calculation) + the cache time. */
    static void loadAndStoreLatencyComeBeforeTheCache() {
        SimConfig c = new SimConfig();
        c.setLoadLatency(3);
        c.setStoreLatency(2);
        List<TestRunner.Row> t = runRegular(c, "L.D F0, 0(R0)\nS.D F0, 8(R0)");
        equal(2, t.get(0).execStart, "L.D starts");
        equal(15, t.get(0).execEnd, "L.D = 3 + (1 + 10) cycles");
        equal(16, t.get(1).execStart, "S.D takes F0 by forwarding");
        equal(18, t.get(1).execEnd, "S.D = 2 + 1 cycles");
    }

    static void pdfExampleMatchesTheHandTracedTable() throws IOException {
        List<String> problems = new TestRunner(new RegularPipelineRunner())
                .check(TESTS.resolve("m1_pdf_example.txt"), TESTS.resolve("m1_pdf_example.regular.expected"));
        check(problems.isEmpty(), "m1_pdf_example: " + problems);
    }

    static void modeComparisonMatchesTheHandTracedTable() throws IOException {
        List<String> problems = new TestRunner(new RegularPipelineRunner())
                .check(TESTS.resolve("m1_mode_comparison.txt"), TESTS.resolve("m1_mode_comparison.regular.expected"));
        check(problems.isEmpty(), "m1_mode_comparison: " + problems);
    }

    /** The Tomasulo table is hand traced too (tests/m1_mode_comparison.expected); both modes are compared by cycle. */
    static void modeComparisonRegularIsSlowerThanTomasulo() throws IOException {
        int regular = lastCycle(TESTS.resolve("m1_mode_comparison.regular.expected"));
        int tomasulo = lastCycle(TESTS.resolve("m1_mode_comparison.expected"));
        check(tomasulo < regular, "Tomasulo (" + tomasulo + ") must finish before the regular pipeline (" + regular + ")");
        SimulationSnapshot run = runToEnd(new SimConfig(), read("m1_mode_comparison.txt"));
        equal(regular, run.getCycle(), "the engine finishes in the cycle of the regular table");
    }

    private static int lastCycle(Path expected) throws IOException {
        int last = 0;
        for (String line : Files.readAllLines(expected, StandardCharsets.UTF_8)) {
            if (line.startsWith("#") || !line.contains("|")) {
                continue;
            }
            for (String cell : line.split("\\|")) {
                String c = cell.trim();
                if (c.matches("\\d+")) {
                    last = Math.max(last, Integer.parseInt(c));
                }
            }
        }
        return last;
    }

    static void rawHazardStallsUntilTheProducerHasWrittenBack() {
        List<TestRunner.Row> rows = runRegular(new SimConfig(), "ADD.D F2, F4, F6\nADD.D F8, F2, F6");
        equal(1, rows.get(0).issue, "first issue");
        equal(2, rows.get(0).execStart, "first start");
        equal(3, rows.get(0).execEnd, "first end (2 cycles)");
        equal(4, rows.get(0).writeBack, "first write-back");
        equal(2, rows.get(1).issue, "the dependent one issues right behind");
        equal(4, rows.get(1).execStart, "but starts the cycle after F2 was computed, not after it was written (forwarding)");
        equal(5, rows.get(1).execEnd, "dependent end");
        equal(6, rows.get(1).writeBack, "dependent write-back");
        check(rows.get(1).execStart <= rows.get(0).writeBack, "it starts no later than the producer's write-back");
    }

    static void writeBackIsInProgramOrder() {
        // DIV.D takes 40 cycles; the independent ADD.D finishes long before, but writes back after it.
        List<TestRunner.Row> rows = runRegular(new SimConfig(), "DIV.D F2, F4, F6\nADD.D F8, F10, F12");
        equal(41, rows.get(0).execEnd, "DIV.D runs 2..41");
        equal(42, rows.get(0).writeBack, "DIV.D write-back");
        equal(3, rows.get(1).execStart, "the ADD.D starts right behind it (units are pipelined)");
        equal(4, rows.get(1).execEnd, "and finishes in cycle 4");
        equal(43, rows.get(1).writeBack, "but writes back only after the older DIV.D");
    }

    static void divisionsArePipelined() {
        // The project description requires every FP operation, DIV.D included, to be pipelined: a second
        // independent DIV.D starts the next cycle, it does not wait for the first (40 cycles) to finish.
        List<TestRunner.Row> rows = runRegular(new SimConfig(), "DIV.D F2, F4, F6\nDIV.D F8, F10, F12\nMUL.D F14, F16, F18");
        equal(2, rows.get(0).execStart, "first DIV.D start");
        equal(3, rows.get(1).execStart, "second DIV.D starts one cycle later");
        equal(4, rows.get(2).execStart, "a MUL.D right behind them starts one cycle later again");
        equal(41, rows.get(0).execEnd, "first DIV.D end");
        equal(42, rows.get(1).execEnd, "second DIV.D end, 40 cycles after its start");
        equal(42, rows.get(0).writeBack, "write-backs stay in order, one per cycle");
        equal(43, rows.get(1).writeBack, "second write-back");
        equal(44, rows.get(2).writeBack, "MUL.D write-back");
    }

    static void forwardedValueIsUsedBeforeTheRegisterIsWritten() {
        // The DIV.D (40 cycles) is older, so ADD.D #2 cannot write F8 until cycle 43. ADD.D #3 still starts in
        // cycle 5, right after ADD.D #2 finished, with F8 forwarded.
        SimConfig c = new SimConfig();
        c.setFpRegister(6, 2.0);
        c.setFpRegister(10, 1.5);
        c.setFpRegister(12, 0.25);
        String program = "DIV.D F2, F4, F6\nADD.D F8, F10, F12\nADD.D F14, F8, F12";
        List<TestRunner.Row> rows = runRegular(c, program);
        equal(4, rows.get(1).execEnd, "ADD.D #2 ends in 4");
        equal(43, rows.get(1).writeBack, "but writes back only after the older DIV.D (43)");
        equal(5, rows.get(2).execStart, "ADD.D #3 starts right after it, before F8 is written");
        equal(44, rows.get(2).writeBack, "and writes back in order");
        SimulationSnapshot s = runToEnd(c, program);
        check(s.getFpRegister(8) == 1.75, "F8 = 1.5 + 0.25");
        check(s.getFpRegister(14) == 2.0, "F14 used the forwarded F8: 1.75 + 0.25, got " + s.getFpRegister(14));
    }

    static void loadResultIsForwardedToo() {
        // L.D 0(R1) misses (2..12); the dependent MUL.D starts in 13 with the loaded 4.0 (address 0 holds 4.0).
        SimConfig c = new SimConfig();
        c.setFpRegister(4, 2.5);
        String program = "L.D F0, 0(R1)\nMUL.D F2, F0, F4\nS.D F2, 16(R1)";
        List<TestRunner.Row> rows = runRegular(c, program);
        equal(12, rows.get(0).execEnd, "load end");
        equal(13, rows.get(1).execStart, "MUL.D starts the cycle after the load finished");
        equal(23, rows.get(2).execStart, "S.D starts the cycle after the MUL.D finished");
        SimulationSnapshot s = runToEnd(c, program);
        check(s.getMemory().readDouble(16) == 10.0, "the store wrote 4.0 * 2.5 = 10.0, got " + s.getMemory().readDouble(16));
    }

    static void nothingIssuesBehindABranchUntilItEnds() {
        SimConfig c = new SimConfig();
        c.setIntRegister(1, 1);
        c.setBranchLatency(3);
        List<TestRunner.Row> rows = runRegular(c, "BEQ R1, R0, END\nADDI R2, R0, #5\nEND:");
        // BEQ: R1=1, R0=0, not taken. Issue 1, start 2, 3 cycles: 2..4. Next issues in 5.
        equal(4, rows.get(0).execEnd, "branch end");
        equal(5, rows.get(1).issue, "the next instruction issues the cycle after the branch ended");
        equal(null, rows.get(0).writeBack, "branches have no write-back");

        // Taken branch skips the ADDI: only one row after BEQ.
        c.setIntRegister(1, 0);
        rows = runRegular(c, "BEQ R1, R0, END\nADDI R2, R0, #5\nEND:\nADDI R3, R0, #7");
        equal(2, rows.size(), "the skipped ADDI never appears");
        equal(5, rows.get(1).issue, "the target issues the cycle after the branch ended");
    }

    static void memoryOperationsUseOneMemoryPortInOrder() {
        // Different blocks: first load misses (11 cycles), second load must wait for the port even though independent.
        SimConfig c = new SimConfig();
        c.setIntRegister(2, 32);
        List<TestRunner.Row> rows = runRegular(c, "L.D F0, 0(R1)\nL.D F2, 0(R2)");
        equal(2, rows.get(0).execStart, "first load start");
        equal(12, rows.get(0).execEnd, "first load end (miss: 1 + 10)");
        equal(2, rows.get(1).issue, "second load issues behind it");
        equal(13, rows.get(1).execStart, "second load waits for the memory port");
        equal(23, rows.get(1).execEnd, "second load also misses");
        equal(24, rows.get(1).writeBack, "and writes back after the first");
    }

    static void storeThenLoadGivesTheStoredValue() {
        SimConfig c = new SimConfig();
        c.setFpRegister(2, 3.25);
        c.setIntRegister(1, 16);
        SimulationSnapshot s = runToEnd(c, "S.D F2, 0(R1)\nL.D F6, 0(R1)");
        check(s.getFpRegister(6) == 3.25, "the load must read what the store wrote, got " + s.getFpRegister(6));
        check(s.getCache().getMisses() == 1 && s.getCache().getHits() == 1, "store misses the block, load hits it");
    }

    static void singleAndDoublePrecisionAndIntegerResults() {
        SimConfig c = new SimConfig();
        c.setFpRegister(1, 0.1);
        c.setFpRegister(2, 0.2);
        c.setFpRegister(4, 6.0);
        c.setFpRegister(5, 4.0);
        c.setIntRegister(1, 40);
        SimulationSnapshot s = runToEnd(c, String.join("\n",
                "ADD.D F10, F1, F2", "ADD.S F11, F1, F2", "DIV.D F12, F4, F5", "SUB.D F13, F5, F4",
                "MUL.D F14, F4, F5", "ADDI R2, R1, #2", "SUBI R3, R1, #50", "ADDI R0, R1, #9"));
        check(s.getFpRegister(10) == 0.1 + 0.2, "ADD.D is double precision");
        check(s.getFpRegister(11) == (double) (0.1f + 0.2f), "ADD.S is single precision");
        check(s.getFpRegister(12) == 1.5, "DIV.D");
        check(s.getFpRegister(13) == -2.0, "SUB.D");
        check(s.getFpRegister(14) == 24.0, "MUL.D");
        equal(42L, s.getIntRegister(2), "ADDI");
        equal(-10L, s.getIntRegister(3), "SUBI");
        equal(0L, s.getIntRegister(0), "R0 stays zero");
    }

    static void anOperandIsReadWhenTheInstructionStarts() {
        // S.D reads F2 when it starts (cycle 4). The ADD.D behind it writes F2 later: the store must keep the old value.
        SimConfig c = new SimConfig();
        c.setFpRegister(2, 9.0);
        c.setFpRegister(4, 1.0);
        c.setFpRegister(6, 1.0);
        c.setIntRegister(1, 8);
        SimulationSnapshot s = runToEnd(c, "S.D F2, 0(R1)\nADD.D F2, F4, F6\nL.D F8, 0(R1)");
        check(s.getFpRegister(2) == 2.0, "F2 ends with the ADD.D result");
        check(s.getFpRegister(8) == 9.0, "memory holds the value F2 had when the store started");
    }

    static void startsWithTheSharedInitialMemory() {
        RegularPipelineEngine engine = new RegularPipelineEngine();
        engine.load(new SimConfig(), "L.D F0, 0(R1)\nL.D F2, 40(R1)", SimMode.REGULAR_PIPELINE);
        tomasulo.memory.Memory m = engine.snapshot().getMemory();
        check(m != null, "the snapshot carries the memory, even at cycle 0");
        double[] expected = {4.0, 2.0, 3.0, 6.0, 5.0, 10.0, 7.0, 8.0, 9.0, 9.0};
        for (int i = 0; i < expected.length; i++) {
            check(m.readDouble(i * 8) == expected[i], "address " + (i * 8) + " holds " + expected[i]);
        }
        check(m.readDouble(80) == 0.0, "memory after the initial data is zero");
        while (!engine.isFinished()) {
            engine.step();
        }
        SimulationSnapshot end = engine.snapshot();
        check(end.getFpRegister(0) == 4.0 && end.getFpRegister(2) == 10.0, "loads read the initial values");
        check(end.getCache().getMisses() == 2, "the cache starts empty: both loads miss (blocks 0 and 2)");
    }

    static void snapshotShowsMemoryChangingAfterAStore() {
        SimConfig c = new SimConfig();
        c.setFpRegister(2, 7.5);
        c.setIntRegister(1, 16);
        RegularPipelineEngine engine = new RegularPipelineEngine();
        engine.load(c, "S.D F2, 0(R1)", SimMode.REGULAR_PIPELINE);
        SimulationSnapshot before = engine.snapshot();
        SimulationSnapshot last = before;
        while (!engine.isFinished()) {
            last = engine.step();
        }
        check(before.getMemory().readDouble(16) == 3.0, "an earlier snapshot keeps the old value");
        check(last.getMemory().readDouble(16) == 7.5, "the final snapshot shows the stored value");
        check(last.getMemory().readDouble(0) == 4.0, "the other values are untouched");
    }

    static void memoryTooSmallForTheInitialDataIsRejected() {
        SimConfig c = new SimConfig();
        c.setMemorySize(64);
        try {
            new RegularPipelineEngine().load(c, "ADDI R1, R0, #1", SimMode.REGULAR_PIPELINE);
            throw new AssertionError("a memory smaller than the initial data must be rejected");
        } catch (SimulationException e) {
            check(e.getMessage().contains("80 bytes"), "the message names the minimum: " + e.getMessage());
        }
    }

    static void snapshotsStepOneCycleAtATimeAndStayFinished() {
        RegularPipelineEngine engine = new RegularPipelineEngine();
        engine.load(new SimConfig(), "ADDI R1, R0, #1", SimMode.REGULAR_PIPELINE);
        equal(0, engine.snapshot().getCycle(), "cycle 0 after load");
        check(engine.snapshot().getTiming().isEmpty(), "nothing issued at cycle 0");
        equal(SimMode.REGULAR_PIPELINE, engine.snapshot().getMode(), "mode in the snapshot");
        equal(1, engine.step().getCycle(), "one step, one cycle");
        check(!engine.isFinished(), "not finished after the issue cycle");
        while (!engine.isFinished()) {
            engine.step();
        }
        int end = engine.snapshot().getCycle();
        equal(3, end, "issue 1, execute 2, write-back 3");
        equal(end, engine.step().getCycle(), "stepping after the end changes nothing");
        equal(1L, engine.snapshot().getIntRegister(1), "R1 written");
        check(engine.snapshot().isFinished(), "finished flag");
        // load() goes back to cycle 0 and clears everything
        engine.load(new SimConfig(), "ADDI R1, R0, #1", SimMode.REGULAR_PIPELINE);
        equal(0, engine.snapshot().getCycle(), "reset by load");
        equal(0L, engine.snapshot().getIntRegister(1), "registers reset");
    }

    static void snapshotShowsStallsAndStatus() {
        RegularPipelineEngine engine = new RegularPipelineEngine();
        engine.load(new SimConfig(), "MUL.D F2, F4, F6\nADD.D F8, F2, F6\nADDI R1, R0, #1", SimMode.REGULAR_PIPELINE);
        SimulationSnapshot s = engine.step(); // cycle 1: MUL.D issued
        equal("I1", s.getFpStatus(2), "F2 is waiting for I1");
        engine.step(); // cycle 2: MUL.D starts, ADD.D issues
        s = engine.step(); // cycle 3: ADD.D cannot start
        boolean stallMentioned = false;
        for (String e : s.getEvents()) {
            stallMentioned |= e.contains("cannot start") && e.contains("I1");
        }
        check(stallMentioned, "the events explain the stall: " + s.getEvents());
        SimulationSnapshot.StationRow slot = s.getGroups().get(0).getRows().get(0);
        check(slot.isBusy() && "ADD.D".equals(slot.getOp()), "the issue slot holds the ADD.D");
        equal("I1", slot.getQj(), "ADD.D waits for I1 through Qj");
        equal(1, s.getQueue().size(), "one instruction still to issue");
        check(s.getGroups().get(0).getRows().size() == 2, "issue slot + the running MUL.D");
    }

    static void badProgramsAndBadConfigurationAreRejected() {
        RegularPipelineEngine engine = new RegularPipelineEngine();
        try {
            engine.load(new SimConfig(), "FOO R1", SimMode.REGULAR_PIPELINE);
            throw new AssertionError("a bad program must be rejected");
        } catch (ParseException e) {
            check(e.getMessage().startsWith("Line 1:"), "the message starts with the line number");
        }
        SimConfig bad = new SimConfig();
        bad.setBlockSize(3);
        try {
            engine.load(bad, "ADDI R1, R0, #1", SimMode.REGULAR_PIPELINE);
            throw new AssertionError("a bad configuration must be rejected");
        } catch (SimulationException e) {
            check(e.getMessage().contains("Block size"), "the message names the block size: " + e.getMessage());
        }
    }

    static void addressOutsideMemoryIsReported() {
        SimConfig c = new SimConfig();
        c.setIntRegister(1, 2000);
        try {
            runToEnd(c, "L.D F0, 0(R1)");
            throw new AssertionError("an address outside memory must be reported");
        } catch (SimulationException e) {
            check(e.getMessage().contains("2000") && e.getMessage().contains("1023"),
                    "the message names the address and the limit: " + e.getMessage());
        }
    }

    static void endlessLoopStops() {
        try {
            RegularPipelineEngine engine = new RegularPipelineEngine();
            engine.maxCycles = 200;
            engine.load(new SimConfig(), "LOOP:\nBEQ R0, R0, LOOP", SimMode.REGULAR_PIPELINE);
            while (!engine.isFinished()) {
                engine.step();
            }
            throw new AssertionError("an endless loop must be stopped");
        } catch (SimulationException e) {
            check(e.getMessage().contains("did not finish"), e.getMessage());
        }
    }

    static void modeEngineChoosesTheEngineByMode() {
        ModeEngine engine = new ModeEngine(new TomasuloEngine());
        String program = "ADDI R1, R0, #1";
        engine.load(new SimConfig(), program, SimMode.REGULAR_PIPELINE);
        equal(SimMode.REGULAR_PIPELINE, engine.snapshot().getMode(), "regular mode runs the regular engine");
        check(engine.snapshot().getGroups().get(0).getName().equals("Pipeline"), "its own station view");
        engine.load(new SimConfig(), program, SimMode.TOMASULO);
        equal(SimMode.TOMASULO, engine.snapshot().getMode(), "Tomasulo mode goes to the other engine");
        SimulationEngine same = engine;
        while (!same.isFinished()) {
            same.step();
        }
        check(same.snapshot().isFinished(), "it runs to the end");
        List<String> names = new ArrayList<>();
        for (SimulationSnapshot.StationGroupView g : same.snapshot().getGroups()) {
            names.add(g.getName());
        }
        check(!names.contains("Pipeline"), "the Tomasulo engine shows its stations, not the pipeline view");
    }
}
