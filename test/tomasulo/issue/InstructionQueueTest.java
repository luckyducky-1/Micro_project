package tomasulo.issue;

import java.util.Arrays;
import java.util.List;

/** Plain-Java tests for InstructionQueue. Run main; it throws on the first failure. */
public class InstructionQueueTest {
    public static void main(String[] args) {
        sequentialFetchAndDequeue();
        jumpBackToLoopIncrementsIteration();
        redirectDiscardsQueuedInstructionsAndRollsBackIteration();
        unknownLabelThrows();
        capacityLimitsFetch();
        copyIsDeep();
        System.out.println("All InstructionQueue tests passed.");
    }

    static void sequentialFetchAndDequeue() {
        List<Instruction> prog = Arrays.asList(
                Instruction.load("L.D", "F0", 0, "R1"),
                Instruction.fpAlu("ADD.D", "F2", "F0", "F4"),
                Instruction.store("S.D", "F2", 0, "R1")
        );
        InstructionQueue q = new InstructionQueue(prog);
        check(q.getPc() == 0 && q.isEmpty(), "queue should start empty at PC 0");

        InstructionQueue.FetchedInstruction f0 = q.fetchNext();
        check(f0 != null && f0.getPc() == 0 && f0.getIteration() == 1, "first fetch should be PC 0, iter 1");
        check(q.getPc() == 1 && q.size() == 1, "PC should advance to 1");

        q.fill();
        check(q.size() == 3 && q.isEndOfProgram(), "fill should fetch remaining instructions");
        check(q.fetchNext() == null, "fetching past end of program should return null");

        check(q.dequeue().getPc() == 0, "FIFO dequeue should return PC 0 first");
        check(q.dequeue().getPc() == 1, "FIFO dequeue should return PC 1 second");
        check(q.dequeue().getPc() == 2, "FIFO dequeue should return PC 2 third");
        check(q.isEmpty(), "queue should be empty after draining");
    }

    static void jumpBackToLoopIncrementsIteration() {
        List<Instruction> prog = Arrays.asList(
                Instruction.fpAlu("ADD.D", "F4", "F4", "F0").withLabel("LOOP"),
                Instruction.intImm("ADDI", "R1", "R1", 8),
                Instruction.branch("BNE", "R1", "R2", "LOOP")
        );
        InstructionQueue q = new InstructionQueue(prog);
        check(q.resolveLabel("LOOP") == 0, "LOOP label should resolve to PC 0");

        check(q.fetchNext().getIteration() == 1, "first loop fetch should be iter 1");
        q.dequeue();
        q.fetchNext();
        q.dequeue();
        q.fetchNext();
        q.dequeue();

        q.redirectPc(q.resolveLabel("LOOP"));
        InstructionQueue.FetchedInstruction iter2 = q.fetchNext();
        check(iter2.getPc() == 0 && iter2.getIteration() == 2,
                "jumping back to LOOP should fetch PC 0 with iter 2");
    }

    static void redirectDiscardsQueuedInstructionsAndRollsBackIteration() {
        List<Instruction> prog = Arrays.asList(
                Instruction.fpAlu("ADD.D", "F4", "F4", "F0").withLabel("LOOP"),
                Instruction.branch("BNE", "R1", "R2", "LOOP"),
                Instruction.fpAlu("ADD.D", "F6", "F4", "F2")
        );
        InstructionQueue q = new InstructionQueue(prog);
        q.fill(); // fetches PC 0 (iter 1), PC 1 (iter 1), PC 2 (iter 1)
        q.dequeue(); // PC 0 issued
        q.dequeue(); // PC 1 (BNE) issued

        // PC 2 is sitting in queue as speculative fall-through; redirect back to LOOP
        q.redirectPc(0);
        check(q.isEmpty() && q.getPc() == 0, "redirect should flush queue and set PC to 0");

        // Later, when we fall through to PC 2 for real, its iteration should still be 1
        q.redirectPc(2);
        InstructionQueue.FetchedInstruction fallThrough = q.fetchNext();
        check(fallThrough.getPc() == 2 && fallThrough.getIteration() == 1,
                "rolled-back PC 2 should fetch with iteration 1");
    }

    static void unknownLabelThrows() {
        InstructionQueue q = new InstructionQueue(Arrays.asList(
                Instruction.intImm("ADDI", "R1", "R0", 8)
        ));
        try {
            q.resolveLabel("MISSING");
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("unknown label should throw IllegalArgumentException");
    }

    static void capacityLimitsFetch() {
        List<Instruction> prog = Arrays.asList(
                Instruction.intImm("ADDI", "R1", "R0", 1),
                Instruction.intImm("ADDI", "R2", "R0", 2),
                Instruction.intImm("ADDI", "R3", "R0", 3)
        );
        InstructionQueue q = new InstructionQueue(prog, java.util.Collections.emptyMap(), 2);
        q.fill();
        check(q.size() == 2 && q.getPc() == 2, "queue capacity 2 should stop after 2 fetches");
        check(q.fetchNext() == null, "fetchNext when full should return null");
    }

    static void copyIsDeep() {
        List<Instruction> prog = Arrays.asList(
                Instruction.intImm("ADDI", "R1", "R0", 1),
                Instruction.intImm("ADDI", "R2", "R0", 2)
        );
        InstructionQueue original = new InstructionQueue(prog);
        original.fetchNext();
        InstructionQueue copy = original.copy();

        copy.fetchNext();
        copy.dequeue();
        check(original.size() == 1 && original.getPc() == 1, "mutating copy must not affect original");
        check(copy.size() == 1 && copy.getPc() == 2, "copy should track its own PC and queue");
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
