package tomasulo.execution;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import tomasulo.issue.BranchPredictor;
import tomasulo.issue.BranchResolution;
import tomasulo.issue.BranchUnit;
import tomasulo.issue.Instruction;
import tomasulo.issue.InstructionQueue;
import tomasulo.issue.RegisterStatusTable;
import tomasulo.memory.Cache;
import tomasulo.memory.Memory;
import tomasulo.memory.SimConfig;
import tomasulo.stations.LoadStoreBuffer;
import tomasulo.stations.ReservationStation;
import tomasulo.stations.StationGroups;

/** Tests for the execute and write-back stages, using hand-filled stations. Run main. */
public class ExecutionUnitTest {

    public static void main(String[] args) {
        countsDownLatencyAndWritesBack();
        rawChainWaitsForTheBus();
        twoFinishingTogetherOldestGoesFirst();
        oldestWinsAcrossStationTypes();
        computesEveryOperation();
        olderWriterDoesNotOverwriteRenamedRegister();
        speculativeInstructionWaitsForBranch();
        mispredictedBranchFlushesWaitingInstruction();
        loadUsesCacheTimeAndTheBus();
        storeWritesMemoryWithoutTheBus();
        copyIsIndependent();
        System.out.println("All ExecutionUnit tests passed.");
    }

    // One simulated machine, filled by hand in each test.
    static class Machine {
        SimConfig config = new SimConfig();
        StationGroups stations = new StationGroups(3, 2, 2, 3, 3);
        RegisterStatusTable regStatus = new RegisterStatusTable();
        BranchUnit branchUnit = new BranchUnit();
        InstructionQueue queue = new InstructionQueue(Arrays.asList(
                Instruction.fpAlu("ADD.D", "F0", "F2", "F4")));
        Cache cache = new Cache(config);
        Memory memory = new Memory(config.getMemorySize());
        Map<String, Number> registers = new HashMap<>();
        ExecutionUnit unit = new ExecutionUnit(config);

        ExecutionUnit.BusResult writeBack(int cycle) {
            return unit.writeBack(cycle, stations, regStatus, branchUnit, registers::put);
        }

        BranchResolution execute(int cycle) {
            return unit.execute(cycle, stations, regStatus, branchUnit, queue, cache, memory);
        }

        // Write-back first, then execute, like the real loop.
        ExecutionUnit.BusResult cycle(int cycle) {
            ExecutionUnit.BusResult bus = writeBack(cycle);
            execute(cycle);
            return bus;
        }
    }

    static ReservationStation fill(ReservationStation s, long order, String op,
                                   Number vj, Number vk, String qj, String qk) {
        s.setBusy(true);
        s.setIssueOrder(order);
        s.setOp(op);
        s.setVj(vj);
        s.setVk(vk);
        s.setQj(qj);
        s.setQk(qk);
        return s;
    }

    static void countsDownLatencyAndWritesBack() {
        Machine m = new Machine();
        ReservationStation add1 = fill(m.stations.fpAddStations.entries().get(0), 1, "ADD.D", 1.5, 2.0, null, null);
        m.regStatus.setStatus("F0", "Add1");

        check(m.cycle(2) == null, "nothing to write back yet");
        check(m.unit.cyclesLeft("Add1") == 1, "ADD.D takes 2 cycles, 1 left after the first");
        check(m.cycle(3) == null, "it finishes in cycle 3 and writes back the next cycle");
        check(m.unit.cyclesLeft("Add1") == 0, "0 cycles left once done");

        ExecutionUnit.BusResult bus = m.cycle(4);
        check(bus != null && bus.tag.equals("Add1") && bus.value.doubleValue() == 3.5, "Add1 puts 3.5 on the bus");
        check(m.registers.get("F0").doubleValue() == 3.5, "F0 gets the result");
        check(m.regStatus.getStatus("F0") == null, "F0 no longer waits for anyone");
        check(!add1.isBusy(), "the station is freed");

        ExecutionUnit.Timing t = m.unit.timing(1);
        check(t.execStart == 2 && t.execEnd == 3 && t.writeBack == 4, "timing should be 2, 3, 4");
    }

