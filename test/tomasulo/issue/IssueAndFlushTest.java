package tomasulo.issue;

import java.util.Arrays;
import java.util.List;

import tomasulo.memory.SimConfig;
import tomasulo.stations.LoadStoreBuffer;
import tomasulo.stations.ReservationStation;
import tomasulo.stations.StationGroups;

/**
 * Plain-Java tests for IssueStage and BranchUnit (renaming, RAW/WAR/WAW, structural stalls,
 * speculative execution gating, misprediction flush, and pre-branch CDB updates during speculation).
 */
public class IssueAndFlushTest {
    public static void main(String[] args) {
        rawWarWawRenaming();
        selfReferentialInstructionReadsOldSourceBeforeRenaming();
        loadAndStoreIssuePopulatesBuffers();
        fullStationsStallUntilStationFrees();
        branchEvaluationBneAndBeq();
        mispredictedLoopExitFlushesSpeculativeInstructions();
        preBranchCdbBroadcastUpdatesCheckpointBeforeFlush();
        correctPredictionUnblocksSpeculativeInstructions();
        System.out.println("All IssueStage and BranchUnit tests passed.");
    }

    /** Mirrors tests/m2_raw_war_waw.txt: RAW waits for Mul1, WAR reads old F2, WAW overwrites F0 tag. */
    static void rawWarWawRenaming() {
        SimConfig cfg = new SimConfig();
        cfg.setFpRegister(0, 2.0);
        cfg.setFpRegister(2, 4.0);
        cfg.setFpRegister(4, 6.0);
        cfg.setFpRegister(6, 3.0);
        cfg.setFpRegister(8, 5.0);

        List<Instruction> prog = Arrays.asList(
                Instruction.fpAlu("MUL.D", "F0", "F2", "F4"),
                Instruction.fpAlu("ADD.D", "F6", "F0", "F8"),
                Instruction.fpAlu("SUB.D", "F2", "F8", "F4"),
                Instruction.fpAlu("ADD.D", "F0", "F8", "F8")
        );

        InstructionQueue queue = new InstructionQueue(prog);
        StationGroups stations = new StationGroups(3, 2, 2, 3, 3);
        RegisterStatusTable regStatus = new RegisterStatusTable();
        RegisterFileView regFile = RegisterFileView.fromConfig(cfg);
        BranchUnit branchUnit = new BranchUnit();
        IssueStage issue = new IssueStage();

        // 1. MUL.D F0, F2, F4 -> Mul1
        IssueStage.IssueResult r1 = issue.tryIssue(queue, stations, regStatus, regFile, branchUnit);
        check(r1.isIssued() && "Mul1".equals(r1.getStationTag()), "MUL.D should issue to Mul1");
        ReservationStation mul1 = stations.fpMulDivStations.entries().get(0);
        check(mul1.getVj().doubleValue() == 4.0 && mul1.getVk().doubleValue() == 6.0,
                "Mul1 should capture F2=4.0 and F4=6.0");
        check("Mul1".equals(regStatus.getStatus("F0")), "F0 should be renamed to Mul1");

        // 2. ADD.D F6, F0, F8 -> Add1 (RAW on F0 -> Qj = Mul1)
        IssueStage.IssueResult r2 = issue.tryIssue(queue, stations, regStatus, regFile, branchUnit);
        check(r2.isIssued() && "Add1".equals(r2.getStationTag()), "ADD.D should issue to Add1");
        ReservationStation add1 = stations.fpAddStations.entries().get(0);
        check("Mul1".equals(add1.getQj()) && add1.getVj() == null, "Add1 must wait on Mul1 for F0 (RAW)");
        check(add1.getVk().doubleValue() == 5.0 && add1.getQk() == null, "Add1 should capture ready F8=5.0");
        check("Add1".equals(regStatus.getStatus("F6")), "F6 should be renamed to Add1");

        // 3. SUB.D F2, F8, F4 -> Add2 (WAR on F2: Mul1 already captured F2=4.0, so SUB.D issues freely)
        IssueStage.IssueResult r3 = issue.tryIssue(queue, stations, regStatus, regFile, branchUnit);
        check(r3.isIssued() && "Add2".equals(r3.getStationTag()), "SUB.D should issue to Add2 without WAR stall");
        ReservationStation add2 = stations.fpAddStations.entries().get(1);
        check(add2.getVj().doubleValue() == 5.0 && add2.getVk().doubleValue() == 6.0, "Add2 operands ready");
        check("Add2".equals(regStatus.getStatus("F2")), "F2 should be renamed to Add2");
        check(mul1.getVj().doubleValue() == 4.0, "Mul1 still holds old F2=4.0");

        // 4. ADD.D F0, F8, F8 -> Add3 (WAW on F0: overwrites F0 status from Mul1 to Add3)
        IssueStage.IssueResult r4 = issue.tryIssue(queue, stations, regStatus, regFile, branchUnit);
        check(r4.isIssued() && "Add3".equals(r4.getStationTag()), "second ADD.D should issue to Add3");
        check("Add3".equals(regStatus.getStatus("F0")), "WAW: F0 status must now point to Add3");

        // When Mul1 later broadcasts on CDB, F0 must NOT be cleared because Add3 is the newer writer
        List<String> regsWrittenByMul1 = branchUnit.onCdbBroadcast("Mul1", regStatus);
        check(regsWrittenByMul1.isEmpty(), "Mul1 must not write architectural F0 after WAW overwrite");
        check("Add3".equals(regStatus.getStatus("F0")), "F0 must still point to Add3");
    }

