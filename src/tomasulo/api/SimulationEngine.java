package tomasulo.api;

import tomasulo.memory.SimConfig;

/**
 * What the GUI needs from the simulator core (written by M6, to be implemented by M3's cycle engine).
 *
 * <p>The GUI never looks inside an engine. It loads a program, asks for one cycle at a time and draws the
 * {@link SimulationSnapshot} it gets back. Stepping backwards is done by the GUI, which keeps every snapshot.
 */
public interface SimulationEngine {

    /**
     * Parses the program, applies the configuration and goes back to cycle 0.
     *
     * @throws SimulationException if the program or configuration is invalid; the message names the problem
     */
    void load(SimConfig config, String programText, SimMode mode);

    /** The state right now. Right after {@link #load} this is cycle 0, before anything has issued. */
    SimulationSnapshot snapshot();

    /** Runs one more cycle and returns the new state. Once the program has finished it returns the same state. */
    SimulationSnapshot step();

    /** True when every instruction has written its result and nothing is left to issue. */
    boolean isFinished();
}