    static void rawChainWaitsForTheBus() {
        // MUL.D F0 <- 2*3, then ADD.D F2 <- F0 + 1, then SUB.D F4 <- F2 - F0
        Machine m = new Machine();
        m.config.setFpMulLatency(3);
        fill(m.stations.fpMulDivStations.entries().get(0), 1, "MUL.D", 2.0, 3.0, null, null);
        fill(m.stations.fpAddStations.entries().get(0), 2, "ADD.D", null, 1.0, "Mul1", null);
        fill(m.stations.fpAddStations.entries().get(1), 3, "SUB.D", null, null, "Add1", "Mul1");
        m.regStatus.setStatus("F4", "Add2");

        for (int c = 2; c <= 13; c++) {
            m.cycle(c);
        }

        ExecutionUnit.Timing mul = m.unit.timing(1);
        ExecutionUnit.Timing add = m.unit.timing(2);
        ExecutionUnit.Timing sub = m.unit.timing(3);
        check(mul.execStart == 2 && mul.execEnd == 4 && mul.writeBack == 5, "MUL.D: 2, 4, 5");
        check(add.execStart == 6 && add.execEnd == 7 && add.writeBack == 8, "ADD.D starts the cycle after MUL.D writes back");
        check(sub.execStart == 9 && sub.execEnd == 10 && sub.writeBack == 11, "SUB.D starts after its last operand arrives");
        check(m.registers.get("F4").doubleValue() == 1.0, "F4 = (2*3 + 1) - 2*3 = 1");
    }

    static void twoFinishingTogetherOldestGoesFirst() {
        // ADD.D issued first (order 1) starts a cycle earlier than ADDI (order 2); both end in cycle 3.
        Machine m = new Machine();
        fill(m.stations.fpAddStations.entries().get(0), 1, "ADD.D", 1.0, 1.0, null, null);
        m.cycle(2);
        fill(m.stations.integerStations.entries().get(0), 2, "ADDI", 10L, 5L, null, null);
        m.cycle(3);
        check(m.unit.timing(1).execEnd == 3 && m.unit.timing(2).execEnd == 3, "both finish in cycle 3");

        ExecutionUnit.BusResult first = m.cycle(4);
        check(first.tag.equals("Add1"), "the older ADD.D gets the bus first");
        check(first.waiting.equals(Arrays.asList("Int1")), "Int1 is reported as waiting");
        check(m.stations.integerStations.entries().get(0).isBusy(), "Int1 keeps its station while it waits");

        ExecutionUnit.BusResult second = m.cycle(5);
        check(second.tag.equals("Int1") && second.value.longValue() == 15L, "Int1 goes on the bus next cycle");
        check(second.waiting.isEmpty(), "nobody else is waiting");
        check(m.unit.timing(2).writeBack == 5, "ADDI write-back is cycle 5");
    }

    static void oldestWinsAcrossStationTypes() {
        // The integer station is checked after the FP stations, but its instruction is older.
        Machine m = new Machine();
        fill(m.stations.fpMulDivStations.entries().get(1), 7, "MUL.D", 1.0, 1.0, null, null);
        fill(m.stations.integerStations.entries().get(1), 4, "SUBI", 9L, 1L, null, null);
        m.config.setFpMulLatency(1);
        m.cycle(2);

        ExecutionUnit.BusResult bus = m.cycle(3);
        check(bus.tag.equals("Int2") && bus.issueOrder == 4, "issue order decides, not the station type");
        check(bus.waiting.equals(Arrays.asList("Mul2")), "Mul2 waits");
    }

