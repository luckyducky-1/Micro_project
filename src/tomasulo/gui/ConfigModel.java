package tomasulo.gui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;

import tomasulo.memory.SimConfig;

public final class ConfigModel {
    public static final class Field {
        public final String key;
        public final String label;
        public final String group;
        private final Function<SimConfig, Integer> getter;
        private final BiConsumer<SimConfig, Integer> setter;

        Field(String key, String label, String group, Function<SimConfig, Integer> getter,
              BiConsumer<SimConfig, Integer> setter) {
            this.key = key;
            this.label = label;
            this.group = group;
            this.getter = getter;
            this.setter = setter;
        }
    }

    public static final String LATENCIES = "Latencies (cycles)";
    public static final String STATIONS = "Stations and buffers (entries)";
    public static final String CACHE = "Cache and memory";

    public static final List<Field> FIELDS = Collections.unmodifiableList(Arrays.asList(
        new Field("fpAddLatency", "FP add/sub", LATENCIES, SimConfig::getFpAddLatency, SimConfig::setFpAddLatency),
        new Field("fpMulLatency", "FP multiply", LATENCIES, SimConfig::getFpMulLatency, SimConfig::setFpMulLatency),
        new Field("fpDivLatency", "FP divide", LATENCIES, SimConfig::getFpDivLatency, SimConfig::setFpDivLatency),
        new Field("intAluLatency", "Integer ADDI/SUBI", LATENCIES, SimConfig::getIntAluLatency, SimConfig::setIntAluLatency),
        new Field("branchLatency", "Branch", LATENCIES, SimConfig::getBranchLatency, SimConfig::setBranchLatency),
        new Field("loadLatency", "Load (address calc.)", LATENCIES, SimConfig::getLoadLatency, SimConfig::setLoadLatency),
        new Field("storeLatency", "Store (address calc.)", LATENCIES, SimConfig::getStoreLatency, SimConfig::setStoreLatency),

        new Field("fpAddStations", "FP add/sub stations", STATIONS, SimConfig::getFpAddStations, SimConfig::setFpAddStations),
        new Field("fpMulDivStations", "FP mul/div stations", STATIONS, SimConfig::getFpMulDivStations, SimConfig::setFpMulDivStations),
        new Field("integerStations", "Integer stations", STATIONS, SimConfig::getIntegerStations, SimConfig::setIntegerStations),
        new Field("loadBuffers", "Load buffers", STATIONS, SimConfig::getLoadBuffers, SimConfig::setLoadBuffers),
        new Field("storeBuffers", "Store buffers", STATIONS, SimConfig::getStoreBuffers, SimConfig::setStoreBuffers),

        new Field("cacheSize", "Cache size (bytes)", CACHE, SimConfig::getCacheSize, SimConfig::setCacheSize),
        new Field("blockSize", "Block size (bytes)", CACHE, SimConfig::getBlockSize, SimConfig::setBlockSize),
        new Field("cacheHitLatency", "Cache hit latency", CACHE, SimConfig::getCacheHitLatency, SimConfig::setCacheHitLatency),
        new Field("cacheMissPenalty", "Cache miss penalty", CACHE, SimConfig::getCacheMissPenalty, SimConfig::setCacheMissPenalty),
        new Field("memorySize", "Memory size (bytes)", CACHE, SimConfig::getMemorySize, SimConfig::setMemorySize)
    ));

    public static final class Result {
        private final SimConfig config;
        private final List<String> errors;

        Result(SimConfig config, List<String> errors) {
            this.config = config;
            this.errors = Collections.unmodifiableList(errors);
        }

        public boolean isValid() { return errors.isEmpty(); }

        public SimConfig getConfig() { return errors.isEmpty() ? config : null; }
        public List<String> getErrors() { return errors; }
    }

    private ConfigModel() {
    }

    public static Map<String, String> defaultValues() {
        SimConfig defaults = new SimConfig();
        Map<String, String> values = new LinkedHashMap<>();
        for (Field f : FIELDS) {
            values.put(f.key, String.valueOf(f.getter.apply(defaults)));
        }
        return values;
    }

    public static Map<String, String> valuesOf(SimConfig config) {
        Map<String, String> values = new LinkedHashMap<>();
        for (Field f : FIELDS) {
            values.put(f.key, String.valueOf(f.getter.apply(config)));
        }
        return values;
    }

    public static Result build(Map<String, String> values, String[] intRegs, String[] fpRegs) {
        SimConfig config = new SimConfig();
        List<String> errors = new ArrayList<>();

        for (Field f : FIELDS) {
            String text = values.get(f.key);
            try {
                f.setter.accept(config, Integer.parseInt(text == null ? "" : text.trim()));
            } catch (NumberFormatException ex) {
                errors.add(f.label + " must be a whole number (got '" + (text == null ? "" : text.trim()) + "').");
            }
        }
        for (int i = 0; i < SimConfig.REGISTER_COUNT; i++) {
            String text = textAt(intRegs, i);
            try {
                config.setIntRegister(i, text.isEmpty() ? 0L : Long.decode(text));
            } catch (NumberFormatException ex) {
                errors.add("R" + i + " must be a whole number (got '" + text + "').");
            }
            text = textAt(fpRegs, i);
            try {
                config.setFpRegister(i, text.isEmpty() ? 0.0 : Double.parseDouble(text));
            } catch (NumberFormatException ex) {
                errors.add("F" + i + " must be a number (got '" + text + "').");
            }
        }
        if (errors.isEmpty()) {
            errors.addAll(config.validate());
        }
        return new Result(config, errors);
    }

    private static String textAt(String[] texts, int i) {
        return texts == null || i >= texts.length || texts[i] == null ? "" : texts[i].trim();
    }
}
