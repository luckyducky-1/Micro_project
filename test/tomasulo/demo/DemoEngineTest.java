package tomasulo.demo;

import static tomasulo.testutil.Check.check;
import static tomasulo.testutil.Check.equal;

import java.util.List;

import tomasulo.api.SimMode;
import tomasulo.api.SimulationException;
import tomasulo.api.SimulationSnapshot;
import tomasulo.api.SimulationSnapshot.TimingRow;
import tomasulo.memory.SimConfig;
import tomasulo.testutil.Programs;

/**
 * Checks the stand-in engine against cycle numbers worked out by hand. The GUI tests rely on these numbers, so if the
 * real engine replaces the demo, run these as a guide to where the two disagree (see docs/report/M6-gui.md).
 */
public class DemoEngineTest {
    public static final String PDF_EXAMPLE = Programs.PDF_EXAMPLE;

    public static void main(String[] args) {
        singleAddHasTheDocumentedTiming();
        addiUsesPreloadedRegister();
        rawDependencyWaitsForTheBus();
        fullStationStallsIssue();
        busConflictGoesToTheOldestInstruction();
        loadWaitsForOlderStoreToSameAddress();
        accessesToDifferentAddressesDoNotWait();
        pdfExampleRunsFourIterations();
        regularPipelineIsSlowerThanTomasulo();
        badInputIsReportedWithLineNumbers();
        System.out.println("All DemoEngine tests passed.");
    }

    /** Runs a program to the end and returns the last snapshot. */
    public static SimulationSnapshot run(String program, SimConfig config, SimMode mode) {
        DemoEngine engine = new DemoEngine();
        engine.load(config, program, mode);
        int guard = 0;
        while (!engine.isFinished()) {
            engine.step();
            check(++guard < 5000, "program did not finish within 5000 cycles");
        }
        return engine.snapshot();
    }

    static void singleAddHasTheDocumentedTiming() {
        SimConfig config = new SimConfig();
        config.setFpAddLatency(3);
        config.setFpRegister(0, 1.5);
        config.setFpRegister(2, 2.25);
        SimulationSnapshot end = run("ADD.D F4, F0, F2", config, SimMode.TOMASULO);

        TimingRow row = end.getTiming().get(0);
        equal(1, row.getIssue(), "issue cycle");
        equal(2, row.getExecStart(), "execution starts the cycle after issue");
        equal(4, row.getExecEnd(), "latency 3 runs cycles 2, 3, 4");
        equal(5, row.getWriteBack(), "write result the cycle after execution ends");
        equal(3.75, end.getFpRegister(4), "F4 = 1.5 + 2.25");
        equal(5, end.getCycle(), "finishes when the result is written");
        check(end.isFinished(), "finished flag");
    }

    static void addiUsesPreloadedRegister() {
        SimConfig config = new SimConfig();
        config.setIntRegister(1, 16);
        SimulationSnapshot end = run("ADDI R2, R1, #8", config, SimMode.TOMASULO);
        equal(24L, end.getIntRegister(2), "R2 = 16 + 8");
        equal(3, end.getTiming().get(0).getWriteBack(), "integer latency 1: issue 1, execute 2, write 3");
    }

    static void rawDependencyWaitsForTheBus() {
        SimConfig config = new SimConfig();
        config.setFpRegister(0, 1.0);
        SimulationSnapshot end = run("ADD.D F2, F0, F0\nADD.D F4, F2, F0", config, SimMode.TOMASULO);
        TimingRow second = end.getTiming().get(1);
        equal(2, second.getIssue(), "second issues one cycle later");
        equal(5, second.getExecStart(), "starts the cycle after F2 is broadcast in cycle 4");
        equal(7, second.getWriteBack(), "latency 2: execute 5-6, write 7");
        equal(3.0, end.getFpRegister(4), "F4 = (1 + 1) + 1");
    }

    static void fullStationStallsIssue() {
        SimConfig config = new SimConfig();
        config.setFpAddStations(1);
        SimulationSnapshot end = run("ADD.D F2, F0, F0\nADD.D F4, F0, F0", config, SimMode.TOMASULO);
        equal(4, end.getTiming().get(1).getIssue(), "second add waits until the only station is freed in cycle 4");
    }

