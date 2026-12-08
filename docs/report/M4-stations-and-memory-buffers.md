# M4 — Reservation stations, load/store buffers and address clashes

This module provides the reservation stations and memory buffers used by the Tomasulo simulator. It finds free entries for instruction issue, checks when a memory instruction can proceed, and connects the load/store buffers to the cache and memory.

## 1. Station and buffer organization

The simulator creates five groups using the configured capacities: floating-point add/subtract, floating-point multiply/divide, integer, load and store. Each entry has a fixed tag, such as `Add1` or `Store1`, and a busy flag. The issue stage can use `findFreeStation()` to find an available entry. A full group returns `null`, so issue must wait for a slot to open.

A station stores the opcode, ready operand values in `Vj` and `Vk`, and producer tags for pending operands in `Qj` and `Qk`. Clearing a station makes it available and removes the old instruction state while retaining its tag. A load/store buffer also clears its address offset and issue order when it is reused.

## 2. Effective addresses and clash checks

The effective byte address is the base register value plus the instruction offset. The buffer can calculate it once the base value is available in `Vj` and its producer tag in `Qj` is cleared. For example, `L.D F4, 8(R1)` accesses byte address 40 when `R1 = 32`. A store also needs the value it will write in `Vk`.

`StationGroups.canStartMemoryAccess()` checks both buffer groups. Each memory instruction has an issue order, which distinguishes older instructions from younger ones even when a loop reissues the same instruction. The clash check applies these rules to busy older entries:

| Younger instruction | Older instructions that can block it |
|---|---|
| Load | A store with the same effective address or an address that is still unknown |
| Store | A load or store with the same effective address or an address that is still unknown |

Waiting on an unknown address preserves program order when the addresses could match. Once a relevant older instruction's address is known to be different, it stops blocking the younger access. This implementation compares effective addresses for equality.

## 3. Cache and memory integration

`startMemoryAccess()` checks that the full access fits in memory, then calls Member 5's cache once to obtain the access cost in cycles. Word and single-precision operations use 4 bytes. Long and double-precision operations use 8 bytes.

At completion, `completeMemoryAccess()` reads the value from memory for a load or writes the store's operand to memory. A load returns its value for the execution engine to publish. A store returns no register result. The execution engine controls the cycle countdown and calls the completion method after the cache access finishes.

## 4. Code structure

All four classes are in `src/tomasulo/stations`.

| Class | Responsibility |
|---|---|
| `ReservationStation` | Holds the busy flag, opcode, ready operands and pending producer tags |
| `StationGroup` | Creates a configurable number of entries and finds the first available one |
| `StationGroups` | Holds all five groups and checks for clashes across both memory buffer groups |
| `LoadStoreBuffer` | Calculates effective addresses, checks memory dependencies and handles cache timing and typed memory accesses |

## 5. Verification

The Java demos were run in Eclipse. After PR #2 merged, the station and memory packages were compiled together with `javac` from `main` at commit `355af73`, and both demos were rerun successfully.

- `StationGroup` verified that an older load blocks a younger store at the same address, a completed slot can be reused, and a younger load can proceed once an older store's unknown address resolves to a different address.
- `LoadStoreBuffer` verified that an older same-address store blocks a younger load until the store completes. In the cache demo, the cold store took 11 cycles. Memory at address 32 held 2.0 before completion and 5.0 afterward. A subsequent load hit in 1 cycle and returned 5.0.

To run the Member 4 demos, open Micro_project in Eclipse. In src → tomasulo.stations, right-click StationGroup.java and choose Run As → Java Application. Repeat for LoadStoreBuffer.java and check the results in the Console.

I verified three memory-ordering cases in the Tomasulo GUI launched from Eclipse. For the same-address store followed by a load, the store finished in cycle 12, the load started in cycle 13, and F4 received 5.0 in cycle 14. In the reverse case, the load read the old value of 0.0 before the store began in cycle 13. For accesses at addresses 32 and 48 with 16-byte cache blocks, the store ran in cycles 2–12 and the load ran in cycles 3–13, confirming that accesses to different blocks can overlap.

### MIPS test programs

For these cases, start with `R1 = 32`, `F2 = 5.0`, and double values 2.0 and 7.0 at addresses 32 and 40, respectively. The table records the expected results for the end-to-end simulator runs.

| Program | Expected result |
|---|---|
| `tests/load_after_store_same_address.txt` | The load waits for the older store at address 32 and reads 5.0 into `F4`. |
| `tests/store_after_load_same_address.txt` | The older load reads 2.0 into `F4` before the younger store changes address 32 to 5.0. |
| `tests/different_addresses.txt` | The store at address 32 does not cause an address-clash stall for the load at address 40. The load reads 7.0 into `F4`. |
