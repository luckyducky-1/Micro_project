package tomasulo.testing;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import tomasulo.memory.SimConfig;

/**
 * Runs a test program and compares its timing table (issue, execute start, execute end,
 * write-back) with a hand-traced table.
 *
 * Every program tests/NAME.txt can have an expected file tests/NAME.expected (an .expected file with
 * no NAME.txt next to it, like NAME.regular.expected, is skipped by runAll):
 *
 *   # comment
 *   R1 = 16                  register values (R or F)
 *   FpMulLatency = 10        any int setting of SimConfig, by its setter name without "set"
 *
 *   ADD.D F2, F4, F6 | 1 | 2 | 3 | 4
 *   S.D F2, 0(R1)    | 2 | 5 | 5 | -      use - for a cycle that never happens
 *
 * Settings not listed keep the SimConfig defaults. Rows are in the order the engine lists them.
 */
public class TestRunner {

    /** One row of the timing table. A cycle that never happened is null. */
    public static class Row {
        public final String instruction;
        public final Integer issue;
        public final Integer execStart;
        public final Integer execEnd;
        public final Integer writeBack;

        public Row(String instruction, Integer issue, Integer execStart, Integer execEnd, Integer writeBack) {
            this.instruction = instruction;
            this.issue = issue;
            this.execStart = execStart;
            this.execEnd = execEnd;
            this.writeBack = writeBack;
        }
    }

    /** Runs a program to the end and returns its timing table. The simulation loop plugs in here. */
    public interface ProgramRunner {
        List<Row> run(SimConfig config, String programText);
    }

    private final ProgramRunner runner;

    public TestRunner(ProgramRunner runner) {
        this.runner = runner;
    }

    /** Runs every program in the folder that has an .expected file. Returns true if all of them pass. */
    public boolean runAll(Path folder) throws IOException {
        int passed = 0;
        int failed = 0;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, "*.expected")) {
            for (Path expected : files) {
                String name = expected.getFileName().toString().replace(".expected", "");
                Path program = folder.resolve(name + ".txt");
                if (!Files.exists(program)) {
                    continue; // e.g. NAME.regular.expected is for the regular pipeline, not this engine
                }

                List<String> problems;
                try {
                    problems = check(program, expected);
                } catch (RuntimeException e) {
                    problems = new ArrayList<>();
                    problems.add("crashed: " + e);
                }

                if (problems.isEmpty()) {
                    System.out.println("PASS " + name);
                    passed++;
                } else {
                    System.out.println("FAIL " + name);
                    for (String p : problems) {
                        System.out.println("    " + p);
                    }
                    failed++;
                }
            }
        }
        System.out.println(passed + " passed, " + failed + " failed");
        return failed == 0;
    }

    /** Runs one program. Returns one message per difference, so an empty list means it passed. */
    public List<String> check(Path programFile, Path expectedFile) throws IOException {
        String program = new String(Files.readAllBytes(programFile), StandardCharsets.UTF_8);
        List<String> lines = Files.readAllLines(expectedFile, StandardCharsets.UTF_8);

        SimConfig config = readConfig(lines);
        List<Row> expected = readTable(lines);
        List<Row> actual = runner.run(config, program);
        return compare(expected, actual);
    }

    static SimConfig readConfig(List<String> lines) {
        SimConfig config = new SimConfig();
        for (int i = 0; i < lines.size(); i++) {
            String line = stripComment(lines.get(i));
            if (line.isEmpty() || line.contains("|")) {
                continue;
            }
            String[] parts = line.split("=");
            if (parts.length != 2) {
                throw new IllegalArgumentException("Line " + (i + 1) + ": expected NAME = VALUE, got: " + line);
            }
            String name = parts[0].trim();
            String value = parts[1].trim();

            try {
                if (name.matches("[Rr]\\d+")) {
                    config.setIntRegister(Integer.parseInt(name.substring(1)), Long.parseLong(value));
                } else if (name.matches("[Ff]\\d+")) {
                    config.setFpRegister(Integer.parseInt(name.substring(1)), Double.parseDouble(value));
                } else {
                    Method setter = SimConfig.class.getMethod("set" + name, int.class);
                    setter.invoke(config, Integer.parseInt(value));
                }
            } catch (NoSuchMethodException e) {
                throw new IllegalArgumentException("Line " + (i + 1) + ": unknown setting " + name);
            } catch (ReflectiveOperationException | RuntimeException e) {
                throw new IllegalArgumentException("Line " + (i + 1) + ": bad value for " + name + ": " + value);
            }
        }
        return config;
    }

    static List<Row> readTable(List<String> lines) {
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = stripComment(lines.get(i));
            if (!line.contains("|")) {
                continue;
            }
            String[] cells = line.split("\\|");
            if (cells.length != 5) {
                throw new IllegalArgumentException("Line " + (i + 1) + ": a row needs 5 columns: " + line);
            }
            if (cells[0].trim().equalsIgnoreCase("instruction")) {
                continue; // header row
            }
            rows.add(new Row(cells[0].trim(), cycle(cells[1], i), cycle(cells[2], i),
                    cycle(cells[3], i), cycle(cells[4], i)));
        }
        return rows;
    }

    static List<String> compare(List<Row> expected, List<Row> actual) {
        List<String> problems = new ArrayList<>();
        int n = Math.min(expected.size(), actual.size());

        for (int i = 0; i < n; i++) {
            Row e = expected.get(i);
            Row a = actual.get(i);
            String where = "row " + (i + 1) + " (" + e.instruction + "): ";

            if (!sameInstruction(e.instruction, a.instruction)) {
                problems.add(where + "expected this instruction, got " + a.instruction);
                continue;
            }
            compareCycle(problems, where, "issue", e.issue, a.issue);
            compareCycle(problems, where, "execute start", e.execStart, a.execStart);
            compareCycle(problems, where, "execute end", e.execEnd, a.execEnd);
            compareCycle(problems, where, "write-back", e.writeBack, a.writeBack);
        }

        if (expected.size() != actual.size()) {
            problems.add("expected " + expected.size() + " rows, got " + actual.size());
        }
        return problems;
    }

    private static void compareCycle(List<String> problems, String where, String column,
                                     Integer expected, Integer actual) {
        boolean same = expected == null ? actual == null : expected.equals(actual);
        if (!same) {
            problems.add(where + column + " expected " + show(expected) + ", got " + show(actual));
        }
    }

    // Ignore spacing, case and a leading "LOOP:" label.
    private static boolean sameInstruction(String a, String b) {
        return normalize(a).equals(normalize(b));
    }

    private static String normalize(String text) {
        String s = text == null ? "" : text.replaceAll("\\s+", "").toUpperCase();
        return s.replaceFirst("^[A-Z0-9_]+:", "");
    }

    private static Integer cycle(String cell, int lineIndex) {
        String s = cell.trim();
        if (s.equals("-") || s.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Line " + (lineIndex + 1) + ": not a cycle number: " + s);
        }
    }

    private static String show(Integer cycle) {
        return cycle == null ? "-" : cycle.toString();
    }

    private static String stripComment(String line) {
        int hash = line.indexOf('#');
        // "#" is also used for immediates like #8, so only treat it as a comment at the start of a line
        if (hash >= 0 && line.substring(0, hash).trim().isEmpty()) {
            return "";
        }
        return line.trim();
    }
}
