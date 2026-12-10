# CSEN 702 — Tomasulo Simulator: Team Report

> **Editor notes (delete this block before submission)**
>
> Each member writes their section as `docs/report/Mx-<topic>.md`. Send it to M5 by **Dec 7**. M5 merges everything into this file by **Dec 9**.
>
> Before submitting, check that:
> - [ ] All six module sections are merged under section 3, in one style.
> - [ ] The four explanations the PDF asks for are present: cache addressing (M5), CDB conflicts when two instructions finish in the same cycle (M3), branch misprediction and flush approach (M2), address clashes (M4).
> - [ ] Terms are spelled the same everywhere: "reservation station", "load buffer", "store buffer", "CDB", "regular pipeline".
> - [ ] Every test program in `tests/` is listed in section 4 with its expected result.
> - [ ] The zip `TeamXX` contains this report, the source code, and a text file with names, IDs and tutorial numbers.

## 1. Introduction

The simulator runs MIPS assembly cycle by cycle in two modes. Tomasulo mode schedules ready instructions out of order, while Regular Pipeline mode executes instructions in order. The user can load a text file and configure instruction latencies, reservation station and buffer sizes, data cache size, block size, hit latency, miss penalty, memory size, and initial register values.

## 2. Overall approach

The parser converts the assembly program into instructions with typed operands. The selected engine uses those instructions and the configured latencies and capacities to advance one cycle at a time. In Tomasulo mode, issue assigns instructions to stations or buffers, execution starts when operands and resources are ready, and write-result broadcasts completed register values on the common data bus. Loads and stores use byte-addressable memory and the data cache. Each cycle produces a snapshot for the GUI, which keeps earlier snapshots for backward stepping.

## 3. Modules

### 3.1 Parser and regular pipeline (M1)

### 3.2 Branch prediction and flush (M2)

### 3.3 Execution, write-back and cycle engine; CDB conflicts (M3)

### 3.4 Reservation stations, load/store buffers and address clashes (M4)

### 3.5 Memory hierarchy (M5)

*Merge from `M5-memory-hierarchy.md`.*

### 3.6 GUI (M6)

The GUI is a Java Swing window with two tabs. The Setup tab collects every input the project description lists. The Simulation tab shows the machine one cycle at a time. A control bar above the tabs stays visible on both. Swing ships with the JDK, so the program needs no libraries beyond Java 8.

#### 1. Screen layout and how to run a simulation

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
- In Regular Pipeline mode, the Memory tab sits next to Cache. Each row shows a byte address, up to eight bytes in hexadecimal, and the double represented by a complete eight-byte row. The view reads the selected cycle's snapshot. Yellow shading marks rows whose bytes differ from the last displayed cycle.
- The instruction queue lists the instructions that have not issued yet, next one first.
- The bus line shows the tag and value on the common data bus this cycle, and any result that lost the arbitration.
- The "This cycle" box lists what happened in words, such as an issue stall or a load waiting for an older store to the same address.

#### 2. Code structure

| Package | What it holds |
|---|---|
| `tomasulo.api` | The contract between the GUI and the simulator core: `SimulationEngine`, `SimulationSnapshot`, `SimMode`, `SimulationException`. |
| `tomasulo.gui` | `MainWindow`, `SetupPanel`, and `SimulationPanel` build the window. `MemoryTableModel` formats memory rows and identifies changed bytes. `ConfigModel`, `SnapshotViews`, and `SimulationController` handle input, display data, and cycle history. |

The GUI is built around one rule: it only talks to `SimulationEngine`. It loads a program, asks for one cycle at a time, and draws the `SimulationSnapshot` it gets back. It never looks inside the engine.

`SimulationController` implements Previous. The engine only moves forward, so the controller keeps every snapshot it has received. Going back moves an index through that list. Going forward again replays saved snapshots before asking the engine for a new cycle. This is why M3's snapshot must be a complete, independent copy of the state.

`ConfigModel` reads the text from the Setup tab, reports every unparsable value, and then calls `SimConfig.validate()` from M5 for the rules M5 owns. `SnapshotViews` decides what text each table shows. Both have unit tests because neither needs a window.

`TomasuloApp` starts the window with M3's `TomasuloEngine`, wrapped in M1's `ModeEngine`, which sends regular pipeline mode to M1's engine. To run another engine without editing the GUI, start it with `-Dtomasulo.engine=<class name>`. The class needs a public constructor with no arguments.

