package tomasulo.api;

import tomasulo.memory.SimConfig;

public interface SimulationEngine {
    void load(SimConfig config, String programText, SimMode mode);

    SimulationSnapshot snapshot();

    SimulationSnapshot step();

    boolean isFinished();
}
