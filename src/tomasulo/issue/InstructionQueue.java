package tomasulo.issue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Holds the program counter (PC), label-to-PC table, and FIFO queue of fetched instructions
 * waiting to be issued.
 *
 * <p>Tracks per-PC loop iteration counts so every dynamic occurrence of an instruction inside
 * a loop (e.g. jumping back to {@code LOOP:}) gets its own 1-based iteration number.
 */
public class InstructionQueue {

    public static final int DEFAULT_CAPACITY = 16;

    /** One dynamic fetched instruction sitting in the queue. */
    public static final class FetchedInstruction {
        private final Instruction instruction;
        private final int pc;
        private final int iteration;

        public FetchedInstruction(Instruction instruction, int pc, int iteration) {
            this.instruction = instruction;
            this.pc = pc;
            this.iteration = iteration;
        }

        public Instruction getInstruction() { return instruction; }
        public int getPc() { return pc; }
        public int getIteration() { return iteration; }

        @Override
        public String toString() {
            return instruction.getText() + " [iter " + iteration + "]";
        }
    }

    private final List<Instruction> program;
    private final Map<String, Integer> labels;
    private final int capacity;
    private final Deque<FetchedInstruction> queue = new ArrayDeque<>();
    private final Map<Integer, Integer> fetchCounts = new HashMap<>();
    private int pc;

    public InstructionQueue(List<Instruction> program) {
        this(program, extractLabels(program), DEFAULT_CAPACITY);
    }

    public InstructionQueue(List<Instruction> program, Map<String, Integer> labels) {
        this(program, labels, DEFAULT_CAPACITY);
    }

    public InstructionQueue(List<Instruction> program, Map<String, Integer> labels, int capacity) {
        if (program == null) {
            throw new IllegalArgumentException("Program must not be null.");
        }
        if (capacity < 1) {
            throw new IllegalArgumentException("Queue capacity must be at least 1.");
        }
        this.program = Collections.unmodifiableList(new ArrayList<>(program));
        this.labels = Collections.unmodifiableMap(new HashMap<>(labels));
        this.capacity = capacity;
        this.pc = 0;
    }

    private InstructionQueue(InstructionQueue other) {
        this.program = other.program;
        this.labels = other.labels;
        this.capacity = other.capacity;
        this.pc = other.pc;
        this.queue.addAll(other.queue);
        this.fetchCounts.putAll(other.fetchCounts);
    }

    private static Map<String, Integer> extractLabels(List<Instruction> program) {
        Map<String, Integer> map = new HashMap<>();
        if (program == null) {
            return map;
        }
        for (int i = 0; i < program.size(); i++) {
            String label = program.get(i).getLabel();
            if (label != null && !label.isEmpty()) {
                map.put(label, i);
            }
        }
        return map;
    }

    /**
     * Fetches the instruction at the current PC into the back of the queue and advances PC by 1.
     *
     * @return the fetched instruction, or {@code null} if PC is past the end of the program
     *         or the queue is full.
     */
    public FetchedInstruction fetchNext() {
        if (pc < 0 || pc >= program.size() || queue.size() >= capacity) {
            return null;
        }
        int currentPc = pc;
        int iteration = fetchCounts.getOrDefault(currentPc, 0) + 1;
        fetchCounts.put(currentPc, iteration);
        FetchedInstruction fetched = new FetchedInstruction(program.get(currentPc), currentPc, iteration);
        queue.addLast(fetched);
        pc = currentPc + 1;
        return fetched;
    }

    /** Fills the queue up to capacity or until the end of the program. */
    public void fill() {
        while (queue.size() < capacity && pc >= 0 && pc < program.size()) {
            fetchNext();
        }
    }

    public FetchedInstruction peek() {
        return queue.peekFirst();
    }

    public FetchedInstruction dequeue() {
        return queue.pollFirst();
    }

    /**
     * Clears any already-fetched instructions in the queue (rolling back their uncommitted
     * fetch counts) and redirects PC to {@code newPc}.
     *
     * <p>Called when a branch is predicted taken (e.g. jumping back to {@code LOOP}) and when
     * recovering from a branch misprediction.
     */
    public void redirectPc(int newPc) {
        if (newPc < 0 || newPc > program.size()) {
            throw new IllegalArgumentException("PC out of range: " + newPc);
        }
        while (!queue.isEmpty()) {
            FetchedInstruction discarded = queue.pollLast();
            int count = fetchCounts.getOrDefault(discarded.getPc(), 0);
            if (count > 1) {
                fetchCounts.put(discarded.getPc(), count - 1);
            } else {
                fetchCounts.remove(discarded.getPc());
            }
        }
        this.pc = newPc;
    }

    public int resolveLabel(String label) {
        Integer target = labels.get(label);
        if (target == null) {
            throw new IllegalArgumentException("Unknown branch target label: " + label);
        }
        return target;
    }

    public int getPc() { return pc; }
    public int getCapacity() { return capacity; }
    public int size() { return queue.size(); }
    public boolean isEmpty() { return queue.isEmpty(); }
    public boolean isEndOfProgram() { return pc >= program.size(); }
    public int programSize() { return program.size(); }

    public List<FetchedInstruction> entries() {
        return Collections.unmodifiableList(new ArrayList<>(queue));
    }

    /** Plain-string list of queued instructions for {@code SimulationSnapshot.getQueue()}. */
    public List<String> formatQueue() {
        List<String> lines = new ArrayList<>(queue.size());
        for (FetchedInstruction item : queue) {
            lines.add(item.getInstruction().getText());
        }
        return lines;
    }

    /** Deep copy for cycle snapshots. */
    public InstructionQueue copy() {
        return new InstructionQueue(this);
    }
}