    static void selfReferentialInstructionReadsOldSourceBeforeRenaming() {
        SimConfig cfg = new SimConfig();
        cfg.setIntRegister(1, 16L);

        InstructionQueue queue = new InstructionQueue(Arrays.asList(
                Instruction.intImm("ADDI", "R1", "R1", 8)
        ));
        StationGroups stations = new StationGroups(1, 1, 2, 1, 1);
        RegisterStatusTable regStatus = new RegisterStatusTable();
        IssueStage issue = new IssueStage();

        IssueStage.IssueResult r = issue.tryIssue(
                queue, stations, regStatus, RegisterFileView.fromConfig(cfg), new BranchUnit());
        check(r.isIssued() && "Int1".equals(r.getStationTag()), "ADDI should issue to Int1");
        ReservationStation int1 = stations.integerStations.entries().get(0);
        check(int1.getQj() == null && int1.getVj().longValue() == 16L,
                "ADDI R1, R1, #8 must read old R1=16 instead of deadlocking on its own tag");
        check(int1.getVk().longValue() == 8L, "immediate #8 should be placed in Vk");
        check("Int1".equals(regStatus.getStatus("R1")), "R1 should be renamed to Int1 after reading source");
    }

    static void loadAndStoreIssuePopulatesBuffers() {
        SimConfig cfg = new SimConfig();
        cfg.setIntRegister(1, 32L);
        cfg.setFpRegister(2, 7.5);

        InstructionQueue queue = new InstructionQueue(Arrays.asList(
                Instruction.load("L.D", "F0", 8, "R1"),
                Instruction.store("S.D", "F0", 16, "R1")
        ));
        StationGroups stations = new StationGroups(1, 1, 1, 2, 2);
        RegisterStatusTable regStatus = new RegisterStatusTable();
        IssueStage issue = new IssueStage();

        issue.tryIssue(queue, stations, regStatus, RegisterFileView.fromConfig(cfg), new BranchUnit());
        LoadStoreBuffer load1 = stations.loadBuffers.entries().get(0);
        check(load1.isBusy() && "L.D".equals(load1.getOp()), "Load1 should hold L.D");
        check(load1.getVj().longValue() == 32L && load1.getOffset() == 8, "Load1 base=32, offset=8");
        check(Long.valueOf(40L).equals(load1.effectiveAddress()), "Load1 effective address should be 40");
        check("Load1".equals(regStatus.getStatus("F0")), "F0 should be renamed to Load1");

        issue.tryIssue(queue, stations, regStatus, RegisterFileView.fromConfig(cfg), new BranchUnit());
        LoadStoreBuffer store1 = stations.storeBuffers.entries().get(0);
        check(store1.isBusy() && "S.D".equals(store1.getOp()), "Store1 should hold S.D");
        check(store1.getVj().longValue() == 32L && store1.getOffset() == 16, "Store1 base=32, offset=16");
        check("Load1".equals(store1.getQk()) && store1.getVk() == null, "Store1 value must wait on Load1");
        check(store1.getIssueOrder() > load1.getIssueOrder(), "Store1 issueOrder must exceed Load1");
    }