    static void busConflictGoesToTheOldestInstruction() {
        SimConfig config = new SimConfig();
        config.setFpAddLatency(3);
        config.setFpMulLatency(2);
        DemoEngine engine = new DemoEngine();
        engine.load(config, "ADD.D F2, F0, F0\nMUL.D F4, F0, F0", SimMode.TOMASULO);
        SimulationSnapshot atFive = null;
        while (!engine.isFinished()) {
            SimulationSnapshot s = engine.step();
            if (s.getCycle() == 5) {
                atFive = s;
            }
        }
        SimulationSnapshot end = engine.snapshot();
        equal(4, end.getTiming().get(0).getExecEnd(), "add finishes executing in cycle 4");
        equal(4, end.getTiming().get(1).getExecEnd(), "mul finishes executing in cycle 4 too");
        equal(5, end.getTiming().get(0).getWriteBack(), "oldest (add) gets the bus first");
        equal(6, end.getTiming().get(1).getWriteBack(), "mul waits one cycle");
        equal("Add1", atFive.getCdb().getTag(), "bus holds the add result in cycle 5");
        equal("[Mul1]", atFive.getCdbWaiting().toString(), "mul is listed as waiting");
    }

    static void loadWaitsForOlderStoreToSameAddress() {
        SimulationSnapshot end = run("S.D F2, 0(R1)\nL.D F4, 0(R1)", new SimConfig(), SimMode.TOMASULO);
        TimingRow store = end.getTiming().get(0);
        TimingRow load = end.getTiming().get(1);
        check(load.getExecStart() > store.getWriteBack(),
                "load must start after the store wrote memory (load start " + load.getExecStart()
                        + ", store write " + store.getWriteBack() + ")");
    }

    static void accessesToDifferentAddressesDoNotWait() {
        SimulationSnapshot end = run("S.D F2, 0(R1)\nL.D F4, 8(R1)", new SimConfig(), SimMode.TOMASULO);
        equal(3, end.getTiming().get(1).getExecStart(), "load to another address starts the cycle after it issues");
    }

    static void pdfExampleRunsFourIterations() {
        SimConfig config = new SimConfig();
        config.setFpRegister(4, 2.0);
        config.setFpRegister(6, 1.0);
        SimulationSnapshot end = run(PDF_EXAMPLE, config, SimMode.TOMASULO);
        check(end.isFinished(), "finished");
        equal(32L, end.getIntRegister(1), "R1 counts 0, 8, 16, 24, 32");
        equal(1.0, end.getFpRegister(2), "F2 = 0 * 2 + 1 in the last iteration (memory starts at zero)");
        List<TimingRow> rows = end.getTiming();
        equal(2 + 4 * 6, rows.size(), "2 setup instructions + 4 iterations of 6");
        equal(4, rows.get(rows.size() - 1).getIteration(), "last row belongs to iteration 4");
    }

    static void regularPipelineIsSlowerThanTomasulo() {
        SimConfig config = new SimConfig();
        int tomasulo = run(PDF_EXAMPLE, config, SimMode.TOMASULO).getCycle();
        int regular = run(PDF_EXAMPLE, config, SimMode.REGULAR_PIPELINE).getCycle();
        check(regular > tomasulo, "regular pipeline (" + regular + " cycles) should take longer than Tomasulo ("
                + tomasulo + " cycles)");
    }

    static void badInputIsReportedWithLineNumbers() {
        expectError("ADDI R1, R0, #0\nFOO R1", "Line 2");
        expectError("BNE R1, R2, NOWHERE", "NOWHERE");
        expectError("ADD.D F40, F0, F2", "Line 1");
        expectError("L.D F0, R1", "Line 1");
        expectError("ADDI R1, R0, #x", "Line 1");
    }

    private static void expectError(String program, String mustMention) {
        try {
            new DemoEngine().load(new SimConfig(), program, SimMode.TOMASULO);
        } catch (SimulationException ex) {
            check(ex.getMessage().contains(mustMention), "message '" + ex.getMessage() + "' should mention " + mustMention);
            return;
        }
        throw new AssertionError("expected an error for: " + program);
    }
}
