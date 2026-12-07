package tomasulo.parser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import tomasulo.api.SimulationException;

/**
 * Thrown when a program file has errors. It carries every error found, each with its line number, so the user can
 * fix them all in one go. The message is those errors, one per line, ready to show.
 */
public class ParseException extends SimulationException {

    /** One problem in the file. */
    public static final class Problem {
        private final int line;
        private final String message;

        public Problem(int line, String message) {
            this.line = line;
            this.message = message;
        }

        /** The 1-based line number in the file. */
        public int getLine() { return line; }
        public String getMessage() { return message; }

        @Override
        public String toString() {
            return "Line " + line + ": " + message;
        }
    }

    private final List<Problem> problems;

    public ParseException(List<Problem> problems) {
        super(describe(problems));
        this.problems = Collections.unmodifiableList(new ArrayList<>(problems));
    }

    public List<Problem> getProblems() {
        return problems;
    }

    private static String describe(List<Problem> problems) {
        StringBuilder sb = new StringBuilder();
        for (Problem p : problems) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(p);
        }
        return sb.toString();
    }
}