#### 3. Contract for M3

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
- a copy of regular-pipeline memory, exposed through `getMemory()`
- event sentences for this cycle

The GUI formats snapshot data for display. The simulation engine computes instruction results. A snapshot must not share mutable objects with the engine, because the controller keeps all of them.

#### 4. Timing conventions

The expected cycle numbers in section 5 follow M3's engine (see M3's section for the details):

- An instruction issues in cycle c and starts executing in cycle c+1 at the earliest.
- It writes its result in the cycle after its last execution cycle at the earliest. A dependent instruction starts executing the cycle after the broadcast.
- When two results are ready together, the oldest goes on the bus and the other waits a cycle.
- A load or store takes the cycles `Cache.access` returns: the hit latency, plus the miss penalty for each missing block. The load and store latency settings do not change this.
- Stores and branches never write back, so their write column stays empty.
- Branches are predicted. Instructions issued on a wrong guess are flushed and leave the timing table.

#### 5. Test cases

M6 has three test programs. The expected results below were worked out by hand before the programs were run, using the conventions in section 4. `M6ProgramsTest` checks them automatically, and `m6_register_preload.expected` and `m6_custom_configuration.expected` (the second configuration) are also run by the shared test runner. The GUI tests (`MainWindowTest`) drive the real window: they type values into the setup screen, press Start, Next, Previous and Run to end, and read the result.

| Program | What it checks | Expected result |
|---|---|---|
| `tests/m6_step_through_pdf_example.txt` | Next and Previous show matching state through the PDF example. | Four iterations, 26 timing rows, R1 = 32 at the end. First rows (issue, execution start, execution end, write): `ADDI R1` 1, 2, 2, 3; `ADDI R2` 2, 3, 3, 4; first `L.D` 3, 4, 14, 15. Stepping back from the last cycle to cycle 0 and forward again shows the same snapshot at every cycle. The timing table loses a row only when a wrong branch guess flushes an instruction (once, at the loop exit). |
| `tests/m6_custom_configuration.txt` | Every input changes what the simulator shows. | See the two columns below. |
| `tests/m6_register_preload.txt` | Values from the Setup tab appear in the register tables and are used. | With R1 = 16, F0 = 1.5, F2 = 2.25: R2 = 24, R3 = 12, F4 = 3.75, F6 = 3.375, F8 = 0.0 (address 16 holds zero), R1 unchanged. The register tables show the preloaded values at cycle 0. |

`m6_custom_configuration.txt` is run twice. Configuration A is the defaults. Configuration B sets FP add latency 4, FP multiply latency 6, load and store latency 1 (which does not change the timing, see section 4), cache size 32, block size 8, hit latency 2, miss penalty 4 and one FP add station.

| Instruction | A: issue / start / end / write | B: issue / start / end / write |
|---|---|---|
| `L.D F0, 0(R1)` | 1 / 2 / 12 / 13 | 1 / 2 / 7 / 8 |
| `L.D F2, 8(R1)` | 2 / 3 / 3 / 4 | 2 / 3 / 8 / 9 |
| `ADD.D F4, F0, F2` | 3 / 14 / 15 / 16 | 3 / 10 / 13 / 14 |
| `ADD.D F6, F4, F2` | 4 / 17 / 18 / 19 | 14 / 15 / 18 / 19 |
| `MUL.D F8, F6, F0` | 5 / 20 / 29 / 30 | 15 / 20 / 25 / 26 |
| `S.D F8, 16(R1)` | 6 / 31 / 41 / - | 16 / 27 / 32 / - |

In A the second load hits because it falls in the block the first load fetched. In B the 8-byte blocks make all three accesses miss (3 misses, 0 hits). With one FP add station in B, the second add cannot issue until the first one frees the station in cycle 14, and the instructions behind it issue late with it.

For the Memory view check, start Regular Pipeline mode with `S.D F2, 16(R0)` and preload `F2 = 7.5`. At cycle 0 the tab shows ten preset doubles at byte addresses 0 through 72. Address 16 starts at `3.0`. At cycle 12 the store changes it to `7.5`, and the row is shaded. Previous cycle restores `3.0`.

![Regular Pipeline Memory tab at cycle 12 showing 7.5 at byte address 16](img/m6-regular-memory.png)

