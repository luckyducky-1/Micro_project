package tomasulo.issue;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Per-branch 2-bit saturating branch predictor.
 *
 * <p>Each branch PC has its own 2-bit counter with four states:
 * {@code STRONGLY_NOT_TAKEN (0)}, {@code WEAKLY_NOT_TAKEN (1)},
 * {@code WEAKLY_TAKEN (2)}, and {@code STRONGLY_TAKEN (3)}.
 * States 2 and 3 predict taken; states 0 and 1 predict not taken.
 */
public class BranchPredictor {

    public enum State {
        STRONGLY_NOT_TAKEN(0, false),
        WEAKLY_NOT_TAKEN(1, false),
        WEAKLY_TAKEN(2, true),
        STRONGLY_TAKEN(3, true);

        private final int bits;
        private final boolean taken;

        State(int bits, boolean taken) {
            this.bits = bits;
            this.taken = taken;
        }

        public int getBits() { return bits; }
        public boolean isTaken() { return taken; }

        public State next(boolean actuallyTaken) {
            int nextBits = actuallyTaken ? Math.min(3, bits + 1) : Math.max(0, bits - 1);
            return values()[nextBits];
        }
    }

    private final State initialState;
    private final Map<Integer, State> counters = new HashMap<>();

    /** Creates a predictor whose counters start at {@link State#STRONGLY_TAKEN} (11). */
    public BranchPredictor() {
        this(State.STRONGLY_TAKEN);
    }

    public BranchPredictor(State initialState) {
        if (initialState == null) {
            throw new IllegalArgumentException("Initial state must not be null.");
        }
        this.initialState = initialState;
    }

    private BranchPredictor(BranchPredictor other) {
        this.initialState = other.initialState;
        this.counters.putAll(other.counters);
    }

    public State getState(int branchPc) {
        return counters.getOrDefault(branchPc, initialState);
    }

    /** Returns {@code true} if the branch at {@code branchPc} is predicted taken. */
    public boolean predict(int branchPc) {
        return getState(branchPc).isTaken();
    }

    /** Updates the 2-bit counter for {@code branchPc} using the resolved outcome. */
    public State update(int branchPc, boolean actuallyTaken) {
        State updated = getState(branchPc).next(actuallyTaken);
        counters.put(branchPc, updated);
        return updated;
    }

    public State getInitialState() {
        return initialState;
    }

    public Map<Integer, State> getCounters() {
        return Collections.unmodifiableMap(new HashMap<>(counters));
    }

    /** Deep copy for cycle snapshots. */
    public BranchPredictor copy() {
        return new BranchPredictor(this);
    }
}
