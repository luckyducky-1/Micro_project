package tomasulo.pipeline;

import java.util.ArrayList;
import java.util.List;

import tomasulo.api.SimMode;
import tomasulo.api.SimulationEngine;
import tomasulo.api.SimulationSnapshot;
import tomasulo.api.SimulationSnapshot.TimingRow;
import tomasulo.memory.SimConfig;
import tomasulo.testing.TestRunner;

/**
 * Runs any engine to the end in one call and returns its timing table in the format of
 * {@link TestRunner}. This lets {@code TestRunner} check the regular pipeline against hand-traced tables, and lets
 * tests compare the cycle counts of the two modes.
 */
public class RegularPipelineRunner implements TestRunner.ProgramRunner {
    private final SimulationEngine engine;
    private final SimMode mode;
    private int lastCycleCount;

    /** A runner for the regular pipeline. */
    public RegularPipelineRunner() {
        this(new RegularPipelineEngine(), SimMode.REGULAR_PIPELINE);
    }

    public RegularPipelineRunner(SimulationEngine engine, SimMode mode) {
        this.engine = engine;
        this.mode = mode;
    }

    @Override
    public List<TestRunner.Row> run(SimConfig config, String programText) {
        engine.load(config, programText, mode);
        SimulationSnapshot last = engine.snapshot();
        while (!engine.isFinished()) {
            last = engine.step();
        }
        lastCycleCount = last.getCycle();
        List<TestRunner.Row> rows = new ArrayList<>();
        for (TimingRow r : last.getTiming()) {
            rows.add(new TestRunner.Row(r.getInstruction(), r.getIssue(), r.getExecStart(), r.getExecEnd(),
                    r.getWriteBack()));
        }
        return rows;
    }

    /** The number of cycles the last run took. */
    public int getLastCycleCount() {
        return lastCycleCount;
    }
}
