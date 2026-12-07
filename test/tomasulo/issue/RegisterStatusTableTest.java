package tomasulo.issue;

import java.util.List;

/** Plain-Java tests for RegisterStatusTable. Run main; it throws on the first failure. */
public class RegisterStatusTableTest {
    public static void main(String[] args) {
        setAndGetIntAndFpRegisters();
        r0IsNeverRenamed();
        wawPreservesNewerProducerOnClear();
        restoreFromCheckpointReplacesState();
        snapshotArraysUseEmptyStrings();
        rejectsInvalidRegisterNames();
        System.out.println("All RegisterStatusTable tests passed.");
    }

    static void setAndGetIntAndFpRegisters() {
        RegisterStatusTable table = new RegisterStatusTable();
        table.setStatus("F0", "Load1");
        table.setStatus("R1", "Int1");
        check("Load1".equals(table.getStatus("F0")), "F0 should map to Load1");
        check("Int1".equals(table.getStatus("R1")), "R1 should map to Int1");
        check(table.getStatus("F2") == null, "unmapped register should be null");
    }

    static void r0IsNeverRenamed() {
        RegisterStatusTable table = new RegisterStatusTable();
        table.setStatus("R0", "Int1");
        check(table.getStatus("R0") == null, "R0 must remain null (hardwired zero)");
        check(table.getIntStatus(0) == null, "getIntStatus(0) must remain null");
    }

    static void wawPreservesNewerProducerOnClear() {
        RegisterStatusTable table = new RegisterStatusTable();
        table.setStatus("F0", "Mul1");
        table.setStatus("F0", "Add2"); // WAW: newer producer overwrites F0

        List<String> clearedByOld = table.clearByTag("Mul1");
        check(clearedByOld.isEmpty(), "older producer Mul1 must not clear F0");
        check("Add2".equals(table.getStatus("F0")), "F0 must still point to newer producer Add2");

        List<String> clearedByNew = table.clearByTag("Add2");
        check(clearedByNew.size() == 1 && "F0".equals(clearedByNew.get(0)),
                "newer producer Add2 should clear F0");
        check(table.getStatus("F0") == null, "F0 should be ready after Add2 clears it");
    }

    static void restoreFromCheckpointReplacesState() {
        RegisterStatusTable live = new RegisterStatusTable();
        live.setStatus("F0", "Load1");
        RegisterStatusTable checkpoint = live.copy();

        live.setStatus("F0", "Add2");
        live.setStatus("F6", "Mul1");

        live.restoreFrom(checkpoint);
        check("Load1".equals(live.getStatus("F0")), "F0 should be restored to Load1");
        check(live.getStatus("F6") == null, "speculative F6 mapping should be cleared on restore");
    }

    static void snapshotArraysUseEmptyStrings() {
        RegisterStatusTable table = new RegisterStatusTable();
        table.setStatus("R3", "Int1");
        table.setStatus("F4", "Add1");
        String[] intArr = table.toIntStatusArray();
        String[] fpArr = table.toFpStatusArray();
        check(intArr.length == 32 && fpArr.length == 32, "snapshot arrays must have 32 entries");
        check("".equals(intArr[0]) && "Int1".equals(intArr[3]), "int snapshot array mismatch");
        check("".equals(fpArr[0]) && "Add1".equals(fpArr[4]), "fp snapshot array mismatch");
    }

    static void rejectsInvalidRegisterNames() {
        RegisterStatusTable table = new RegisterStatusTable();
        for (String bad : new String[] {null, "", "X1", "R32", "F-1", "Rabc"}) {
            boolean threw = false;
            try {
                table.getStatus(bad);
            } catch (IllegalArgumentException expected) {
                threw = true;
            }
            check(threw, "invalid register name should throw: " + bad);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
