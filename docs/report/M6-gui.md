# M6: GUI

The GUI is a Java Swing window with two tabs. The Setup tab collects every input the project description lists. The Simulation tab shows the machine one cycle at a time. A control bar above the tabs stays visible on both. Swing ships with the JDK, so the program needs no libraries beyond Java 8.

## 1. Screen layout and how to run a simulation

![Setup tab](img/m6-setup.png)

The Setup tab has three parts. On the left is the program: type MIPS assembly, press "Open file..." to load a text file, or press "PDF example" for the loop from the project description. In the middle are the latencies for each instruction type, the number of entries in each station group and buffer, the cache size, block size, hit latency and miss penalty, and the memory size. On the right are two tables of register values, one for R0 to R31 and one for F0 to F31. Double-click a value to change it. R0 is fixed at 0. "Restore defaults" resets every number.

To run a simulation:

1. Enter or load a program and adjust any settings.
2. Pick a mode in the control bar: Tomasulo (out of order) or Regular pipeline (in order).
3. Press Start. If an input is wrong, a dialog lists every problem at once (for example "Block size must be a power of 2") and the window stays on the Setup tab. Otherwise the Simulation tab opens at cycle 0.
4. Press "Next cycle" to run one cycle. "Previous cycle" goes back one. "Run to end" runs until the program finishes, and stops with a warning after 10,000 cycles in case a loop never ends. "Reset" returns to cycle 0 of the same program. Ctrl+Right and Ctrl+Left do the same as Next and Previous.
5. Changing the mode while a program is loaded restarts it from cycle 0 in the new mode, so the two timing tables can be compared directly.

![Simulation tab, cycle 14 of the PDF example](img/m6-simulation-cycle-14.png)

The Simulation tab shows the state at the end of the current cycle:

- The timing table has one row per instruction and loop iteration, with its issue, execution start, execution end and write-result cycles. A cell stays empty until that event has happened.
- In Regular Pipeline mode, the Pipeline stages tab shows a cycle-by-cycle grid. IS marks issue, EX execution, WB write-back, and yellow ST cells mark stalls. The Issue slot row shows cycles where issue was blocked. Use Earlier cycles and Later cycles to inspect the recorded trace, or Timing summary to see each instruction's milestone cycles.
- One table per station group or buffer (FP add/sub, FP mul/div, integer, load, store) shows Tag, Busy, Op, Vj, Vk, Qj, Qk, A and the execution cycles left. Busy rows are shaded.
- The two register tables show each value and its Qi, the tag of the station that will produce the next value. Rows that are waiting on a station are shaded.
- The data cache table shows each line's block number, address range and last-used cycle, with hit and miss counts under it.
- In both Tomasulo and Regular Pipeline mode, the Memory tab sits next to Cache. Each row shows a byte address, up to eight bytes in hexadecimal, and the double represented by a complete eight-byte row. The view reads the selected cycle's snapshot. Yellow shading marks rows whose bytes differ from the last displayed cycle.
- The instruction queue lists the instructions that have not issued yet, next one first.
- The bus line shows the tag and value on the common data bus this cycle, and any result that lost the arbitration.
- The "This cycle" box lists what happened in words, such as an issue stall or a load waiting for an older store to the same address.

## 2. Code structure

| Package | What it holds |
|---|---|
| `tomasulo.api` | The contract between the GUI and the simulator core: `SimulationEngine`, `SimulationSnapshot`, `SimMode`, `SimulationException`. |
| `tomasulo.gui` | `MainWindow`, `SetupPanel`, and `SimulationPanel` build the window. `MemoryTableModel` formats memory rows and identifies changed bytes. `ConfigModel`, `SnapshotViews`, and `SimulationController` handle input, display data, and cycle history. |

The GUI is built around one rule: it only talks to `SimulationEngine`. It loads a program, asks for one cycle at a time, and draws the `SimulationSnapshot` it gets back. It never looks inside the engine.

`SimulationController` implements Previous. The engine only moves forward, so the controller keeps every snapshot it has received. Going back moves an index through that list. Going forward again replays saved snapshots before asking the engine for a new cycle. This is why M3's snapshot must be a complete, independent copy of the state.

`ConfigModel` reads the text from the Setup tab, reports every unparsable value, and then calls `SimConfig.validate()` from M5 for the rules M5 owns. `SnapshotViews` decides what text each table shows. Both have unit tests because neither needs a window.

`TomasuloApp` starts the window with M3's `TomasuloEngine`, wrapped in M1's `ModeEngine`, which sends regular pipeline mode to M1's engine. To run another engine without editing the GUI, start it with `-Dtomasulo.engine=<class name>`. The class needs a public constructor with no arguments.

## 3. Contract for M3

M3 owns the snapshot format. M6 proposed `tomasulo.api` before M3's engine existed, so the GUI could be built against fake snapshots. M3's `TomasuloEngine` implements it without changes.

`SimulationEngine` has four methods: `load(config, programText, mode)`, `snapshot()`, `step()` and `isFinished()`. `load` throws `SimulationException` with a readable message if the program is invalid.

A `SimulationSnapshot` is the full state at the end of one cycle:

- the cycle number, the mode and a finished flag
- timing rows (instruction text, iteration, and the four cycle numbers, null if not yet happened)
- station groups, each a list of rows with the fields above
- the instruction queue as text
- 32 integer and 32 FP register values, with the 32 + 32 register-status tags
- the bus broadcast (tag, value, instruction) and the tags that waited for the bus
- a copy of the cache from `Cache.copy()`
- a copy of memory, exposed through `getMemory()` (both modes)
- event sentences for this cycle

