package tomasulo.gui;

import static tomasulo.testutil.Check.check;
import static tomasulo.testutil.Check.equal;

import java.util.Map;

import tomasulo.memory.SimConfig;

/** Reading the setup form: parsing, error messages, and M5's validation rules. */
public class ConfigModelTest {
    public static void main(String[] args) {
        defaultsAreValidAndMatchSimConfig();
        everyFieldReachesTheConfig();
        notANumberIsReportedByName();
        allProblemsAreReportedTogether();
        m5ValidationRulesAreApplied();
        registersAreParsed();
        r0MustStayZero();
        blankRegistersMeanZero();
        System.out.println("All ConfigModel tests passed.");
    }

    private static ConfigModel.Result build(Map<String, String> values, String[] ints, String[] fps) {
        return ConfigModel.build(values, ints, fps);
    }

    private static ConfigModel.Result buildWith(String key, String value) {
        Map<String, String> values = ConfigModel.defaultValues();
        values.put(key, value);
        return build(values, new String[32], new String[32]);
    }

    static void defaultsAreValidAndMatchSimConfig() {
        ConfigModel.Result r = build(ConfigModel.defaultValues(), new String[32], new String[32]);
        check(r.isValid(), "defaults should be valid, got " + r.getErrors());
        equal(new SimConfig().getFpMulLatency(), r.getConfig().getFpMulLatency(), "default FP multiply latency");
        equal(new SimConfig().getCacheSize(), r.getConfig().getCacheSize(), "default cache size");
    }

    static void everyFieldReachesTheConfig() {
        Map<String, String> values = ConfigModel.defaultValues();
        values.put("fpAddLatency", "3");
        values.put("fpMulLatency", "7");
        values.put("fpDivLatency", "25");
        values.put("intAluLatency", "2");
        values.put("branchLatency", "2");
        values.put("loadLatency", "4");
        values.put("storeLatency", "5");
        values.put("fpAddStations", "1");
        values.put("fpMulDivStations", "4");
        values.put("integerStations", "5");
        values.put("loadBuffers", "6");
        values.put("storeBuffers", "7");
        values.put("cacheSize", "128");
        values.put("blockSize", "32");
        values.put("cacheHitLatency", "2");
        values.put("cacheMissPenalty", "20");
        values.put("memorySize", "2048");
        ConfigModel.Result r = build(values, new String[32], new String[32]);
        check(r.isValid(), "should be valid, got " + r.getErrors());
        SimConfig c = r.getConfig();
        equal(3, c.getFpAddLatency(), "fpAddLatency");
        equal(7, c.getFpMulLatency(), "fpMulLatency");
        equal(25, c.getFpDivLatency(), "fpDivLatency");
        equal(2, c.getIntAluLatency(), "intAluLatency");
        equal(2, c.getBranchLatency(), "branchLatency");
        equal(4, c.getLoadLatency(), "loadLatency");
        equal(5, c.getStoreLatency(), "storeLatency");
        equal(1, c.getFpAddStations(), "fpAddStations");
        equal(4, c.getFpMulDivStations(), "fpMulDivStations");
        equal(5, c.getIntegerStations(), "integerStations");
        equal(6, c.getLoadBuffers(), "loadBuffers");
        equal(7, c.getStoreBuffers(), "storeBuffers");
        equal(128, c.getCacheSize(), "cacheSize");
        equal(32, c.getBlockSize(), "blockSize");
        equal(2, c.getCacheHitLatency(), "cacheHitLatency");
        equal(20, c.getCacheMissPenalty(), "cacheMissPenalty");
        equal(2048, c.getMemorySize(), "memorySize");
    }

    static void notANumberIsReportedByName() {
        ConfigModel.Result r = buildWith("cacheSize", "abc");
        check(!r.isValid(), "text instead of a number must be rejected");
        check(r.getConfig() == null, "no config when invalid");
        check(r.getErrors().get(0).contains("Cache size"), "message names the field: " + r.getErrors());
        check(r.getErrors().get(0).contains("abc"), "message quotes the bad text: " + r.getErrors());
        check(!buildWith("loadBuffers", "").isValid(), "an empty box is rejected");
        check(!buildWith("loadBuffers", "2.5").isValid(), "a decimal is rejected for a whole-number field");
    }

    static void allProblemsAreReportedTogether() {
        Map<String, String> values = ConfigModel.defaultValues();
        values.put("fpAddLatency", "x");
        values.put("storeBuffers", "y");
        String[] fps = new String[32];
        fps[3] = "z";
        ConfigModel.Result r = build(values, new String[32], fps);
        equal(3, r.getErrors().size(), "three separate problems: " + r.getErrors());
    }

    static void m5ValidationRulesAreApplied() {
        check(!buildWith("blockSize", "12").isValid(), "block size must be a power of 2");
        check(!buildWith("cacheSize", "8").isValid(), "block larger than cache is rejected");
        check(!buildWith("fpDivLatency", "0").isValid(), "zero latency is rejected");
        check(!buildWith("integerStations", "-1").isValid(), "negative station count is rejected");
    }

    static void registersAreParsed() {
        String[] ints = new String[32];
        String[] fps = new String[32];
        ints[1] = "16";
        ints[2] = " 0x20 ";
        ints[3] = "-5";
        fps[0] = "1.5";
        fps[4] = "2.25";
        ConfigModel.Result r = build(ConfigModel.defaultValues(), ints, fps);
        check(r.isValid(), "should be valid, got " + r.getErrors());
        equal(16L, r.getConfig().getIntRegister(1), "R1");
        equal(32L, r.getConfig().getIntRegister(2), "R2 from hex");
        equal(-5L, r.getConfig().getIntRegister(3), "R3 negative");
        equal(1.5, r.getConfig().getFpRegister(0), "F0");
        equal(2.25, r.getConfig().getFpRegister(4), "F4");
    }

    static void r0MustStayZero() {
        String[] ints = new String[32];
        ints[0] = "5";
        ConfigModel.Result r = build(ConfigModel.defaultValues(), ints, new String[32]);
        check(!r.isValid(), "R0 = 5 must be rejected");
        check(r.getErrors().get(0).contains("R0"), "message mentions R0: " + r.getErrors());
    }

    static void blankRegistersMeanZero() {
        ConfigModel.Result r = build(ConfigModel.defaultValues(), null, null);
        check(r.isValid(), "no register text at all is fine");
        equal(0L, r.getConfig().getIntRegister(7), "R7");
        equal(0.0, r.getConfig().getFpRegister(7), "F7");
    }
}
