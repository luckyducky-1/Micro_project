package tomasulo.issue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Outcome of resolving a branch in {@link BranchUnit#resolveBranch}.
 *
 * <p>Reports whether the prediction was wrong, the correct next PC, and (on misprediction)
 * every station tag and issue order that was flushed.
 */
public final class BranchResolution {
    private final String branchStationTag;
    private final long branchIssueOrder;
    private final int branchPc;
    private final boolean predictedTaken;
    private final boolean actuallyTaken;
    private final boolean mispredicted;
    private final int correctNextPc;
    private final List<String> flushedStationTags;
    private final List<Long> flushedIssueOrders;

    public BranchResolution(String branchStationTag, long branchIssueOrder, int branchPc,
                            boolean predictedTaken, boolean actuallyTaken, int correctNextPc,
                            List<String> flushedStationTags, List<Long> flushedIssueOrders) {
        this.branchStationTag = branchStationTag;
        this.branchIssueOrder = branchIssueOrder;
        this.branchPc = branchPc;
        this.predictedTaken = predictedTaken;
        this.actuallyTaken = actuallyTaken;
        this.mispredicted = predictedTaken != actuallyTaken;
        this.correctNextPc = correctNextPc;
        this.flushedStationTags = Collections.unmodifiableList(new ArrayList<>(flushedStationTags));
        this.flushedIssueOrders = Collections.unmodifiableList(new ArrayList<>(flushedIssueOrders));
    }

    public String getBranchStationTag() { return branchStationTag; }
    public long getBranchIssueOrder() { return branchIssueOrder; }
    public int getBranchPc() { return branchPc; }
    public boolean isPredictedTaken() { return predictedTaken; }
    public boolean isActuallyTaken() { return actuallyTaken; }
    public boolean isMispredicted() { return mispredicted; }
    public int getCorrectNextPc() { return correctNextPc; }
    public List<String> getFlushedStationTags() { return flushedStationTags; }
    public List<Long> getFlushedIssueOrders() { return flushedIssueOrders; }
}
