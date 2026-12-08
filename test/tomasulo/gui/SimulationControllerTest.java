package tomasulo.gui;

import static tomasulo.testutil.Check.check;
import static tomasulo.testutil.Check.equal;
import static tomasulo.testutil.Check.same;

import tomasulo.api.SimMode;
import tomasulo.api.SimulationException;
import tomasulo.api.SimulationSnapshot;
import tomasulo.memory.SimConfig;
import tomasulo.testutil.Programs;

/** Next, previous, run to end, reset and mode switch, driven through the same engine the app uses. */
public class SimulationControllerTest {
    public static void main(String[] args) {
        startsAtCycleZero();
        previousReturnsTheSavedSnapshot();
        nextAfterPreviousReplaysWithoutRunningTheEngineAgain();
        runToEndStopsAtTheEndOfTheProgram();
        runToEndHonoursTheCycleLimit();
        resetGoesBackToCycleZero();
        switchingModeReloadsTheSameProgram();
        badProgramLeavesTheControllerEmpty();
        modeChosenBeforeLoadIsKept();
        System.out.println("All SimulationController tests passed.");
    }

    private static SimulationController loaded(String program) {
        SimulationController controller = new SimulationController(TomasuloApp.createEngine());
        controller.load(new SimConfig(), program, SimMode.TOMASULO);
        return controller;
    }

    static void startsAtCycleZero() {
        SimulationController c = new SimulationController(TomasuloApp.createEngine());
        check(!c.isLoaded(), "nothing loaded yet");
        check(!c.canGoForward(), "cannot step before loading");
        c.load(new SimConfig(), Programs.PDF_EXAMPLE, SimMode.TOMASULO);
        check(c.isLoaded(), "loaded");
        equal(0, c.getCycle(), "starts at cycle 0");
        check(!c.canGoBack(), "no previous cycle at cycle 0");
        check(c.canGoForward(), "can step forward");
        equal(0, c.current().getTiming().size(), "nothing issued at cycle 0");
    }

    static void previousReturnsTheSavedSnapshot() {
        SimulationController c = loaded(Programs.PDF_EXAMPLE);
        c.next();
        SimulationSnapshot atOne = c.current();
        c.next();
        c.next();
        equal(3, c.getCycle(), "three cycles run");
        c.previous();
        c.previous();
        equal(1, c.getCycle(), "back to cycle 1");
        same(atOne, c.current(), "previous shows the snapshot saved earlier");
        c.previous();
        c.previous();
        equal(0, c.getCycle(), "previous stops at cycle 0");
    }

    static void nextAfterPreviousReplaysWithoutRunningTheEngineAgain() {
        SimulationController c = loaded(Programs.PDF_EXAMPLE);
        c.next();
        c.next();
        c.next();
        SimulationSnapshot atThree = c.current();
        c.previous();
        c.previous();
        c.next();
        c.next();
        same(atThree, c.current(), "replaying forward reuses the saved snapshot");
        c.next();
        equal(4, c.getCycle(), "past the saved cycles the engine runs again");
    }

    static void runToEndStopsAtTheEndOfTheProgram() {
        SimulationController c = loaded("ADD.D F2, F0, F0");
        check(c.runToEnd(SimulationController.DEFAULT_MAX_CYCLES), "program finishes");
        check(c.current().isFinished(), "snapshot says finished");
        check(!c.canGoForward(), "nothing further to step");
        int end = c.getCycle();
        c.next();
        equal(end, c.getCycle(), "next does nothing at the end");
        c.previous();
        check(c.canGoForward(), "after going back there is a saved cycle ahead again");
    }

    static void runToEndHonoursTheCycleLimit() {
        SimulationController c = loaded(Programs.PDF_EXAMPLE);
        check(!c.runToEnd(3), "the example needs more than 3 cycles");
        equal(3, c.getCycle(), "stopped at the limit");
        check(c.canGoForward(), "can still continue");
    }

    static void resetGoesBackToCycleZero() {
        SimulationController c = loaded(Programs.PDF_EXAMPLE);
        c.runToEnd(10);
        c.reset();
        equal(0, c.getCycle(), "reset returns to cycle 0");
        check(!c.canGoBack(), "no history after reset");
        c.next();
        equal(1, c.current().getTiming().size(), "the same program runs again");
    }

    static void switchingModeReloadsTheSameProgram() {
        SimulationController c = loaded(Programs.PDF_EXAMPLE);
        c.runToEnd(10);
        c.setMode(SimMode.REGULAR_PIPELINE);
        equal(SimMode.REGULAR_PIPELINE, c.getMode(), "mode changed");
        equal(0, c.getCycle(), "a mode switch restarts the run");
        equal(SimMode.REGULAR_PIPELINE, c.current().getMode(), "snapshot carries the mode");
        c.next();
        equal("ADDI R1, R0, #0", c.current().getTiming().get(0).getInstruction(), "same program");
    }

    static void badProgramLeavesTheControllerEmpty() {
        SimulationController c = loaded(Programs.PDF_EXAMPLE);
        try {
            c.load(new SimConfig(), "FOO R1", SimMode.TOMASULO);
            throw new AssertionError("expected a SimulationException");
        } catch (SimulationException expected) {
            check(!c.isLoaded(), "a failed load clears the old run");
        }
    }

    static void modeChosenBeforeLoadIsKept() {
        SimulationController c = new SimulationController(TomasuloApp.createEngine());
        c.setMode(SimMode.REGULAR_PIPELINE);
        equal(SimMode.REGULAR_PIPELINE, c.getMode(), "mode remembered");
        check(!c.isLoaded(), "still nothing loaded");
    }
}