    /** Mirrors tests/m2_full_stations.txt: 4th ADD.D stalls when all 3 FP add stations are busy. */
    static void fullStationsStallUntilStationFrees() {
        SimConfig cfg = new SimConfig();
        List<Instruction> prog = Arrays.asList(
                Instruction.fpAlu("ADD.D", "F0", "F2", "F4"),
                Instruction.fpAlu("ADD.D", "F10", "F2", "F6"),
                Instruction.fpAlu("ADD.D", "F12", "F2", "F8"),
                Instruction.fpAlu("ADD.D", "F14", "F4", "F6")
        );
        InstructionQueue queue = new InstructionQueue(prog);
        StationGroups stations = new StationGroups(3, 2, 2, 3, 3);
        RegisterStatusTable regStatus = new RegisterStatusTable();
        RegisterFileView regFile = RegisterFileView.fromConfig(cfg);
        BranchUnit branchUnit = new BranchUnit();
        IssueStage issue = new IssueStage();

        check(issue.tryIssue(queue, stations, regStatus, regFile, branchUnit).isIssued(), "1st ADD.D issues");
        check(issue.tryIssue(queue, stations, regStatus, regFile, branchUnit).isIssued(), "2nd ADD.D issues");
        check(issue.tryIssue(queue, stations, regStatus, regFile, branchUnit).isIssued(), "3rd ADD.D issues");

        IssueStage.IssueResult stalled = issue.tryIssue(queue, stations, regStatus, regFile, branchUnit);
        check(!stalled.isIssued() && stalled.getStallReason() == IssueStage.StallReason.NO_FREE_STATION,
                "4th ADD.D must stall with NO_FREE_STATION");
        check(queue.peek() != null && "F14".equals(queue.peek().getInstruction().getDest()),
                "stalled instruction must remain at head of queue");

        // Free Add1 -> 4th ADD.D can now issue into Add1
        stations.fpAddStations.entries().get(0).clear();
        IssueStage.IssueResult resumed = issue.tryIssue(queue, stations, regStatus, regFile, branchUnit);
        check(resumed.isIssued() && "Add1".equals(resumed.getStationTag()),
                "4th ADD.D should issue into freed Add1");
    }

    static void branchEvaluationBneAndBeq() {
        check(BranchUnit.evaluate("BNE", 8L, 24L), "8 != 24 -> BNE taken");
        check(!BranchUnit.evaluate("BNE", 24L, 24L), "24 == 24 -> BNE not taken");
        check(BranchUnit.evaluate("BEQ", 24L, 24L), "24 == 24 -> BEQ taken");
        check(!BranchUnit.evaluate("BEQ", 8L, 24L), "8 != 24 -> BEQ not taken");
    }

