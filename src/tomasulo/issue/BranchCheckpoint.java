package tomasulo.issue;

/**
 * Snapshot saved when a branch instruction issues.
 *
 * <p>Holds the branch's issue order, station tag, predicted vs. alternate PCs, and a copy of
 * the {@link RegisterStatusTable} at the moment the branch issued so misprediction recovery
 * can restore renaming state cleanly.
 */
public final class BranchCheckpoint {
    private final long branchIssueOrder;
    private final String branchStationTag;
    private final int branchPc;
    private final int targetPc;
    private final int fallThroughPc;
    private final boolean predictedTaken;
    private final int predictedNextPc;
    private final RegisterStatusTable savedRegisterStatus;

    public BranchCheckpoint(long branchIssueOrder, String branchStationTag, int branchPc,
                            int targetPc, int fallThroughPc, boolean predictedTaken,
                            RegisterStatusTable savedRegisterStatus) {
        this.branchIssueOrder = branchIssueOrder;
        this.branchStationTag = branchStationTag;
        this.branchPc = branchPc;
        this.targetPc = targetPc;
        this.fallThroughPc = fallThroughPc;
        this.predictedTaken = predictedTaken;
        this.predictedNextPc = predictedTaken ? targetPc : fallThroughPc;
        this.savedRegisterStatus = savedRegisterStatus.copy();
    }

    private BranchCheckpoint(BranchCheckpoint other) {
        this.branchIssueOrder = other.branchIssueOrder;
        this.branchStationTag = other.branchStationTag;
        this.branchPc = other.branchPc;
        this.targetPc = other.targetPc;
        this.fallThroughPc = other.fallThroughPc;
        this.predictedTaken = other.predictedTaken;
        this.predictedNextPc = other.predictedNextPc;
        this.savedRegisterStatus = other.savedRegisterStatus.copy();
    }

    public long getBranchIssueOrder() { return branchIssueOrder; }
    public String getBranchStationTag() { return branchStationTag; }
    public int getBranchPc() { return branchPc; }
    public int getTargetPc() { return targetPc; }
    public int getFallThroughPc() { return fallThroughPc; }
    public boolean isPredictedTaken() { return predictedTaken; }
    public int getPredictedNextPc() { return predictedNextPc; }

    public int correctNextPc(boolean actuallyTaken) {
        return actuallyTaken ? targetPc : fallThroughPc;
    }

    public RegisterStatusTable getSavedRegisterStatus() {
        return savedRegisterStatus;
    }

    public BranchCheckpoint copy() {
        return new BranchCheckpoint(this);
    }
}