The unit tests (`ConfigModelTest`, `SimulationControllerTest`, `SnapshotViewsTest`) cover the parsing and validation of every field, Next, Previous, Run to end, Reset and the mode switch, and the text of every table. They run against the same engine the window uses.

How to build and start the window is in section 5 of the team report.

## 4. Test cases

| Program | Module | What it checks | Expected result |
|---|---|---|---|
| `tests/m2_raw_war_waw.txt` | M2 | RAW (`F0`), WAR (`F2`) and WAW (`F0`) hazards in one sequence | `SUB.D` (WAR) and second `ADD.D` (WAW) finish in cycles 6 and 7 without stalling on `MUL.D`; `ADD.D F6` (RAW) waits until cycle 13 after `MUL.D` writes back in 12; `F0 = 10.0`, `F2 = -1.0`, `F6 = 29.0` |
| `tests/m2_mispredicted_branch.txt` | M2 | 3-iteration loop with 2-bit predictor (starts `11`) and misprediction flush | Predicts iters 1–2 taken correctly, mispredicts iter 3 loop exit as taken (flushes speculative iter 4); finishes in cycle 15 with `R1 = 24`, `F4 = 3.0`, `F6 = 5.0` |
| `tests/m2_full_stations.txt` | M2 | Structural stall when all 3 FP add stations are busy (`FpAddLatency = 4`) | First three `ADD.D` issue in cycles 1–3; fourth stalls in cycles 4–5 and issues in cycle 6 when `Add1` frees; finishes in cycle 11 with `F0 = 3.0`, `F10 = 4.0`, `F12 = 5.0`, `F14 = 5.0` |
| `tests/m3_same_cycle_finish.txt` | M3 | Two instructions finish in the same cycle (twice) | The older one writes back first: write-backs in 4, 5, 7, 8 |
| `tests/m3_long_div_chain.txt` | M3 | Dependents of a 40-cycle `DIV.D` wait for it | `ADD.D` starts in 43, `MUL.D` in 46; the independent `SUB.D` is done by 7 |
| `tests/m3_integer_chain.txt` | M3 | `ADDI`/`SUBI` results feed later instructions and a branch | Loop runs twice; `R1 = 0`, `R2 = 10`, `R3 = 9`, ends in cycle 11 |
| `tests/m5_same_block.txt` | M5 | Two loads in one block | Miss, then hit |
| `tests/m5_block_boundary.txt` | M5 | One load across a block boundary | 2 misses, H + 2P cycles |
| `tests/m5_lru_eviction.txt` | M5 | LRU eviction in a 2-line cache | 4 misses, 1 hit |
| `m6_step_through_pdf_example.txt` | M6 | Next and Previous show matching state through the PDF example | 4 iterations, 26 timing rows, `R1 = 32`; stepping back to cycle 0 and forward again shows the same snapshot at every cycle |
| `m6_custom_configuration.txt` | M6 | Every setup input changes what the simulator shows | Run with the defaults and with a second configuration; per-instruction cycles in section 3.6 |
| `m6_register_preload.txt` | M6 | Register values from the Setup tab are shown and used | `R1 = 16`, `F0 = 1.5`, `F2 = 2.25` give `R2 = 24`, `R3 = 12`, `F4 = 3.75`, `F6 = 3.375` |
| `S.D F2, 16(R0)` (entered in Setup) | M6 | Regular Pipeline Memory tab and cycle history | With `F2 = 7.5`, address 16 changes from `3.0` to `7.5` at cycle 12. The row is shaded after the store. Previous cycle restores `3.0`. |

## 5. How to run

Install a JDK (8 or newer; the script compiles for Java 8 whatever version you have). From the project root, in PowerShell:

```
.\scripts\build-and-test.ps1                         build and run every test
.\scripts\build-and-test.ps1 -App                    build and open the simulator
.\scripts\build-and-test.ps1 -Screenshots            save the report screenshots to docs/report/img
.\scripts\build-and-test.ps1 -Jdk "C:\path\to\jdk"   use that JDK instead of JAVA_HOME or the PATH
```

The script compiles everything under `src/` and `test/` into `out/classes`. Without the script, start the window with `java -cp out/classes tomasulo.gui.TomasuloApp`.

To load a code file, press "Open file..." on the Setup tab and pick a `.txt` file such as one from `tests/`. The text appears in the program box and can be edited before pressing Start.