The GUI formats snapshot data for display. The simulation engine computes instruction results. A snapshot must not share mutable objects with the engine, because the controller keeps all of them.

## 4. Timing conventions

The expected cycle numbers in section 5 follow M3's engine (see M3's section for the details):

- An instruction issues in cycle c and starts executing in cycle c+1 at the earliest.
- It writes its result in the cycle after its last execution cycle at the earliest. A dependent instruction starts executing the cycle after the broadcast.
- When two results are ready together, the oldest goes on the bus and the other waits a cycle.
- A load or store takes its load/store latency (the address calculation, 0 by default) plus the cycles `Cache.access` returns: the hit latency, plus the miss penalty for each missing block. At most two loads or stores execute at once in Tomasulo mode; ready ones start oldest first.
- Stores and branches never write back, so their write column stays empty.
- Branches are predicted. Instructions issued on a wrong guess are flushed and leave the timing table.

## 5. Test cases

M6 has three test programs. The expected results below were worked out by hand before the programs were run, using the conventions in section 4. `M6ProgramsTest` checks them automatically, and `m6_register_preload.expected` and `m6_custom_configuration.expected` (the second configuration) are also run by the shared test runner. The GUI tests (`MainWindowTest`) drive the real window: they type values into the setup screen, press Start, Next, Previous and Run to end, and read the result.

| Program | What it checks | Expected result |
|---|---|---|
| `tests/m6_step_through_pdf_example.txt` | Next and Previous show matching state through the PDF example. | Four iterations, 26 timing rows, R1 = 32 at the end. First rows (issue, execution start, execution end, write): `ADDI R1` 1, 2, 2, 3; `ADDI R2` 2, 3, 3, 4; first `L.D` 3, 4, 14, 15. Stepping back from the last cycle to cycle 0 and forward again shows the same snapshot at every cycle. The timing table loses a row only when a wrong branch guess flushes an instruction (once, at the loop exit). |
| `tests/m6_custom_configuration.txt` | Every input changes what the simulator shows. | See the two columns below. |
| `tests/m6_register_preload.txt` | Values from the Setup tab appear in the register tables and are used. | With R1 = 16, F0 = 1.5, F2 = 2.25: R2 = 24, R3 = 12, F4 = 3.75, F6 = 3.375, F8 = 3.0 (address 16 holds 3.0 from the initial data), R1 unchanged. The register tables show the preloaded values at cycle 0. |

`m6_custom_configuration.txt` is run twice. Configuration A is the defaults. Configuration B sets FP add latency 4, FP multiply latency 6, load and store latency 1 (one address-calculation cycle before each cache access), cache size 32, block size 8, hit latency 2, miss penalty 4 and one FP add station.

| Instruction | A: issue / start / end / write | B: issue / start / end / write |
|---|---|---|
| `L.D F0, 0(R1)` | 1 / 2 / 12 / 13 | 1 / 2 / 8 / 9 |
| `L.D F2, 8(R1)` | 2 / 3 / 3 / 4 | 2 / 3 / 9 / 10 |
| `ADD.D F4, F0, F2` | 3 / 14 / 15 / 16 | 3 / 11 / 14 / 15 |
| `ADD.D F6, F4, F2` | 4 / 17 / 18 / 19 | 15 / 16 / 19 / 20 |
| `MUL.D F8, F6, F0` | 5 / 20 / 29 / 30 | 16 / 21 / 26 / 27 |
| `S.D F8, 16(R1)` | 6 / 31 / 41 / - | 17 / 28 / 34 / - |

In A the second load hits because it falls in the block the first load fetched. In B the 8-byte blocks make all three accesses miss (3 misses, 0 hits), so each load or store takes 1 + 2 + 4 = 7 cycles. With one FP add station in B, the second add cannot issue until the first one frees the station in cycle 15, and the instructions behind it issue late with it.

For the Memory view check, start Regular Pipeline mode with `S.D F2, 16(R0)` and preload `F2 = 7.5`. At cycle 0 the tab shows ten preset doubles at byte addresses 0 through 72. Address 16 starts at `3.0`. At cycle 12 the store changes it to `7.5`, and the row is shaded. Previous cycle restores `3.0`.

![Regular Pipeline Memory tab at cycle 12 showing 7.5 at byte address 16](img/m6-regular-memory.png)

The unit tests (`ConfigModelTest`, `SimulationControllerTest`, `SnapshotViewsTest`) cover the parsing and validation of every field, Next, Previous, Run to end, Reset and the mode switch, and the text of every table. They run against the same engine the window uses.

## 6. How to run

Install a JDK (8 or newer; the script compiles for Java 8 whatever version you have). From the project root, in PowerShell:

```
.\scripts\build-and-test.ps1                         build and run every test
.\scripts\build-and-test.ps1 -App                    build and open the simulator
.\scripts\build-and-test.ps1 -Screenshots            save the report screenshots to docs/report/img
.\scripts\build-and-test.ps1 -Jdk "C:\path\to\jdk"   use that JDK instead of JAVA_HOME or the PATH
```

The script compiles everything under `src/` and `test/` into `out/classes`. Without the script, start the window with `java -cp out/classes tomasulo.gui.TomasuloApp`.

To load a code file, press "Open file..." on the Setup tab and pick a `.txt` file such as one from `tests/`. The text appears in the program box and can be edited before pressing Start.
