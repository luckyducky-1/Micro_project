package tomasulo.gui;

import java.util.ArrayList;
import java.util.List;

import tomasulo.api.SimMode;
import tomasulo.api.SimulationEngine;
import tomasulo.api.SimulationSnapshot;
import tomasulo.memory.SimConfig;

public class SimulationController {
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

    public SimulationSnapshot current() {
        return history.get(position);
    }

    boolean issueStalledAt(int cycle) {
        if (cycle < 0 || cycle > position) {
            return false;
        }
        for (String event : history.get(cycle).getEvents()) {
            if (event.startsWith("Issue stalls:")) {
                return true;
            }
        }
        return false;
    }

    public int getCycle() {
        return isLoaded() ? current().getCycle() : 0;
    }

    public boolean canGoBack() {
        return position > 0;
    }

    public boolean canGoForward() {
        return isLoaded() && (position < history.size() - 1 || !engine.isFinished());
    }

    public void next() {
        if (!canGoForward()) {
            return;
        }
        if (position == history.size() - 1) {
            history.add(engine.step());
        }
        position++;
    }

    public void previous() {
        if (canGoBack()) {
            position--;
        }
    }

    public boolean runToEnd(int maxCycles) {
        while (canGoForward() && getCycle() < maxCycles) {
            next();
        }
        return !canGoForward();
    }

    public void reset() {
        if (config != null) {
            load(config, program, mode);
        }
    }

    public void setMode(SimMode newMode) {
        if (config != null) {
            load(config, program, newMode);
        } else {
            mode = newMode;
        }
    }
}
