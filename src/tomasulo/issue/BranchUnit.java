package tomasulo.issue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import tomasulo.stations.ReservationStation;
import tomasulo.stations.StationGroup;
import tomasulo.stations.StationGroups;

/**
 * Branch unit coordinating 2-bit prediction, speculative execution gating, and misprediction
 * flush / recovery.
 *
 * <p><b>Speculation policy (CSEN 702 M2):</b>
 * Instructions after an unresolved branch <em>may issue</em> into reservation stations and
 * load/store buffers (and receive CDB updates for their source operands), but <em>may not
 * start executing</em> ({@link #canExecute(long)} returns {@code false}) until all older
 * branches have resolved. Because no speculative instruction ever executes or writes to
 * architectural registers or memory, misprediction recovery only needs to:
 * <ol>
 *   <li>clear every station/buffer whose {@code issueOrder > branchIssueOrder},</li>
 *   <li>restore the {@link RegisterStatusTable} from the checkpoint saved at branch issue
 *       (kept up-to-date with any older pre-branch CDB broadcasts), and</li>
 *   <li>flush the {@link InstructionQueue} and redirect PC to the correct target or fall-through.</li>
 * </ol>
 */
public class BranchUnit {

    private final BranchPredictor predictor;
    private final Deque<BranchCheckpoint> unresolvedBranches = new ArrayDeque<>();
    private int totalBranchesResolved;
    private int totalMispredictions;

    public BranchUnit() {
        this(new BranchPredictor());
    }

    public BranchUnit(BranchPredictor predictor) {
        if (predictor == null) {
            throw new IllegalArgumentException("BranchPredictor must not be null.");
        }
        this.predictor = predictor;
    }

    private BranchUnit(BranchUnit other) {
        this.predictor = other.predictor.copy();
        for (BranchCheckpoint cp : other.unresolvedBranches) {
            this.unresolvedBranches.addLast(cp.copy());
        }
        this.totalBranchesResolved = other.totalBranchesResolved;
        this.totalMispredictions = other.totalMispredictions;
    }

    /** Evaluates a {@code BNE} or {@code BEQ} branch condition once both operands are ready. */
    public static boolean evaluate(String opcode, Number vj, Number vk) {
        if (opcode == null) {
            throw new IllegalArgumentException("Branch opcode must not be null.");
        }
        if (vj == null || vk == null) {
            throw new IllegalStateException("Branch operands are not ready.");
        }
        long left = vj.longValue();
        long right = vk.longValue();
        switch (opcode.toUpperCase(Locale.ROOT)) {
            case "BNE":
                return left != right;
            case "BEQ":
                return left == right;
            default:
                throw new IllegalArgumentException("Unsupported branch opcode: " + opcode);
        }
    }

    /**
     * Records a newly issued branch, queries the 2-bit predictor, and snapshots the current
     * {@link RegisterStatusTable} for recovery if mispredicted.
     */
    public BranchCheckpoint recordBranchIssue(long issueOrder, String stationTag, int branchPc,
                                              int targetPc, RegisterStatusTable currentRegStatus) {
        boolean predictedTaken = predictor.predict(branchPc);
        int fallThroughPc = branchPc + 1;
        BranchCheckpoint checkpoint = new BranchCheckpoint(
                issueOrder, stationTag, branchPc, targetPc, fallThroughPc,
                predictedTaken, currentRegStatus);
        unresolvedBranches.addLast(checkpoint);
        return checkpoint;
    }

    public boolean hasUnresolvedBranch() {
        return !unresolvedBranches.isEmpty();
    }

    public BranchCheckpoint oldestUnresolvedBranch() {
        return unresolvedBranches.peekFirst();
    }

    public List<BranchCheckpoint> getUnresolvedBranches() {
        return Collections.unmodifiableList(new ArrayList<>(unresolvedBranches));
    }

    /**
     * Speculative execution guard for M3's execution stage.
     *
     * <p>Returns {@code true} if there is no unresolved branch, or if this instruction was
     * issued at or before the oldest unresolved branch (so the oldest branch itself and all
     * pre-branch instructions can execute normally, while younger speculative instructions wait).
     */
    public boolean canExecute(long issueOrder) {
        BranchCheckpoint oldest = unresolvedBranches.peekFirst();
        return oldest == null || issueOrder <= oldest.getBranchIssueOrder();
    }

    /** Convenience overload checking a station directly. */
    public boolean canExecute(ReservationStation station) {
        return station != null && station.isBusy() && canExecute(station.getIssueOrder());
    }

