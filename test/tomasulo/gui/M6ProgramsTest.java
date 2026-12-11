package tomasulo.gui;

import static tomasulo.testutil.Check.check;
import static tomasulo.testutil.Check.equal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

import tomasulo.api.SimMode;
import tomasulo.api.SimulationSnapshot;
import tomasulo.api.SimulationSnapshot.TimingRow;
import tomasulo.memory.SimConfig;

public class M6ProgramsTest {
    public static void main(String[] args) throws IOException {
        stepThroughPdfExample();
        customConfiguration();
        registerPreload();
        System.out.println("All M6 program tests passed.");
    }

    private static String read(String name) throws IOException {
        return new String(Files.readAllBytes(Paths.get("tests", name)), StandardCharsets.UTF_8);
    }

    private static void row(List<TimingRow> rows, int index, String text, int issue, int start, int end, Integer write) {
        TimingRow r = rows.get(index);
        equal(text, r.getInstruction(), "row " + index + " instruction");
        equal(issue, r.getIssue(), "row " + index + " issue");
        equal(start, r.getExecStart(), "row " + index + " execution start");
        equal(end, r.getExecEnd(), "row " + index + " execution end");
        equal(write, r.getWriteBack(), "row " + index + " write result");
    }

    static void stepThroughPdfExample() throws IOException {
        SimConfig config = new SimConfig();
        config.setFpRegister(4, 2.0);
        config.setFpRegister(6, 1.0);
        SimulationController c = new SimulationController(TomasuloApp.createEngine());
        c.load(config, read("m6_step_through_pdf_example.txt"), SimMode.TOMASULO);

        c.runToEnd(SimulationController.DEFAULT_MAX_CYCLES);
        SimulationSnapshot end = c.current();
        check(end.isFinished(), "the example finishes");
        equal(32L, end.getIntRegister(1), "R1 after four iterations");
        equal(26, end.getTiming().size(), "2 setup instructions + 4 iterations of 6 instructions");
        List<TimingRow> rows = end.getTiming();
        row(rows, 0, "ADDI R1, R0, #0", 1, 2, 2, 3);
        row(rows, 1, "ADDI R2, R0, #32", 2, 3, 3, 4);
        row(rows, 2, "LOOP: L.D F0, 0(R1)", 3, 4, 14, 15);

        int last = c.getCycle();
        int[] timingRowsAtCycle = new int[last + 1];
        SimulationSnapshot[] seen = new SimulationSnapshot[last + 1];
        for (int cycle = last; cycle >= 0; cycle--) {
            equal(cycle, c.getCycle(), "Cycle after stepping back");
            seen[cycle] = c.current();
            timingRowsAtCycle[cycle] = c.current().getTiming().size();
            c.previous();
        }
        check(!c.canGoBack(), "reached cycle 0");
        equal(0, timingRowsAtCycle[0], "nothing issued at cycle 0");
        for (int cycle = 1; cycle <= last; cycle++) {
            c.next();
            equal(cycle, c.getCycle(), "Cycle after stepping forward");
            check(c.current() == seen[cycle], "cycle " + cycle + " shows the same snapshot going forward");
            boolean flushed = String.join(" ", c.current().getEvents()).contains("Flushed");
            check(timingRowsAtCycle[cycle] >= timingRowsAtCycle[cycle - 1] || flushed,
                    "Timing rows disappear only after a branch misprediction (cycle " + cycle + ")");
        }
    }

    static void customConfiguration() throws IOException {
        String program = read("m6_custom_configuration.txt");

        List<TimingRow> a = run(program, new SimConfig()).getTiming();
        row(a, 0, "L.D F0, 0(R1)", 1, 2, 12, 13);
        row(a, 1, "L.D F2, 8(R1)", 2, 13, 13, 14);
        row(a, 2, "ADD.D F4, F0, F2", 3, 15, 16, 17);
        row(a, 3, "ADD.D F6, F4, F2", 4, 18, 19, 20);
        row(a, 4, "MUL.D F8, F6, F0", 5, 21, 30, 31);
        row(a, 5, "S.D F8, 16(R1)", 6, 32, 42, null);

        SimConfig b = new SimConfig();
        b.setFpAddLatency(4);
        b.setFpMulLatency(6);
        b.setLoadLatency(1);
        b.setStoreLatency(1);
        b.setCacheHitLatency(2);
        b.setCacheMissPenalty(4);
        b.setCacheSize(32);
        b.setBlockSize(8);
        b.setFpAddStations(1);
        SimulationSnapshot endB = run(program, b);
        List<TimingRow> rb = endB.getTiming();
        row(rb, 0, "L.D F0, 0(R1)", 1, 2, 8, 9);
        row(rb, 1, "L.D F2, 8(R1)", 2, 3, 9, 10);
        row(rb, 2, "ADD.D F4, F0, F2", 3, 11, 14, 15);
        row(rb, 3, "ADD.D F6, F4, F2", 15, 16, 19, 20);
        row(rb, 4, "MUL.D F8, F6, F0", 16, 21, 26, 27);
        row(rb, 5, "S.D F8, 16(R1)", 17, 28, 34, null);
        equal(34, endB.getCycle(), "total cycles with the second configuration");
        equal(3, endB.getCache().getMisses(), "8-byte blocks: each access misses");
        equal(0, endB.getCache().getHits(), "no hits with 8-byte blocks");
    }

    static void registerPreload() throws IOException {
        SimConfig config = new SimConfig();
        config.setIntRegister(1, 16);
        config.setFpRegister(0, 1.5);
        config.setFpRegister(2, 2.25);
        SimulationController c = new SimulationController(TomasuloApp.createEngine());
        c.load(config, read("m6_register_preload.txt"), SimMode.TOMASULO);

        SimulationSnapshot start = c.current();
        equal("16", SnapshotViews.intRegisterRows(start)[1][1], "R1 shown at cycle 0");
        equal("1.5", SnapshotViews.fpRegisterRows(start)[0][1], "F0 shown at cycle 0");
        equal("2.25", SnapshotViews.fpRegisterRows(start)[2][1], "F2 shown at cycle 0");

        c.runToEnd(SimulationController.DEFAULT_MAX_CYCLES);
        SimulationSnapshot end = c.current();
        equal(16L, end.getIntRegister(1), "R1 is only read");
        equal(24L, end.getIntRegister(2), "R2 = R1 + 8");
        equal(12L, end.getIntRegister(3), "R3 = R1 - 4");
        equal(3.75, end.getFpRegister(4), "F4 = F0 + F2");
        equal(3.375, end.getFpRegister(6), "F6 = F0 * F2");
        equal(3.0, end.getFpRegister(8), "F8 loads address 16, which holds 3.0 from the initial data");
    }

    private static SimulationSnapshot run(String program, SimConfig config) {
        SimulationController c = new SimulationController(TomasuloApp.createEngine());
        c.load(config, program, SimMode.TOMASULO);
        c.runToEnd(SimulationController.DEFAULT_MAX_CYCLES);
        return c.current();
    }
}