    /** Mirrors tests/m2_mispredicted_branch.txt: loop exit mispredicted -> flush speculative iter 4. */
    static void mispredictedLoopExitFlushesSpeculativeInstructions() {
        SimConfig cfg = new SimConfig();
        cfg.setIntRegister(1, 24L);
        cfg.setIntRegister(2, 24L);
        cfg.setFpRegister(0, 1.0);
        cfg.setFpRegister(2, 2.0);
        cfg.setFpRegister(4, 3.0);

        List<Instruction> prog = Arrays.asList(
                Instruction.fpAlu("ADD.D", "F4", "F4", "F0").withLabel("LOOP"),
                Instruction.intImm("ADDI", "R1", "R1", 8),
                Instruction.branch("BNE", "R1", "R2", "LOOP"),
                Instruction.fpAlu("ADD.D", "F6", "F4", "F2")
        );

        // Predictor is trained to STRONGLY_TAKEN (as after 2 taken iterations)
        BranchPredictor predictor = new BranchPredictor(BranchPredictor.State.STRONGLY_TAKEN);
        BranchUnit branchUnit = new BranchUnit(predictor);
        InstructionQueue queue = new InstructionQueue(prog);
        queue.redirectPc(2); // jump to BNE for final iteration where R1 == R2 == 24

        StationGroups stations = new StationGroups(3, 2, 2, 3, 3);
        RegisterStatusTable regStatus = new RegisterStatusTable();
        RegisterFileView regFile = RegisterFileView.fromConfig(cfg);
        IssueStage issue = new IssueStage();

        // Issue BNE -> predicted TAKEN, redirects PC to LOOP (0)
        IssueStage.IssueResult branchRes = issue.tryIssue(queue, stations, regStatus, regFile, branchUnit);
        check(branchRes.isIssued() && branchRes.getBranchCheckpoint().isPredictedTaken(),
                "BNE should be predicted taken");
        check(queue.getPc() == 0, "predicted-taken BNE should redirect PC to LOOP (0)");

        // Speculatively issue LOOP's ADD.D (Add1) and ADDI (Int2)
        IssueStage.IssueResult spec1 = issue.tryIssue(queue, stations, regStatus, regFile, branchUnit);
        IssueStage.IssueResult spec2 = issue.tryIssue(queue, stations, regStatus, regFile, branchUnit);
        check(spec1.isIssued() && spec2.isIssued(), "speculative instructions may issue");
        check("Add1".equals(regStatus.getStatus("F4")) && "Int2".equals(regStatus.getStatus("R1")),
                "speculative instructions rename F4 and R1 in live table");

        // Speculative execution guard: BNE itself CAN execute; spec1 and spec2 CANNOT execute
        check(branchUnit.canExecute(branchRes.getIssueOrder()), "unresolved branch itself may execute");
        check(!branchUnit.canExecute(spec1.getIssueOrder()), "speculative ADD.D must not execute before branch resolves");
        check(!branchUnit.canExecute(spec2.getIssueOrder()), "speculative ADDI must not execute before branch resolves");

        // Resolve BNE: R1 == R2 == 24 -> actually NOT TAKEN (misprediction!)
        ReservationStation bneStation = stations.integerStations.entries().get(0);
        boolean actuallyTaken = BranchUnit.evaluate(bneStation.getOp(), bneStation.getVj(), bneStation.getVk());
        check(!actuallyTaken, "BNE with R1=24, R2=24 must evaluate to not taken");

        BranchResolution resolution = branchUnit.resolveBranch(
                bneStation.getTag(), actuallyTaken, stations, regStatus, queue);
        check(resolution.isMispredicted(), "loop exit must be flagged as misprediction");
        check(resolution.getCorrectNextPc() == 3 && queue.getPc() == 3,
                "PC must be redirected to fall-through PC 3");
        check(resolution.getFlushedStationTags().contains("Add1")
                && resolution.getFlushedStationTags().contains("Int2"),
                "both speculative stations Add1 and Int2 must be flushed");
        check(!stations.fpAddStations.entries().get(0).isBusy(), "Add1 must be cleared");
        check(!stations.integerStations.entries().get(1).isBusy(), "Int2 must be cleared");
        check(regStatus.getStatus("F4") == null && regStatus.getStatus("R1") == null,
                "register status table must be restored to pre-branch state");
        check(predictor.getState(2) == BranchPredictor.State.WEAKLY_TAKEN,
                "2-bit counter should step down from STRONGLY_TAKEN to WEAKLY_TAKEN");

        // Next issue should now fetch fall-through ADD.D F6, F4, F2 at PC 3
        IssueStage.IssueResult fallThrough = issue.tryIssue(queue, stations, regStatus, regFile, branchUnit);
        check(fallThrough.isIssued() && fallThrough.getFetchedInstruction().getPc() == 3,
                "after flush, issue should proceed from fall-through PC 3");
    }