    static void computesEveryOperation() {
        check(ExecutionUnit.compute("ADD.D", 1.5, 2.25).doubleValue() == 3.75, "ADD.D");
        check(ExecutionUnit.compute("SUB.D", 1.5, 2.25).doubleValue() == -0.75, "SUB.D");
        check(ExecutionUnit.compute("MUL.D", 1.5, 4.0).doubleValue() == 6.0, "MUL.D");
        check(ExecutionUnit.compute("DIV.D", 1.0, 4.0).doubleValue() == 0.25, "DIV.D");
        check(ExecutionUnit.compute("ADD.S", 0.5, 0.25).doubleValue() == 0.75, "ADD.S");
        check(ExecutionUnit.compute("SUB.S", 0.5, 0.25).doubleValue() == 0.25, "SUB.S");
        check(ExecutionUnit.compute("MUL.S", 0.5, 4.0).doubleValue() == 2.0, "MUL.S");
        check(ExecutionUnit.compute("DIV.S", 1.0, 8.0).doubleValue() == 0.125, "DIV.S");
        check(ExecutionUnit.compute("DIV.S", 1.0, 3.0).doubleValue() == (double) (1.0f / 3.0f), "DIV.S is single precision");
        check(ExecutionUnit.compute("ADDI", 16L, 8L).longValue() == 24L, "ADDI");
        check(ExecutionUnit.compute("SUBI", 16L, 8L).longValue() == 8L, "SUBI");

        // latencies come from the config
        Machine m = new Machine();
        m.config.setFpDivLatency(4);
        fill(m.stations.fpMulDivStations.entries().get(0), 1, "DIV.D", 8.0, 2.0, null, null);
        for (int c = 2; c <= 6; c++) {
            m.cycle(c);
        }
        check(m.unit.timing(1).execEnd == 5 && m.unit.timing(1).writeBack == 6, "DIV.D with latency 4: 2-5, write-back 6");
    }

    static void olderWriterDoesNotOverwriteRenamedRegister() {
        // WAW: Add1 and Add2 both write F0; Add2 is the newest, so only Add2's value may land in F0.
        Machine m = new Machine();
        m.config.setFpAddLatency(1);
        fill(m.stations.fpAddStations.entries().get(0), 1, "ADD.D", 1.0, 1.0, null, null);
        m.regStatus.setStatus("F0", "Add2");
        m.cycle(2);

        ExecutionUnit.BusResult bus = m.cycle(3);
        check(bus.tag.equals("Add1") && bus.registersWritten.isEmpty(), "Add1 must not write F0");
        check(!m.registers.containsKey("F0"), "F0 untouched");
        check("Add2".equals(m.regStatus.getStatus("F0")), "F0 still waits for Add2");
    }

    static void speculativeInstructionWaitsForBranch() {
        Machine m = new Machine();
        m.queue = new InstructionQueue(Arrays.asList(
                Instruction.fpAlu("ADD.D", "F4", "F4", "F0").withLabel("LOOP"),
                Instruction.branch("BNE", "R1", "R2", "LOOP")));
        m.branchUnit = new BranchUnit(new BranchPredictor(BranchPredictor.State.STRONGLY_TAKEN));

        ReservationStation bne = fill(m.stations.integerStations.entries().get(0), 1, "BNE", 8L, 24L, null, null);
        m.branchUnit.recordBranchIssue(1, "Int1", 1, 0, m.regStatus);
        ReservationStation add = fill(m.stations.fpAddStations.entries().get(0), 2, "ADD.D", 1.0, 1.0, null, null);

        m.cycle(2);
        check(m.unit.timing(2) == null, "the ADD.D after the branch may not start yet");
        check(m.unit.timing(1).execEnd == 2, "the branch itself runs (latency 1)");
        check(!bne.isBusy(), "the branch frees its station when it finishes");
        check(!m.branchUnit.hasUnresolvedBranch(), "the outcome was handed to the BranchUnit");

        m.cycle(3);
        check(m.unit.timing(2).execStart == 3, "predicted right, so the ADD.D starts next cycle");
        check(add.isBusy(), "the ADD.D is still there");
        check(m.unit.timing(1).writeBack == null, "branches don't write back");
    }

