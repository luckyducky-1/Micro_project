package tomasulo.issue;

/** Plain-Java tests for BranchPredictor. Run main; it throws on the first failure. */
public class BranchPredictorTest {
    public static void main(String[] args) {
        startsAtStronglyTaken();
        saturatesAtTakenAndNotTaken();
        separateCountersPerBranchPc();
        copyIsDeep();
        System.out.println("All BranchPredictor tests passed.");
    }

    static void startsAtStronglyTaken() {
        BranchPredictor bp = new BranchPredictor();
        check(bp.getState(4) == BranchPredictor.State.STRONGLY_TAKEN,
                "default initial state should be STRONGLY_TAKEN (11)");
        check(bp.predict(4), "STRONGLY_TAKEN should predict taken");
    }

    static void saturatesAtTakenAndNotTaken() {
        BranchPredictor bp = new BranchPredictor();
        // Start at 3 (ST) -> T -> 3 (ST)
        check(bp.update(2, true) == BranchPredictor.State.STRONGLY_TAKEN, "3 + T saturates at 3 (ST)");

        // 3 (ST) -> NT -> 2 (WT) -> NT -> 1 (WNT) -> NT -> 0 (SNT) -> NT -> 0 (SNT)
        check(bp.update(2, false) == BranchPredictor.State.WEAKLY_TAKEN, "3 + NT = 2 (WT)");
        check(bp.predict(2), "single NT from ST should still predict taken (loop exit hysteresis)");
        check(bp.update(2, false) == BranchPredictor.State.WEAKLY_NOT_TAKEN, "2 + NT = 1 (WNT)");
        check(!bp.predict(2), "WNT should predict not taken");
        check(bp.update(2, false) == BranchPredictor.State.STRONGLY_NOT_TAKEN, "1 + NT = 0 (SNT)");
        check(bp.update(2, false) == BranchPredictor.State.STRONGLY_NOT_TAKEN, "0 + NT saturates at 0 (SNT)");

        // 0 (SNT) -> T -> 1 (WNT) -> T -> 2 (WT) -> T -> 3 (ST)
        check(bp.update(2, true) == BranchPredictor.State.WEAKLY_NOT_TAKEN, "0 + T = 1 (WNT)");
        check(!bp.predict(2), "WNT should predict not taken");
        check(bp.update(2, true) == BranchPredictor.State.WEAKLY_TAKEN, "1 + T = 2 (WT)");
        check(bp.predict(2), "WT should predict taken");
        check(bp.update(2, true) == BranchPredictor.State.STRONGLY_TAKEN, "2 + T = 3 (ST)");
    }

    static void separateCountersPerBranchPc() {
        BranchPredictor bp = new BranchPredictor();
        bp.update(7, false);
        bp.update(7, false); // PC 7: 3 -> 2 -> 1 (WNT)

        check(bp.predict(2), "untouched PC 2 should predict taken (ST)");
        check(!bp.predict(7), "PC 7 should predict not taken after two NT outcomes");
        check(bp.getState(10) == BranchPredictor.State.STRONGLY_TAKEN, "untouched PC 10 stays initial (ST)");
    }

    static void copyIsDeep() {
        BranchPredictor original = new BranchPredictor();
        original.update(2, false); // 3 -> 2 (WT)
        BranchPredictor copy = original.copy();

        copy.update(2, false); // 2 -> 1 (WNT)
        check(original.getState(2) == BranchPredictor.State.WEAKLY_TAKEN,
                "updating copy must not mutate original");
        check(copy.getState(2) == BranchPredictor.State.WEAKLY_NOT_TAKEN,
                "copy should have updated state");
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
