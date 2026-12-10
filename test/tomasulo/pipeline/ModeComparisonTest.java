package tomasulo.pipeline;

import static tomasulo.testutil.Check.check;
import static tomasulo.testutil.Check.equal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import tomasulo.api.SimMode;
import tomasulo.api.SimulationEngine;
import tomasulo.api.SimulationSnapshot;
import tomasulo.engine.TomasuloEngine;
import tomasulo.issue.Instruction;
import tomasulo.memory.Memory;
import tomasulo.memory.SimConfig;
import tomasulo.parser.ParseException;
import tomasulo.parser.ProgramParser;

/**
 * Runs the same program in both modes and checks that they end with the same registers and the same memory (only
 * the timing may differ), and that the regular pipeline is the slower one. Run main; it throws on the first failure.
 */
public class ModeComparisonTest {
    static final Path TESTS = Paths.get("tests");

    public static void main(String[] args) throws IOException {
        pdfExampleEndsWithTheSameResultsInBothModes();
        modeComparisonProgramEndsWithTheSameResultsInBothModes();
        everyProgramWithoutBranchesAgreesInBothModes();
        regularPipelineIsNeverFasterOnTheComparisonPrograms();
        System.out.println("All mode comparison tests passed.");
    }

    static String read(String name) throws IOException {
        return new String(Files.readAllBytes(TESTS.resolve(name)), StandardCharsets.UTF_8);
    }

    static SimulationSnapshot runToEnd(SimulationEngine engine, SimConfig config, String program, SimMode mode) {
        engine.load(config, program, mode);
        SimulationSnapshot last = engine.snapshot();
        while (!engine.isFinished()) {
            last = engine.step();
        }
        return last;
    }

    static SimulationSnapshot tomasulo(SimConfig config, String program) {
        return runToEnd(new TomasuloEngine(), config, program, SimMode.TOMASULO);
    }

    static SimulationSnapshot regular(SimConfig config, String program) {
        return runToEnd(new RegularPipelineEngine(), config, program, SimMode.REGULAR_PIPELINE);
    }

    /** Every integer register, FP register and memory byte must be the same. Returns the differences. */
    static List<String> differences(SimulationSnapshot a, SimulationSnapshot b) {
        List<String> problems = new ArrayList<>();
        for (int i = 0; i < SimulationSnapshot.REGISTER_COUNT; i++) {
            if (a.getIntRegister(i) != b.getIntRegister(i)) {
                problems.add("R" + i + ": " + a.getIntRegister(i) + " vs " + b.getIntRegister(i));
            }
            if (Double.compare(a.getFpRegister(i), b.getFpRegister(i)) != 0) {
                problems.add("F" + i + ": " + a.getFpRegister(i) + " vs " + b.getFpRegister(i));
            }
        }
        Memory ma = a.getMemory();
        Memory mb = b.getMemory();
        check(ma != null && mb != null, "both modes must put the memory in the snapshot");
        equal(ma.size(), mb.size(), "memory size");
        for (int addr = 0; addr < ma.size(); addr++) {
            if (ma.getByte(addr) != mb.getByte(addr)) {
                problems.add("memory byte " + addr + ": " + ma.getByte(addr) + " vs " + mb.getByte(addr));
                if (problems.size() > 10) {
                    break;
                }
            }
        }
        return problems;
    }

    /** The loop from the project description, with F4 = 2 and F6 = 1: F2 = 4*2+1, 2*2+1, 3*2+1, 6*2+1. */
    static void pdfExampleEndsWithTheSameResultsInBothModes() throws IOException {
        SimConfig config = new SimConfig();
        config.setFpRegister(4, 2);
        config.setFpRegister(6, 1);
        String program = read("m1_pdf_example.txt");
        SimulationSnapshot t = tomasulo(config, program);
        SimulationSnapshot r = regular(config, program);

        check(differences(t, r).isEmpty(), "the PDF example must end the same in both modes: " + differences(t, r));
        for (SimulationSnapshot s : new SimulationSnapshot[] {t, r}) {
            equal(32L, s.getIntRegister(1), "R1 at the end");
            check(s.getFpRegister(2) == 13.0, "F2 at the end is 13.0, got " + s.getFpRegister(2));
            check(s.getMemory().readDouble(0) == 9.0 && s.getMemory().readDouble(8) == 5.0
                    && s.getMemory().readDouble(16) == 7.0 && s.getMemory().readDouble(24) == 13.0,
                    "memory at 0, 8, 16 and 24 holds 9, 5, 7 and 13");
        }
        check(r.getCycle() > t.getCycle(), "the regular pipeline (" + r.getCycle()
                + " cycles) must be slower than Tomasulo (" + t.getCycle() + ")");
    }

    static void modeComparisonProgramEndsWithTheSameResultsInBothModes() throws IOException {
        SimConfig config = new SimConfig();
        config.setFpRegister(4, 2.5);
        for (int i : new int[] {8, 10, 14, 16}) {
            config.setFpRegister(i, i / 2.0);
        }
        String program = read("m1_mode_comparison.txt");
        SimulationSnapshot t = tomasulo(config, program);
        SimulationSnapshot r = regular(config, program);
        check(differences(t, r).isEmpty(), "m1_mode_comparison must end the same in both modes: " + differences(t, r));
        check(t.getFpRegister(2) == 10.0, "F2 = 4.0 * 2.5 in both modes");
        check(r.getCycle() > t.getCycle(), "regular (" + r.getCycle() + ") must be slower than Tomasulo ("
                + t.getCycle() + ")");
    }

    /** Programs without a branch always end, so every such program in tests/ can be run in both modes. */
    static void everyProgramWithoutBranchesAgreesInBothModes() throws IOException {
        List<Path> programs = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(TESTS, "*.txt")) {
            for (Path p : files) {
                programs.add(p);
            }
        }
        Collections.sort(programs);
        int compared = 0;
        for (Path p : programs) {
            String text = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
            List<Instruction> instructions;
            try {
                instructions = ProgramParser.parse(text).getInstructions();
            } catch (ParseException bad) {
                continue; // the bad-input program
            }
            boolean hasBranch = false;
            for (Instruction in : instructions) {
                hasBranch |= in.isBranch();
            }
            if (hasBranch) {
                continue;
            }
            SimConfig config = new SimConfig();
            for (int i = 1; i < 32; i++) {
                config.setIntRegister(i, i % 8 * 8L); // addresses 8..56, all inside the initial data
                config.setFpRegister(i, i + 0.5);
            }
            List<String> problems = differences(tomasulo(config, text), regular(config, text));
            check(problems.isEmpty(), p.getFileName() + " ends differently in the two modes: " + problems);
            compared++;
        }
        check(compared >= 8, "expected to compare at least 8 programs, compared " + compared);
    }

    static void regularPipelineIsNeverFasterOnTheComparisonPrograms() throws IOException {
        SimConfig config = new SimConfig();
        for (String name : new String[] {"m1_mode_comparison.txt", "m1_pdf_example.txt"}) {
            String program = read(name);
            int t = tomasulo(config, program).getCycle();
            int r = regular(config, program).getCycle();
            check(r >= t, name + ": regular " + r + " must not beat Tomasulo " + t);
        }
    }
}