    /**
     * Propagates a CDB broadcast to the live {@link RegisterStatusTable} and to every saved
     * branch checkpoint.
     *
     * <p>Updating saved checkpoints handles the case where a pre-branch instruction finishes
     * on the CDB <em>after</em> a branch has issued and a speculative instruction overwrote
     * the same destination register's live status entry:
     * <ul>
     *   <li>The checkpoint clears its mapping for {@code tag} so a later flush will not leave
     *       a stale tag pointing at a freed station.</li>
     *   <li>The returned list contains every register that should receive the CDB value in the
     *       architectural register file (either because the live table matched {@code tag}, or
     *       because the oldest non-speculative checkpoint matched {@code tag}).</li>
     * </ul>
     */
    public List<String> onCdbBroadcast(String tag, RegisterStatusTable liveRegStatus) {
        Set<String> registersToWrite = new LinkedHashSet<>();
        if (tag == null) {
            return Collections.emptyList();
        }
        BranchCheckpoint oldest = unresolvedBranches.peekFirst();
        if (oldest != null) {
            registersToWrite.addAll(oldest.getSavedRegisterStatus().clearByTag(tag));
            for (BranchCheckpoint cp : unresolvedBranches) {
                if (cp != oldest) {
                    cp.getSavedRegisterStatus().clearByTag(tag);
                }
            }
        }
        registersToWrite.addAll(liveRegStatus.clearByTag(tag));
        return new ArrayList<>(registersToWrite);
    }

    /**
     * Resolves the oldest unresolved branch once execution determines {@code actuallyTaken}.
     *
     * <p>Updates the 2-bit predictor. On a misprediction, flushes every speculative station and
     * load/store buffer ({@code issueOrder > branchIssueOrder}), discards any younger branch
     * checkpoints, restores {@code liveRegStatus} from the branch checkpoint, and redirects
     * {@code queue} to the correct PC.
     */
    public BranchResolution resolveBranch(String branchStationTag, boolean actuallyTaken,
                                          StationGroups stations, RegisterStatusTable liveRegStatus,
                                          InstructionQueue queue) {
        BranchCheckpoint checkpoint = unresolvedBranches.peekFirst();
        if (checkpoint == null) {
            throw new IllegalStateException("No unresolved branch to resolve for station " + branchStationTag);
        }
        if (!checkpoint.getBranchStationTag().equals(branchStationTag)) {
            throw new IllegalStateException("Branches must resolve in issue order: expected "
                    + checkpoint.getBranchStationTag() + " but got " + branchStationTag);
        }

        unresolvedBranches.pollFirst();
        totalBranchesResolved++;
        predictor.update(checkpoint.getBranchPc(), actuallyTaken);

        int correctNextPc = checkpoint.correctNextPc(actuallyTaken);
        boolean mispredicted = checkpoint.isPredictedTaken() != actuallyTaken;

        List<String> flushedTags = new ArrayList<>();
        List<Long> flushedOrders = new ArrayList<>();

        if (mispredicted) {
            totalMispredictions++;
            long cutoffOrder = checkpoint.getBranchIssueOrder();

            flushGroup(stations.fpAddStations, cutoffOrder, flushedTags, flushedOrders);
            flushGroup(stations.fpMulDivStations, cutoffOrder, flushedTags, flushedOrders);
            flushGroup(stations.integerStations, cutoffOrder, flushedTags, flushedOrders);
            flushGroup(stations.loadBuffers, cutoffOrder, flushedTags, flushedOrders);
            flushGroup(stations.storeBuffers, cutoffOrder, flushedTags, flushedOrders);

            unresolvedBranches.clear();
            liveRegStatus.restoreFrom(checkpoint.getSavedRegisterStatus());
            queue.redirectPc(correctNextPc);
        }

        return new BranchResolution(
                checkpoint.getBranchStationTag(),
                checkpoint.getBranchIssueOrder(),
                checkpoint.getBranchPc(),
                checkpoint.isPredictedTaken(),
                actuallyTaken,
                correctNextPc,
                flushedTags,
                flushedOrders);
    }

    private static <T extends ReservationStation> void flushGroup(
            StationGroup<T> group, long cutoffOrder,
            List<String> flushedTags, List<Long> flushedOrders) {
        for (T station : group.entries()) {
            if (station.isBusy() && station.getIssueOrder() > cutoffOrder) {
                flushedTags.add(station.getTag());
                flushedOrders.add(station.getIssueOrder());
                station.clear();
            }
        }
    }

    public BranchPredictor getPredictor() { return predictor; }
    public int getTotalBranchesResolved() { return totalBranchesResolved; }
    public int getTotalMispredictions() { return totalMispredictions; }

    /** Deep copy for cycle snapshots. */
    public BranchUnit copy() {
        return new BranchUnit(this);
    }
}
