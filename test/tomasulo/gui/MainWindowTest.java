package tomasulo.gui;

import static tomasulo.testutil.Check.check;
import static tomasulo.testutil.Check.equal;

import java.awt.GraphicsEnvironment;
import java.lang.reflect.InvocationTargetException;

import javax.swing.SwingUtilities;

import tomasulo.api.SimMode;
import tomasulo.demo.DemoEngine;

/**
 * Drives the real window: type into the setup screen, press the buttons, read the result. Needs a display, so it
 * says "skipped" on a headless machine instead of failing.
 */
public class MainWindowTest {
    public static void main(String[] args) throws Exception {
        if (GraphicsEnvironment.isHeadless()) {
            System.out.println("MainWindow tests skipped: no display.");
            return;
        }
        onEventThread(MainWindowTest::registerPreloadReachesTheSimulation);
        onEventThread(MainWindowTest::customLatencyChangesTheTiming);
        onEventThread(MainWindowTest::badInputStaysOnTheSetupScreen);
        onEventThread(MainWindowTest::stepControlsMoveThroughCycles);
        System.out.println("All MainWindow tests passed.");
    }

    private static void onEventThread(Runnable test) throws InterruptedException, InvocationTargetException {
        SwingUtilities.invokeAndWait(test);
    }

    private static MainWindow window() {
        return new MainWindow(new DemoEngine());
    }

    static void registerPreloadReachesTheSimulation() {
        MainWindow w = window();
        try {
            w.setupPanel().setProgramText("ADDI R2, R1, #8\nADD.D F4, F0, F2");
            w.setupPanel().setIntRegister(1, "16");
            w.setupPanel().setFpRegister(0, "1.5");
            w.setupPanel().setFpRegister(2, "2.25");
            w.startSimulation();
            equal(w.simulationPanel(), w.tabs().getSelectedComponent(), "Start switches to the Simulation tab");
            equal(16L, w.controller().current().getIntRegister(1), "R1 is visible at cycle 0");
            w.runToEnd();
            equal(24L, w.controller().current().getIntRegister(2), "R2 = preloaded R1 + 8");
            equal(3.75, w.controller().current().getFpRegister(4), "F4 = preloaded F0 + F2");
        } finally {
            w.dispose();
        }
    }

    static void customLatencyChangesTheTiming() {
        MainWindow w = window();
        try {
            w.setupPanel().setProgramText("ADD.D F4, F0, F2");
            w.setupPanel().setField("fpAddLatency", "6");
            w.startSimulation();
            w.runToEnd();
            equal(1 + 1 + 6, w.controller().current().getTiming().get(0).getWriteBack(),
                    "latency 6: issue 1, execute 2-7, write 8");
        } finally {
            w.dispose();
        }
    }

    static void badInputStaysOnTheSetupScreen() {
        // The dialog would block the test, so check the form directly: it must report the problem and not load.
        MainWindow w = window();
        try {
            w.setupPanel().setField("blockSize", "12");
            check(!w.setupPanel().readConfig().isValid(), "block size 12 is invalid");
            check(!w.controller().isLoaded(), "nothing was loaded");
            equal(w.setupPanel(), w.tabs().getSelectedComponent(), "still on the Setup tab");
        } finally {
            w.dispose();
        }
    }

    static void stepControlsMoveThroughCycles() {
        MainWindow w = window();
        try {
            w.setupPanel().setProgramText("ADD.D F4, F0, F2");
            w.startSimulation();
            w.stepForward();
            w.stepForward();
            equal(2, w.controller().getCycle(), "two steps forward");
            w.stepBackward();
            equal(1, w.controller().getCycle(), "one step back");
            w.reset();
            equal(0, w.controller().getCycle(), "reset");
            w.runToEnd();
            check(w.controller().current().isFinished(), "run to end finishes");
            equal(SimMode.TOMASULO, w.controller().getMode(), "default mode");
        } finally {
            w.dispose();
        }
    }
}