    /**
     * Edge case: a pre-branch instruction finishes on the CDB while a branch is still unresolved
     * AND a speculative instruction has overwritten the same destination register's live status.
     */
    static void preBranchCdbBroadcastUpdatesCheckpointBeforeFlush() {
        SimConfig cfg = new SimConfig();
        cfg.setIntRegister(1, 0L);
        cfg.setIntRegister(2, 0L);

        List<Instruction> prog = Arrays.asList(
                Instruction.fpAlu("MUL.D", "F2", "F4", "F6").withLabel("LOOP"),
                Instruction.branch("BNE", "R1", "R2", "LOOP"),
                Instruction.fpAlu("ADD.D", "F2", "F8", "F10")
        );

        BranchUnit branchUnit = new BranchUnit(new BranchPredictor(BranchPredictor.State.STRONGLY_TAKEN));
        InstructionQueue queue = new InstructionQueue(prog);
        StationGroups stations = new StationGroups(2, 2, 2, 1, 1);
        RegisterStatusTable regStatus = new RegisterStatusTable();
        RegisterFileView regFile = RegisterFileView.fromConfig(cfg);
        IssueStage issue = new IssueStage();

        // Issue pre-branch MUL.D (Mul1 -> F2)
        IssueStage.IssueResult preBranch = issue.tryIssue(queue, stations, regStatus, regFile, branchUnit);
        check("Mul1".equals(regStatus.getStatus("F2")), "F2 mapped to Mul1 before branch");

        // Issue BNE (Int1, predicted taken -> PC 0); checkpoint saves F2=Mul1
        IssueStage.IssueResult br = issue.tryIssue(queue, stations, regStatus, regFile, branchUnit);

        // Speculatively issue LOOP's MUL.D again (Mul2 -> overwrites live F2=Mul2)
        IssueStage.IssueResult spec = issue.tryIssue(queue, stations, regStatus, regFile, branchUnit);
        check("Mul2".equals(regStatus.getStatus("F2")), "speculative Mul2 overwrote live F2");
        check(branchUnit.canExecute(preBranch.getIssueOrder()), "pre-branch Mul1 can still execute");

        // Pre-branch Mul1 finishes and broadcasts on CDB BEFORE BNE resolves!
        List<String> regsToWrite = branchUnit.onCdbBroadcast("Mul1", regStatus);
        check(regsToWrite.contains("F2"),
                "Mul1 must still update architectural F2 even though speculative Mul2 overwrote live status");
        check("Mul2".equals(regStatus.getStatus("F2")), "live status stays Mul2 until branch resolves");
        stations.fpMulDivStations.entries().get(0).clear();

        // Now BNE resolves NOT TAKEN (misprediction) -> flushes Mul2 and restores checkpoint
        BranchResolution res = branchUnit.resolveBranch(
                br.getStationTag(), false, stations, regStatus, queue);
        check(res.isMispredicted() && res.getFlushedStationTags().contains(spec.getStationTag()),
                "speculative Mul2 should be flushed");
        check(regStatus.getStatus("F2") == null,
                "restored F2 status must be null (NOT stale Mul1) because Mul1 already finished");
    }

    static void correctPredictionUnblocksSpeculativeInstructions() {
        SimConfig cfg = new SimConfig();
        cfg.setIntRegister(1, 8L);
        cfg.setIntRegister(2, 24L);

        List<Instruction> prog = Arrays.asList(
                Instruction.fpAlu("ADD.D", "F4", "F4", "F0").withLabel("LOOP"),
                Instruction.branch("BNE", "R1", "R2", "LOOP")
        );

        BranchUnit branchUnit = new BranchUnit(new BranchPredictor(BranchPredictor.State.WEAKLY_TAKEN));
        InstructionQueue queue = new InstructionQueue(prog);
        queue.redirectPc(1); // BNE
        StationGroups stations = new StationGroups(2, 1, 2, 1, 1);
        RegisterStatusTable regStatus = new RegisterStatusTable();
        IssueStage issue = new IssueStage();

        IssueStage.IssueResult br = issue.tryIssue(
                queue, stations, regStatus, RegisterFileView.fromConfig(cfg), branchUnit);
        IssueStage.IssueResult spec = issue.tryIssue(
                queue, stations, regStatus, RegisterFileView.fromConfig(cfg), branchUnit);

        check(!branchUnit.canExecute(spec.getIssueOrder()), "speculative ADD.D blocked before branch resolves");

        BranchResolution res = branchUnit.resolveBranch(br.getStationTag(), true, stations, regStatus, queue);
        check(!res.isMispredicted() && res.getFlushedStationTags().isEmpty(),
                "correct prediction should flush nothing");
        check(branchUnit.canExecute(spec.getIssueOrder()),
                "speculative ADD.D should be unblocked after correct prediction");
        check(stations.fpAddStations.entries().get(0).isBusy(), "Add1 remains busy and ready to execute");
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
