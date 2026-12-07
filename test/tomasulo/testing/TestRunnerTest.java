package tomasulo.testing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import tomasulo.memory.SimConfig;

/** Tests for TestRunner with a fake engine. Run main. */
public class TestRunnerTest {

    public static void main(String[] args) throws IOException {
        readsSettingsAndRegisters();
        rejectsUnknownSetting();
        readsTableSkippingHeaderAndComments();
        matchingTablePasses();
        reportsEveryWrongCycle();
        reportsWrongInstructionAndRowCount();
        checksAProgramFromFiles();
        System.out.println("All TestRunner tests passed.");
    }

    static final List<String> FILE = Arrays.asList(
            "# a comment",
            "R1 = 16",
            "F2 = 2.5",
            "FpMulLatency = 4",
            "",
            "instruction      | issue | start | end | write-back",
            "LOOP: L.D F0, 0(R1) | 1  | 2     | 3   | 4",
            "ADDI R1, R1, #8  | 2     | 3     | 3   | 5",
            "S.D F0, 0(R1)    | 3     | 6     | 6   | -");

    static void readsSettingsAndRegisters() {
        SimConfig c = TestRunner.readConfig(FILE);
        check(c.getIntRegister(1) == 16, "R1 = 16");
        check(c.getFpRegister(2) == 2.5, "F2 = 2.5");
        check(c.getFpMulLatency() == 4, "FpMulLatency = 4");
        check(c.getFpAddLatency() == 2, "anything not listed keeps its default");
    }

    static void rejectsUnknownSetting() {
        try {
            TestRunner.readConfig(Arrays.asList("Banana = 3"));
        } catch (IllegalArgumentException e) {
            check(e.getMessage().contains("Line 1"), "the error names the line");
            return;
        }
        throw new AssertionError("unknown setting should be rejected");
    }

    static void readsTableSkippingHeaderAndComments() {
        List<TestRunner.Row> rows = TestRunner.readTable(FILE);
        check(rows.size() == 3, "3 rows, no header");
        check(rows.get(1).instruction.equals("ADDI R1, R1, #8"), "a # inside a row is not a comment");
        check(rows.get(2).writeBack == null, "- means no cycle");
        check(rows.get(0).execEnd == 3, "numbers are read");
    }

    static List<TestRunner.Row> goodRun() {
        return Arrays.asList(
                new TestRunner.Row("L.D F0,0(R1)", 1, 2, 3, 4),
                new TestRunner.Row("addi r1, r1, #8", 2, 3, 3, 5),
                new TestRunner.Row("S.D F0, 0(R1)", 3, 6, 6, null));
    }

    static void matchingTablePasses() {
        List<String> problems = TestRunner.compare(TestRunner.readTable(FILE), goodRun());
        check(problems.isEmpty(), "spacing, case and the label don't matter: " + problems);
    }

    static void reportsEveryWrongCycle() {
        List<TestRunner.Row> run = Arrays.asList(
                new TestRunner.Row("L.D F0, 0(R1)", 1, 2, 3, 4),
                new TestRunner.Row("ADDI R1, R1, #8", 2, 3, 4, 6),
                new TestRunner.Row("S.D F0, 0(R1)", 3, 6, 6, 7));
        List<String> problems = TestRunner.compare(TestRunner.readTable(FILE), run);
        check(problems.size() == 3, "3 wrong cycles: " + problems);
        check(problems.get(0).equals("row 2 (ADDI R1, R1, #8): execute end expected 3, got 4"), problems.get(0));
        check(problems.get(2).equals("row 3 (S.D F0, 0(R1)): write-back expected -, got 7"), problems.get(2));
    }

    static void reportsWrongInstructionAndRowCount() {
        List<TestRunner.Row> run = Arrays.asList(
                new TestRunner.Row("L.D F0, 0(R1)", 1, 2, 3, 4),
                new TestRunner.Row("SUBI R1, R1, #8", 2, 3, 3, 5));
        List<String> problems = TestRunner.compare(TestRunner.readTable(FILE), run);
        check(problems.size() == 2, "wrong instruction + missing row: " + problems);
        check(problems.get(0).contains("got SUBI R1, R1, #8"), problems.get(0));
        check(problems.get(1).equals("expected 3 rows, got 2"), problems.get(1));
    }

    static void checksAProgramFromFiles() throws IOException {
        Path dir = Files.createTempDirectory("runner");
        Path program = dir.resolve("demo.txt");
        Path expected = dir.resolve("demo.expected");
        Files.write(program, Arrays.asList("L.D F0, 0(R1)", "ADDI R1, R1, #8", "S.D F0, 0(R1)"));
        Files.write(expected, FILE);

        final String[] seenProgram = new String[1];
        final SimConfig[] seenConfig = new SimConfig[1];
        TestRunner runner = new TestRunner((config, text) -> {
            seenProgram[0] = text;
            seenConfig[0] = config;
            return goodRun();
        });

        check(runner.check(program, expected).isEmpty(), "the fake engine matches the table");
        check(seenProgram[0].startsWith("L.D F0, 0(R1)"), "the engine gets the program text");
        check(seenConfig[0].getIntRegister(1) == 16, "the engine gets the settings");
        check(runner.runAll(dir), "runAll passes too");

        TestRunner broken = new TestRunner((config, text) -> {
            throw new IllegalStateException("boom");
        });
        check(!broken.runAll(dir), "a crash counts as a failure");

        Files.delete(program);
        Files.delete(expected);
        Files.delete(dir);
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
