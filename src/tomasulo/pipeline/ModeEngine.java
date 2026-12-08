package tomasulo.pipeline;

import tomasulo.api.SimMode;
import tomasulo.api.SimulationEngine;
import tomasulo.api.SimulationSnapshot;
import tomasulo.memory.SimConfig;

/**
 * Lets the GUI's mode switch pick the engine: {@link SimMode#TOMASULO} goes to the engine given here (the real cycle
 * engine, M3's TomasuloEngine), {@link SimMode#REGULAR_PIPELINE} goes to the {@link RegularPipelineEngine}.
 */
public class ModeEngine implements SimulationEngine {
    private final SimulationEngine tomasulo;
    private final SimulationEngine regular = new RegularPipelineEngine();
    private SimulationEngine current;

    public ModeEngine(SimulationEngine tomasulo) {
        this.tomasulo = tomasulo;
        this.current = tomasulo;
    }

    @Override
    public void load(SimConfig config, String programText, SimMode mode) {
        SimulationEngine chosen = mode == SimMode.REGULAR_PIPELINE ? regular : tomasulo;
        chosen.load(config, programText, mode);
        current = chosen;
    }

    @Override
    public SimulationSnapshot snapshot() {
        return current.snapshot();
    }

    @Override
    public SimulationSnapshot step() {
        return current.step();
    }

    @Override
    public boolean isFinished() {
        return current.isFinished();
    }
}
