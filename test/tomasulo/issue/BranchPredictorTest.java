package tomasulo.issue;

/** Plain-Java tests for BranchPredictor. Run main; it throws on the first failure. */
public class BranchPredictorTest {
    public static void main(String[] args) {
        startsAtWeaklyNotTaken();
        saturatesAtTakenAndNotTaken();
        separateCountersPerBranchPc();
        copyIsDeep();
        System.out.println("All BranchPredictor tests passed.");
    }

    static void startsAtWeaklyNotTaken() {
        BranchPredictor bp = new BranchPredictor();
        check(bp.getState(4) == BranchPredictor.State.WEAKLY_NOT_TAKEN,
                "default initial state should be WEAKLY_NOT_TAKEN");
        check(!bp.predict(4), "WEAKLY_NOT_TAKEN should predict not taken");
    }

    static void saturatesAtTakenAndNotTaken() {
        BranchPredictor bp = new BranchPredictor();
        // Start at 1 (WNT) -> T -> 2 (WT) -> T -> 3 (ST) -> T -> 3 (ST)
        check(bp.update(2, true) == BranchPredictor.State.WEAKLY_TAKEN, "1 + T = 2 (WT)");
        check(bp.predict(2), "WT should predict taken");
        check(bp.update(2, true) == BranchPredictor.State.STRONGLY_TAKEN, "2 + T = 3 (ST)");
        check(bp.update(2, true) == BranchPredictor.State.STRONGLY_TAKEN, "3 + T saturates at 3 (ST)");

        // 3 (ST) -> NT -> 2 (WT) -> NT -> 1 (WNT) -> NT -> 0 (SNT) -> NT -> 0 (SNT)
        check(bp.update(2, false) == BranchPredictor.State.WEAKLY_TAKEN, "3 + NT = 2 (WT)");
        check(bp.predict(2), "single NT from ST should still predict taken (loop exit hysteresis)");
        check(bp.update(2, false) == BranchPredictor.State.WEAKLY_NOT_TAKEN, "2 + NT = 1 (WNT)");
        check(!bp.predict(2), "WNT should predict not taken");
        check(bp.update(2, false) == BranchPredictor.State.STRONGLY_NOT_TAKEN, "1 + NT = 0 (SNT)");
        check(bp.update(2, false) == BranchPredictor.State.STRONGLY_NOT_TAKEN, "0 + NT saturates at 0 (SNT)");
    }

    static void separateCountersPerBranchPc() {
        BranchPredictor bp = new BranchPredictor();
        bp.update(2, true);
        bp.update(2, true); // PC 2 -> ST
        bp.update(7, false); // PC 7 -> SNT

        check(bp.predict(2), "PC 2 should predict taken");
        check(!bp.predict(7), "PC 7 should predict not taken");
        check(bp.getState(10) == BranchPredictor.State.WEAKLY_NOT_TAKEN, "untouched PC 10 stays initial");
    }

    static void copyIsDeep() {
        BranchPredictor original = new BranchPredictor();
        original.update(2, true);
        BranchPredictor copy = original.copy();

        copy.update(2, true);
        check(original.getState(2) == BranchPredictor.State.WEAKLY_TAKEN,
                "updating copy must not mutate original");
        check(copy.getState(2) == BranchPredictor.State.STRONGLY_TAKEN,
                "copy should have updated state");
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
