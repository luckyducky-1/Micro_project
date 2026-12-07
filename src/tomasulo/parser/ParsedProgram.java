package tomasulo.parser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tomasulo.issue.Instruction;

/** The result of parsing: the instructions in order, the label table and the source line of each instruction. */
public final class ParsedProgram {
    private final List<Instruction> instructions;
    private final Map<String, Integer> labels;
    private final List<Integer> sourceLines;

    ParsedProgram(List<Instruction> instructions, Map<String, Integer> labels, List<Integer> sourceLines) {
        this.instructions = Collections.unmodifiableList(new ArrayList<>(instructions));
        this.labels = Collections.unmodifiableMap(new LinkedHashMap<>(labels));
        this.sourceLines = Collections.unmodifiableList(new ArrayList<>(sourceLines));
    }

    public List<Instruction> getInstructions() { return instructions; }

    /** Label name to the index of the instruction it points at. A label after the last instruction points at size(). */
    public Map<String, Integer> getLabels() { return labels; }

    /** The 1-based line of the file each instruction came from. */
    public List<Integer> getSourceLines() { return sourceLines; }

    public int size() { return instructions.size(); }
}
