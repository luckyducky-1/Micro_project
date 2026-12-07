package tomasulo.gui;

import java.util.ArrayList;
import java.util.List;

import tomasulo.api.SimMode;
import tomasulo.api.SimulationEngine;
import tomasulo.api.SimulationSnapshot;
import tomasulo.memory.SimConfig;

/**
 * Drives an engine for the GUI: next, previous, run to end, reset and mode switch.
 *
 * <p>The engine only moves forward. This class keeps every snapshot it has produced, so "previous cycle" is just a
 * move back through that list. Stepping forward again after going back replays the saved snapshots first, then asks
 * the engine for new ones. Nothing here touches Swing, so it can be tested on its own.
 */
public class SimulationController {
    /** Stops "run to end" on programs that never finish, such as a loop whose branch is always taken. */
    public static final int DEFAULT_MAX_CYCLES = 10000;

    private final SimulationEngine engine;
    private final List<SimulationSnapshot> history = new ArrayList<>();
    private int position = -1;
    private SimConfig config;
    private String program;
    private SimMode mode = SimMode.TOMASULO;

    public SimulationController(SimulationEngine engine) {
        this.engine = engine;
    }

    /**
     * Loads a program and goes to cycle 0.
     *
     * @throws tomasulo.api.SimulationException if the engine rejects the program or configuration; the controller
     *         is then left empty
     */
    public void load(SimConfig config, String program, SimMode mode) {
        history.clear();
        position = -1;
        this.config = null;
        engine.load(config, program, mode);
        this.config = config;
        this.program = program;
        this.mode = mode;
        history.add(engine.snapshot());
        position = 0;
    }

    public boolean isLoaded() {
        return position >= 0;
    }

    public SimMode getMode() {
        return mode;
    }

    /** The snapshot being shown. Only call when {@link #isLoaded()}. */
    public SimulationSnapshot current() {
        return history.get(position);
    }

    public int getCycle() {
        return isLoaded() ? current().getCycle() : 0;
    }

    public boolean canGoBack() {
        return position > 0;
    }

    /** True if there is a saved later cycle, or the engine can still run another one. */
    public boolean canGoForward() {
        return isLoaded() && (position < history.size() - 1 || !engine.isFinished());
    }

    /** Moves one cycle forward. Does nothing at the end of the program. */
    public void next() {
        if (!canGoForward()) {
            return;
        }
        if (position == history.size() - 1) {
            history.add(engine.step());
        }
        position++;
    }

    /** Moves one cycle back. Does nothing at cycle 0. */
    public void previous() {
        if (canGoBack()) {
            position--;
        }
    }

    /**
     * Steps until the program finishes or {@code maxCycles} cycles have been run in total.
     *
     * @return true if the program finished, false if it was stopped by the limit
     */
    public boolean runToEnd(int maxCycles) {
        while (canGoForward() && getCycle() < maxCycles) {
            next();
        }
        return !canGoForward();
    }

    /** Goes back to cycle 0 of the same program and configuration, forgetting later cycles. */
    public void reset() {
        if (config != null) {
            load(config, program, mode);
        }
    }

    /** Runs the same program again in another mode, from cycle 0. */
    public void setMode(SimMode newMode) {
        if (config != null) {
            load(config, program, newMode);
        } else {
            mode = newMode;
        }
    }
}
