package tomasulo.issue;

import tomasulo.stations.LoadStoreBuffer;
import tomasulo.stations.ReservationStation;
import tomasulo.stations.StationGroup;
import tomasulo.stations.StationGroups;

/**
 * Tomasulo Issue stage.
 *
 * <p>Each cycle, {@link #tryIssue} attempts to issue the next instruction from the
 * {@link InstructionQueue} into a free reservation station or load/store buffer in
 * {@link StationGroups}:
 * <ol>
 *   <li>Stalls if the queue is empty (and PC is at end of program) or no station of the
 *       required type is free.</li>
 *   <li>Captures ready source operands from {@link RegisterFileView} into {@code Vj}/{@code Vk},
 *       or records the producing station's tag from {@link RegisterStatusTable} into
 *       {@code Qj}/{@code Qk} (enforcing RAW dependencies).</li>
 *   <li>Renames the destination register in {@link RegisterStatusTable} to the allocated
 *       station's tag (eliminating WAR and WAW hazards).</li>
 *   <li>For {@code BNE}/{@code BEQ}, queries {@link BranchUnit} to predict the branch,
 *       saves a {@link BranchCheckpoint}, and redirects PC if predicted taken.</li>
 * </ol>
 */
public class IssueStage {

    public enum StallReason {
        NONE,
        QUEUE_EMPTY,
        NO_FREE_STATION
    }

    /** Result of attempting to issue one instruction in a cycle. */
    public static final class IssueResult {
        private final boolean issued;
        private final StallReason stallReason;
        private final InstructionQueue.FetchedInstruction fetchedInstruction;
        private final String stationTag;
        private final long issueOrder;
        private final BranchCheckpoint branchCheckpoint;

        private IssueResult(boolean issued, StallReason stallReason,
                            InstructionQueue.FetchedInstruction fetchedInstruction,
                            String stationTag, long issueOrder,
                            BranchCheckpoint branchCheckpoint) {
            this.issued = issued;
            this.stallReason = stallReason;
            this.fetchedInstruction = fetchedInstruction;
            this.stationTag = stationTag;
            this.issueOrder = issueOrder;
            this.branchCheckpoint = branchCheckpoint;
        }

        public static IssueResult issued(InstructionQueue.FetchedInstruction fetched,
                                         String stationTag, long issueOrder,
                                         BranchCheckpoint branchCheckpoint) {
            return new IssueResult(true, StallReason.NONE, fetched, stationTag, issueOrder, branchCheckpoint);
        }

        public static IssueResult stalled(StallReason reason,
                                          InstructionQueue.FetchedInstruction waitingInstruction) {
            return new IssueResult(false, reason, waitingInstruction, null, 0L, null);
        }

        public boolean isIssued() { return issued; }
        public StallReason getStallReason() { return stallReason; }
        public InstructionQueue.FetchedInstruction getFetchedInstruction() { return fetchedInstruction; }
        public String getStationTag() { return stationTag; }
        public long getIssueOrder() { return issueOrder; }
        public BranchCheckpoint getBranchCheckpoint() { return branchCheckpoint; }
    }

    private long nextIssueOrder = 1L;

    public IssueStage() {
    }

    private IssueStage(IssueStage other) {
        this.nextIssueOrder = other.nextIssueOrder;
    }