    static void mispredictedBranchFlushesWaitingInstruction() {
        Machine m = new Machine();
        m.queue = new InstructionQueue(Arrays.asList(
                Instruction.fpAlu("ADD.D", "F4", "F4", "F0").withLabel("LOOP"),
                Instruction.branch("BNE", "R1", "R2", "LOOP"),
                Instruction.fpAlu("SUB.D", "F6", "F4", "F2")));
        m.branchUnit = new BranchUnit(new BranchPredictor(BranchPredictor.State.STRONGLY_TAKEN));

        fill(m.stations.integerStations.entries().get(0), 1, "BNE", 24L, 24L, null, null);
        m.branchUnit.recordBranchIssue(1, "Int1", 1, 0, m.regStatus);
        ReservationStation add = fill(m.stations.fpAddStations.entries().get(0), 2, "ADD.D", 1.0, 1.0, null, null);
        m.regStatus.setStatus("F4", "Add1");

        m.writeBack(2);
        BranchResolution res = m.execute(2);
        check(res != null && res.isMispredicted() && !res.isActuallyTaken(), "BNE 24, 24 is not taken: mispredicted");
        check(!add.isBusy(), "the wrong-path ADD.D is flushed");
        check(m.queue.getPc() == 2, "fetching continues after the branch");
        check(m.regStatus.getStatus("F4") == null, "register status is restored");

        // the same station is reused by a new instruction with the same tag
        fill(add, 3, "SUB.D", 5.0, 1.0, null, null);
        m.cycle(3);
        m.cycle(4);
        ExecutionUnit.BusResult bus = m.cycle(5);
        check(bus != null && bus.value.doubleValue() == 4.0 && bus.issueOrder == 3, "the new SUB.D runs normally");
    }

    static void loadUsesCacheTimeAndTheBus() {
        Machine m = new Machine();
        m.memory.writeDouble(40, 6.5);
        LoadStoreBuffer load = m.stations.loadBuffers.entries().get(0);
        fill(load, 2, "L.D", null, null, "Int1", null);
        load.setOffset(8);
        m.regStatus.setStatus("F0", "Load1");
        fill(m.stations.integerStations.entries().get(0), 1, "ADDI", 30L, 2L, null, null);

        m.cycle(1); // ADDI runs
        m.cycle(2); // ADDI writes the base address 32, the load can't start in the same cycle
        check(m.unit.timing(2) == null, "the load waits one cycle after getting its base register");

        m.cycle(3); // first access to the block: 1 + 10 = 11 cycles, 3..13
        check(m.unit.cyclesLeft("Load1") == 10, "a miss costs hit latency + miss penalty");
        for (int c = 4; c <= 13; c++) {
            check(m.cycle(c) == null, "nothing on the bus while the load runs");
        }
        ExecutionUnit.BusResult bus = m.cycle(14);
        check(bus.tag.equals("Load1") && bus.value.doubleValue() == 6.5, "the loaded value goes on the bus");
        check(m.registers.get("F0").doubleValue() == 6.5, "F0 gets the loaded value");
        check(!load.isBusy(), "the load buffer is freed");
    }

    static void storeWritesMemoryWithoutTheBus() {
        Machine m = new Machine();
        LoadStoreBuffer store = m.stations.storeBuffers.entries().get(0);
        fill(store, 2, "S.D", 16L, null, null, "Mul1");
        fill(m.stations.fpMulDivStations.entries().get(0), 1, "MUL.D", 2.0, 4.0, null, null);
        m.config.setFpMulLatency(1);

        m.cycle(1);             // MUL.D runs
        m.cycle(2);             // MUL.D writes 8.0, the store gets its value
        check(m.unit.timing(2) == null, "store starts the cycle after its value arrives");

        ExecutionUnit.BusResult bus = m.cycle(3); // miss: 11 cycles, 3..13
        check(bus == null, "nothing else to write back");
        for (int c = 4; c < 13; c++) {
            m.cycle(c);
        }
        check(store.isBusy() && m.memory.readDouble(16) == 0.0, "memory is written only when the store finishes");
        m.cycle(13);
        check(!store.isBusy(), "the store frees its buffer when the cache write finishes");
        check(m.memory.readDouble(16) == 8.0, "memory holds the stored value");
        check(m.unit.timing(2).execEnd == 13 && m.unit.timing(2).writeBack == null, "stores have no write-back");
        check(m.writeBack(14) == null, "stores never use the bus");
    }

    static void copyIsIndependent() {
        Machine m = new Machine();
        fill(m.stations.fpAddStations.entries().get(0), 1, "ADD.D", 1.0, 1.0, null, null);
        m.cycle(2);
        ExecutionUnit saved = m.unit.copy();

        m.cycle(3);
        m.cycle(4);
        check(saved.cyclesLeft("Add1") == 1, "the copy still has 1 cycle left");
        check(saved.timing(1).execEnd == null, "the copy didn't see the end");
        check(m.unit.timing(1).writeBack == 4, "the original went on");
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
