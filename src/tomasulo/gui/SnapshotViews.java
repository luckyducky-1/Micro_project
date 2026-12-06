package tomasulo.gui;

import java.util.List;

import tomasulo.api.SimulationSnapshot;
import tomasulo.api.SimulationSnapshot.CdbBroadcast;
import tomasulo.api.SimulationSnapshot.StationGroupView;
import tomasulo.api.SimulationSnapshot.StationRow;
import tomasulo.api.SimulationSnapshot.TimingRow;
import tomasulo.memory.Cache;
import tomasulo.memory.CacheLine;

/**
 * Turns a snapshot into the rows and headers of each table on the simulation screen.
 *
 * <p>All the "what does the user see" decisions are here, as plain arrays of text, so they can be tested without
 * opening a window. The Swing panels only copy these rows into table models.
 */
public final class SnapshotViews {
    public static final String[] TIMING_HEADERS = {"#", "Instruction", "Iter", "Issue", "Exec start", "Exec end", "Write result"};
    public static final String[] STATION_HEADERS = {"Tag", "Busy", "Op", "Vj", "Vk", "Qj", "Qk", "A", "Left"};
    public static final String[] REGISTER_HEADERS = {"Reg", "Value", "Qi"};
    public static final String[] CACHE_HEADERS = {"Line", "Valid", "Block", "Addresses", "Last used"};
    public static final int STATION_BUSY_COLUMN = 1;
    public static final String YES = "yes";
    public static final String NO = "no";

    private SnapshotViews() {
    }

    public static Object[][] timingRows(SimulationSnapshot s) {
        List<TimingRow> rows = s.getTiming();
        Object[][] out = new Object[rows.size()][];
        for (int i = 0; i < out.length; i++) {
            TimingRow r = rows.get(i);
            out[i] = new Object[] {i + 1, r.getInstruction(), r.getIteration(), cell(r.getIssue()),
                cell(r.getExecStart()), cell(r.getExecEnd()), cell(r.getWriteBack())};
        }
        return out;
    }

    public static Object[][] stationRows(StationGroupView group) {
        List<StationRow> rows = group.getRows();
        Object[][] out = new Object[rows.size()][];
        for (int i = 0; i < out.length; i++) {
            StationRow r = rows.get(i);
            out[i] = new Object[] {r.getTag(), r.isBusy() ? YES : NO, r.getOp(), r.getVj(), r.getVk(),
                r.getQj(), r.getQk(), r.getAddress(), cell(r.getCyclesLeft())};
        }
        return out;
    }

    public static Object[][] intRegisterRows(SimulationSnapshot s) {
        Object[][] out = new Object[SimulationSnapshot.REGISTER_COUNT][];
        for (int i = 0; i < out.length; i++) {
            out[i] = new Object[] {"R" + i, String.valueOf(s.getIntRegister(i)), s.getIntStatus(i)};
        }
        return out;
    }

    public static Object[][] fpRegisterRows(SimulationSnapshot s) {
        Object[][] out = new Object[SimulationSnapshot.REGISTER_COUNT][];
        for (int i = 0; i < out.length; i++) {
            out[i] = new Object[] {"F" + i, String.valueOf(s.getFpRegister(i)), s.getFpStatus(i)};
        }
        return out;
    }

    /** One row per cache line, in line order. Empty if the engine gave no cache. */
    public static Object[][] cacheRows(SimulationSnapshot s) {
        Cache cache = s.getCache();
        if (cache == null) {
            return new Object[0][];
        }
        List<CacheLine> lines = cache.getLines();
        Object[][] out = new Object[lines.size()][];
        for (int i = 0; i < out.length; i++) {
            CacheLine line = lines.get(i);
            if (line.isValid()) {
                out[i] = new Object[] {i, YES, line.getBlockNumber(),
                    line.getFirstAddress() + " - " + line.getLastAddress(), line.getLastUsedCycle()};
            } else {
                out[i] = new Object[] {i, NO, "", "", ""};
            }
        }
        return out;
    }

    public static String cacheSummary(SimulationSnapshot s) {
        Cache cache = s.getCache();
        if (cache == null) {
            return "No cache";
        }
        int hits = cache.getHits();
        int misses = cache.getMisses();
        int total = hits + misses;
        String rate = total == 0 ? "-" : Math.round(100.0 * hits / total) + "%";
        return "Hits: " + hits + "   Misses: " + misses + "   Hit rate: " + rate;
    }

    /** The instruction queue, next instruction first. */
    public static String[] queueLines(SimulationSnapshot s) {
        List<String> queue = s.getQueue();
        String[] out = new String[queue.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = queue.get(i);
        }
        return out;
    }

    /** What is on the common data bus this cycle, including results that lost the arbitration. */
    public static String cdbText(SimulationSnapshot s) {
        CdbBroadcast cdb = s.getCdb();
        StringBuilder sb = new StringBuilder();
        if (cdb == null) {
            sb.append("Bus idle");
        } else {
            sb.append(cdb.getTag()).append(" = ").append(cdb.getValue()).append("   (").append(cdb.getInstruction()).append(")");
        }
        if (!s.getCdbWaiting().isEmpty()) {
            sb.append("   waiting: ").append(String.join(", ", s.getCdbWaiting()));
        }
        return sb.toString();
    }

    public static String statusLine(SimulationSnapshot s) {
        return "Cycle " + s.getCycle() + "   |   " + s.getMode().label() + (s.isFinished() ? "   |   finished" : "");
    }

    public static String eventsText(SimulationSnapshot s) {
        return s.getEvents().isEmpty() ? "" : String.join("\n", s.getEvents());
    }

    /** Cycle numbers that have not happened yet show as an empty cell. */
    private static Object cell(Integer value) {
        return value == null ? "" : value;
    }
}