    /**
     * Attempts to issue the head instruction of {@code queue}.
     * If {@code queue} is empty, tries to fetch one instruction at the current PC first.
     */
    public IssueResult tryIssue(InstructionQueue queue, StationGroups stations,
                                RegisterStatusTable regStatus, RegisterFileView regFile,
                                BranchUnit branchUnit) {
        if (queue.isEmpty()) {
            queue.fetchNext();
        }
        InstructionQueue.FetchedInstruction fetched = queue.peek();
        if (fetched == null) {
            return IssueResult.stalled(StallReason.QUEUE_EMPTY, null);
        }

        Instruction instruction = fetched.getInstruction();
        ReservationStation station = findFreeStation(stations, instruction.getStationType());
        if (station == null) {
            return IssueResult.stalled(StallReason.NO_FREE_STATION, fetched);
        }

        long issueOrder = nextIssueOrder++;
        station.clear();
        station.setBusy(true);
        station.setOp(instruction.getOpcode());
        station.setIssueOrder(issueOrder);

        BranchCheckpoint checkpoint = null;

        if (instruction.isFpAlu()) {
            resolveOperandJ(station, instruction.getSrc1(), regStatus, regFile);
            resolveOperandK(station, instruction.getSrc2(), regStatus, regFile);
            regStatus.setStatus(instruction.getDest(), station.getTag());
        } else if (instruction.isIntImmediate()) {
            resolveOperandJ(station, instruction.getSrc1(), regStatus, regFile);
            station.setQk(null);
            station.setVk(instruction.getImmediate().longValue());
            regStatus.setStatus(instruction.getDest(), station.getTag());
        } else if (instruction.isLoad()) {
            LoadStoreBuffer buffer = (LoadStoreBuffer) station;
            resolveOperandJ(buffer, instruction.getSrc1(), regStatus, regFile);
            buffer.setOffset(instruction.getImmediate());
            regStatus.setStatus(instruction.getDest(), buffer.getTag());
        } else if (instruction.isStore()) {
            LoadStoreBuffer buffer = (LoadStoreBuffer) station;
            resolveOperandJ(buffer, instruction.getSrc1(), regStatus, regFile);
            resolveOperandK(buffer, instruction.getSrc2(), regStatus, regFile);
            buffer.setOffset(instruction.getImmediate());
        } else if (instruction.isBranch()) {
            resolveOperandJ(station, instruction.getSrc1(), regStatus, regFile);
            resolveOperandK(station, instruction.getSrc2(), regStatus, regFile);
            int targetPc = queue.resolveLabel(instruction.getTargetLabel());
            checkpoint = branchUnit.recordBranchIssue(
                    issueOrder, station.getTag(), fetched.getPc(), targetPc, regStatus);
        } else {
            station.clear();
            throw new IllegalStateException("Unhandled instruction kind: " + instruction.getOpcode());
        }

        queue.dequeue();
        if (checkpoint != null && checkpoint.isPredictedTaken()) {
            queue.redirectPc(checkpoint.getTargetPc());
        }

        return IssueResult.issued(fetched, station.getTag(), issueOrder, checkpoint);
    }

    private static ReservationStation findFreeStation(StationGroups stations,
                                                      Instruction.StationType type) {
        StationGroup<? extends ReservationStation> group;
        switch (type) {
            case FP_ADD:
                group = stations.fpAddStations;
                break;
            case FP_MUL_DIV:
                group = stations.fpMulDivStations;
                break;
            case INTEGER:
                group = stations.integerStations;
                break;
            case LOAD:
                group = stations.loadBuffers;
                break;
            case STORE:
                group = stations.storeBuffers;
                break;
            default:
                throw new IllegalArgumentException("Unknown station type: " + type);
        }
        return group.findFreeStation();
    }

    private static void resolveOperandJ(ReservationStation station, String regName,
                                        RegisterStatusTable regStatus, RegisterFileView regFile) {
        String producer = regStatus.getStatus(regName);
        if (producer != null) {
            station.setQj(producer);
            station.setVj(null);
        } else {
            station.setQj(null);
            station.setVj(readRegister(regName, regFile));
        }
    }

    private static void resolveOperandK(ReservationStation station, String regName,
                                        RegisterStatusTable regStatus, RegisterFileView regFile) {
        String producer = regStatus.getStatus(regName);
        if (producer != null) {
            station.setQk(producer);
            station.setVk(null);
        } else {
            station.setQk(null);
            station.setVk(readRegister(regName, regFile));
        }
    }

    private static Number readRegister(String regName, RegisterFileView regFile) {
        int index = RegisterStatusTable.parseRegisterIndex(regName);
        if (RegisterStatusTable.isIntRegister(regName)) {
            return index == 0 ? 0L : regFile.getIntRegister(index);
        }
        return regFile.getFpRegister(index);
    }

    public long getNextIssueOrder() {
        return nextIssueOrder;
    }

    /** Deep copy for cycle snapshots. */
    public IssueStage copy() {
        return new IssueStage(this);
    }
}
