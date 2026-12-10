# CSEN 702 — Tomasulo Simulator: Team Report


## 1. Introduction

The simulator runs MIPS assembly cycle by cycle in two modes. Tomasulo mode schedules ready instructions out of order, while Regular Pipeline mode executes instructions in order. The user can load a text file and configure instruction latencies, reservation station and buffer sizes, data cache size, block size, hit latency, miss penalty, memory size, and initial register values.

## 2. Overall approach

The parser converts the assembly program into instructions with typed operands. The selected engine uses those instructions and the configured latencies and capacities to advance one cycle at a time. In Tomasulo mode, issue assigns instructions to stations or buffers, execution starts when operands and resources are ready, and write-result broadcasts completed register values on the common data bus. Loads and stores use byte-addressable memory and the data cache. Each cycle produces a snapshot for the GUI, which keeps earlier snapshots for backward stepping.

## 3. Modules

### 3.1 Parser and regular pipeline (M1)

This part turns the user's text file into instructions every other module can use, and adds the second mode of the simulator: a regular (in-order) pipeline that runs the same program with the same latencies and the same cache, so its results can be compared with Tomasulo.

#### 1. Parsing approach

`tomasulo.parser.ProgramParser` reads the file one line at a time. For each line it does the same four steps:

1. **Remove comments.** `//` and `;` start a comment that runs to the end of the line. A line whose first character is `#` is a comment too. A `#` anywhere else is an immediate (`#8`), so it is never treated as a comment.
2. **Read labels.** Zero or more `NAME:` at the start of the line, on their own line (`LOOP:`) or before an instruction. The label points at the next instruction. Label names are case sensitive; opcodes and registers are not.
3. **Read the opcode** and look it up in the ISA table. An unknown opcode is reported with a "did you mean" hint when one is a single typo away (`ADDD.D` → `ADD.D`).
4. **Read the operands** according to the opcode's format and build an `Instruction` (the class M2 and M3 already use).

Accepted forms: immediates with or without `#` (`#8`, `8`, `-4`, `0x10`; `010` is decimal ten), memory operands `offset(base)` with spaces allowed (`8( R1 )`), blank lines, any letter case.

**Errors.** The parser does not stop at the first mistake. It collects every problem, sorts them by line and throws one `ParseException` (a `SimulationException`, so the GUI shows it as it already does). Each message names the line, the operand and what was expected, for example:

```
Line 7: Operand 2 of ADD.D must be a floating-point register (F0-F31), but 'R1' is an integer register.
Line 11: Branch to unknown label 'LOOP' (defined labels: start).
```

Checked: unknown opcode, wrong operand count, empty operand, register that does not exist (`F32`), integer register where an FP one is needed and the other way round, bad immediate or offset, bad `offset(base)` shape, branch target that is not a name, duplicate label, label named like a register or instruction, undefined branch label (with a hint if only the letter case differs), a stray `:`, and an empty program. The result, `ParsedProgram`, holds the instructions, the label table (label → instruction index, which is what `InstructionQueue` expects) and the source line of each instruction.

#### 2. ISA table

`tomasulo.parser.IsaTable` has one row per opcode: the station type, the operand format, the data size and which latency of `SimConfig` it uses.

| Opcodes | Station | Operands | Data size | Latency setting |
|---|---|---|---|---|
| `ADD.D` `SUB.D` | FP add | `Fd, Fs, Ft` | 8 | FP add |
| `ADD.S` `SUB.S` | FP add | `Fd, Fs, Ft` | 4 | FP add |
| `MUL.D` / `MUL.S` | FP mul/div | `Fd, Fs, Ft` | 8 / 4 | FP multiply |
| `DIV.D` / `DIV.S` | FP mul/div | `Fd, Fs, Ft` | 8 / 4 | FP divide |
| `ADDI` `SUBI` | integer | `Rd, Rs, #imm` | 8 | integer |
| `LW` / `LD` | load | `Rd, offset(Rbase)` | 4 / 8 | cache |
| `L.S` / `L.D` | load | `Fd, offset(Rbase)` | 4 / 8 | cache |
| `SW` / `SD` | store | `Rs, offset(Rbase)` | 4 / 8 | cache |
| `S.S` / `S.D` | store | `Fs, offset(Rbase)` | 4 / 8 | cache |
| `BNE` `BEQ` | integer | `Rs, Rt, label` | 8 | branch |

Loads and stores take their load/store latency (the address calculation, 0 by default) plus the cycles the cache returns (hit latency, plus the miss penalty for every missing block), the same rule as in Tomasulo mode. `ProgramParserTest` checks that the station types in this table agree with `Instruction.stationTypeFor`.

#### 3. The regular pipeline

`tomasulo.pipeline.RegularPipelineEngine` implements `SimulationEngine` for `SimMode.REGULAR_PIPELINE` and fills the same snapshot and timing table as Tomasulo, so the GUI shows both modes the same way. A cycle runs write-back, then execute, then issue, like the Tomasulo engine.

**Design decision: in-order start, in-order write-back, one issue slot, operand forwarding.** There are no reservation stations and no renaming; an instruction that cannot go blocks everything behind it. The exact rules:

1. **Issue.** One instruction per cycle, in program order, into a single issue slot. The slot must be empty, so an instruction that cannot start executing keeps the slot and the next one waits. The previous instruction may start in the same cycle the next one issues.
2. **When an instruction stalls.** It cannot start before the cycle after it issued, and it waits while:
   - **RAW:** a source value is not available yet. Results are **forwarded**: the dependent instruction does not wait for the register write-back. It may start the cycle after the producer finished executing (producer ends in cycle *t*, dependent starts in *t* + 1) and takes the value straight from the producer, even if the register itself is written much later because older instructions write first. Loads forward their result the same way. Stores wait for their value register and for their base register, branches for both of theirs.
   - **Structural hazards** are detected by hardware and resolved by stalling (the project description allows assuming such hardware). There are three: the single issue slot, the one memory port, and the single register write per cycle (rule 4).
   - **Memory port:** a load or store waits until the previous load or store has finished executing. There is one memory port, and memory operations stay in program order, so address clashes cannot happen in this mode.
3. **Execute.** The first cycle of execution is the start cycle. Latencies are the user's; loads and stores use the load/store latency plus the cache cycles. **All FP units are fully pipelined, `DIV.D` included**, as the project description requires: a new `DIV.D` (or `MUL.D`, `ADD.D`) may start every cycle, and independent instructions overlap (a short `ADD.D` runs while an older `DIV.D` is still busy). Operands are read when the instruction starts, from the register file or forwarded from a producer that has finished but not written back.
4. **Write-back.** One register write per cycle, in program order: an instruction writes the first cycle after it finished in which every older register-writing instruction has already written. This is why WAR and WAW hazards cannot occur. Stores and branches have no write-back, as in the Tomasulo tables.
5. **Branches.** No prediction. Nothing issues after a `BNE`/`BEQ` until it has finished executing; the next instruction (target or fall-through) issues the cycle after. Every loop iteration therefore pays the full branch delay.

Example, `tests/m1_mode_comparison.txt` (default settings): the three `ADD.D` behind a `L.D` + `MUL.D` finish in cycle 10 under Tomasulo, so the program ends in cycle 24; in the regular pipeline they cannot start until the `MUL.D` has started, and write back in order, so it ends in cycle 26 (29 before forwarding was added: the last `ADD.D` now starts in 17 instead of 27, right after its two producers finished, instead of waiting for their write-backs).

**Memory.** The mode starts from M5's shared initial memory (`Memory.withInitialData`, the ten preset doubles at addresses 0 to 79, everything else zero), so both modes begin with the same contents. Every snapshot carries a copy of the memory (`SimulationSnapshot.getMemory()`), so the GUI can show the initial values and see them change after a store. The cache still starts empty, so the first load from address 0 misses.

**Memory.** The mode starts from M5's shared initial memory (`Memory.withInitialData`, the ten preset doubles at addresses 0 to 79, everything else zero), so both modes begin with the same contents. Every snapshot carries a copy of the memory (`SimulationSnapshot.getMemory()`), so the GUI can show the initial values and see them change after a store. The cache still starts empty, so the first load from address 0 misses.

**What the output shows.** As the project description asks for the regular pipeline, each cycle's snapshot has the timing table (issue, execute start and end, write-back for every instruction, with the stalls visible as the gaps; M6's Pipeline stages tab draws it as a grid), both register files (FP values as decimals), the cache and the memory.

**Same results as Tomasulo.** The two modes differ only in timing. `ModeComparisonTest` runs the PDF example and every branch-free program in `tests/` in both modes and checks that they end with the same integer registers, FP registers and memory bytes. For the PDF example with `F4 = 2` and `F6 = 1` both end with `R1 = 32`, `F2 = 13.0` and memory at addresses 0, 8, 16 and 24 equal to 9, 5, 7 and 13; Tomasulo takes 46 cycles and the regular pipeline 90.

`RegularPipelineRunner` runs an engine to the end and returns its timing table in the `TestRunner` row format. `ModeEngine` is what the window uses: it sends `TOMASULO` mode to the Tomasulo engine and `REGULAR_PIPELINE` mode to this one.

#### 4. Code

| Class | Package | Job |
|---|---|---|
| `IsaTable` | `tomasulo.parser` | the ISA table |
| `ProgramParser`, `ParsedProgram`, `ParseException` | `tomasulo.parser` | text → instructions, labels, line-numbered errors |
| `RegularPipelineEngine` | `tomasulo.pipeline` | the in-order mode |
| `RegularPipelineRunner` | `tomasulo.pipeline` | run to the end, timing table for `TestRunner` |
| `ModeEngine` | `tomasulo.pipeline` | the GUI's mode switch picks the engine |

#### 5. Tests

Unit tests: `ProgramParserTest` (every opcode and format, labels, comments, each error message) and `ModeComparisonTest` and `RegularPipelineEngineTest` (RAW stall, pipelined `DIV.D`, forwarding of ALU and load results, in-order write-back, branch stall, memory port, store-then-load values, single/double precision, operands read at start, stepping, rejected input). Test programs, with the expected result written by hand before the run:

| Program | What it checks | Expected |
|---|---|---|
| `tests/m1_pdf_example.txt` | the project's example loop runs end to end (4 iterations) | `m1_pdf_example.regular.expected`, ends in cycle 90 |
| `tests/m1_bad_input.txt` | wrong opcode, missing operand, missing label, bad operands: each reported with its line | `m1_bad_input.errors` |
| `tests/m1_mode_comparison.txt` | the same code takes more cycles in the regular pipeline | `m1_mode_comparison.regular.expected` (26 cycles) and `m1_mode_comparison.expected` (Tomasulo, 24 cycles); `ModeComparisonTest` also checks that both modes end with the same registers and memory |

The regular tables use the `.regular.expected` name so that `TestRunner.runAll`, which runs every `NAME.expected` with the Tomasulo engine, does not pick them up. The Tomasulo table for `m1_mode_comparison` is checked against M3's cycle engine (by `TomasuloEngineTest`) and matches it cycle for cycle.

### 3.2 Branch prediction and flush (M2)

This module handles instruction fetching and the instruction queue, the Tomasulo issue stage with register renaming, 2-bit branch prediction for `BNE` and `BEQ`, and branch misprediction flush and recovery.

#### 1. Instruction queue, PC and fetch

`InstructionQueue` holds the program counter (`PC`), a label-to-PC map (for targets such as `LOOP:`), and a FIFO queue of fetched instructions waiting to be issued.

- **Sequential fetch.** Each call to `fetchNext()` fetches the instruction at `PC`, assigns it a 1-based loop iteration number (tracking how many times that `PC` has been fetched), appends it to the queue, and increments `PC` by 1.
- **Looping and PC redirection.** When a branch is predicted taken (or when recovering from a misprediction), `redirectPc(newPc)` discards any speculatively fetched instructions sitting in the queue (rolling back their uncommitted iteration counts) and sets `PC = newPc`. Jumping back to `LOOP` automatically increments the iteration counter for each instruction in the loop body, giving the timing table a distinct row per loop iteration.

#### 2. Issue stage and register renaming

Each cycle, `IssueStage.tryIssue(...)` attempts to issue the head instruction of the instruction queue into a free reservation station or load/store buffer from M4's `StationGroups`:

1. **Structural check.** The opcode selects the target group:
   - `ADD.D`, `SUB.D`, `ADD.S`, `SUB.S` → FP add/sub reservation stations
   - `MUL.D`, `DIV.D`, `MUL.S`, `DIV.S` → FP mul/div reservation stations
   - `ADDI`, `SUBI`, `BNE`, `BEQ` → integer reservation stations
   - `LW`, `LD`, `L.S`, `L.D` → load buffers
   - `SW`, `SD`, `S.S`, `S.D` → store buffers

   If no entry in the required group is free, issue stalls (`NO_FREE_STATION`) and the instruction stays at the head of the queue.
2. **Source operand capture (RAW handling).** Before updating the destination register, each source register is looked up in `RegisterStatusTable`:
   - If the register has no pending producer (`Qi == null`), its current value is read from `RegisterFileView` into `Vj` or `Vk`.
   - Otherwise, the producing station's tag is copied into `Qj` or `Qk` so the station waits for that tag on the CDB.
   - For `ADDI`/`SUBI`, the immediate goes directly into `Vk`. For loads and stores, the base register goes into `Vj`/`Qj` and the byte offset goes into the buffer's `offset` field (and for stores, the value register goes into `Vk`/`Qk`).
   - Reading sources *before* renaming the destination ensures self-referencing instructions such as `ADDI R1, R1, #8` read the previous value of `R1` rather than deadlocking on their own tag.
3. **Destination renaming (WAR and WAW elimination).** For instructions that write a register, `RegisterStatusTable` maps the destination register to the newly allocated station's tag. `R0` is hardwired to zero and is never renamed.
   - **WAR is eliminated** because earlier instructions have already copied the old register value into their own `Vj`/`Vk` fields at issue time.
   - **WAW is eliminated** because overwriting the destination register's tag means an older writer's CDB broadcast will only update waiting stations (preserving RAW) and will not overwrite the register file or clear the newer writer's tag (`clearByTag`).

#### 3. 2-bit branch predictor

`BranchPredictor` maintains one 2-bit saturating counter per branch `PC`:

| State | Bits | Prediction | On Taken | On Not Taken |
|---|---|---|---|---|
| `STRONGLY_NOT_TAKEN` | `00` (0) | Not taken | `WEAKLY_NOT_TAKEN` | `STRONGLY_NOT_TAKEN` |
| `WEAKLY_NOT_TAKEN` | `01` (1) | Not taken | `WEAKLY_TAKEN` | `STRONGLY_NOT_TAKEN` |
| `WEAKLY_TAKEN` | `10` (2) | Taken | `STRONGLY_TAKEN` | `WEAKLY_NOT_TAKEN` |
| `STRONGLY_TAKEN` | `11` (3) | Taken | `STRONGLY_TAKEN` | `WEAKLY_TAKEN` |

Counters default to `STRONGLY_TAKEN` (`11`, configurable via constructor). For loop branches, every taken iteration is predicted accurately from the first iteration, and only the final loop exit is mispredicted (stepping `11 -> 10`).

#### 4. Branch approach: speculation, misprediction flush, and recovery

To keep Tomasulo out-of-order execution clean without needing a full Reorder Buffer (ROB), the team uses **issue-only speculation with checkpointed register status**:

- **At branch issue.** When `BNE` or `BEQ` issues, `BranchUnit.recordBranchIssue(...)` queries the 2-bit predictor, saves a `BranchCheckpoint` (containing the branch's `issueOrder`, station tag, target and fall-through PCs, predicted direction, and a deep copy of `RegisterStatusTable`), and pushes it onto a FIFO queue of unresolved branches. If predicted taken, the instruction queue redirects `PC` to the branch target; otherwise it continues sequentially.
- **While the branch is unresolved.** Younger instructions (`issueOrder > oldestUnresolvedBranch.issueOrder`) **may issue** into reservation stations and load/store buffers (and may snoop CDB broadcasts for their operands), **but may not start executing**. M3's execution stage checks `branchUnit.canExecute(station)` before starting execution. Older pre-branch instructions and the oldest unresolved branch itself continue executing normally.
- **Keeping checkpoints consistent with CDB write-backs.** If an older pre-branch instruction finishes on the CDB while a branch is still unresolved, `branchUnit.onCdbBroadcast(tag, liveRegStatus)` clears `tag` in both the live table and every saved checkpoint, and reports any architectural registers that matched `tag` in the oldest checkpoint. That way, even if a speculative instruction overwrote the live status of the same register, the pre-branch result is still written to the register file and a subsequent flush will not restore a stale tag.
- **On correct prediction.** The branch checkpoint is removed, the 2-bit predictor is updated, and younger instructions are immediately unblocked to execute.
- **On misprediction.** Because no speculative instruction has started executing, neither the register files nor data memory have been modified by wrong-path instructions. `BranchUnit.resolveBranch(...)` recovers in one atomic step:
  1. Updates the 2-bit predictor with the actual outcome.
  2. Clears every busy reservation station and load/store buffer across all five groups whose `issueOrder > branchIssueOrder`.
  3. Discards any younger unresolved branch checkpoints.
  4. Restores `RegisterStatusTable` from the branch's saved checkpoint.
  5. Flushes the instruction queue and redirects `PC` to the correct target (if taken) or fall-through `branchPc + 1` (if not taken).

#### 5. Code structure

All M2 classes live in `tomasulo.issue`. Every stateful class provides a `copy()` method for cycle snapshots.

| Class | Responsibility |
|---|---|
| `Instruction` | Immutable instruction model and opcode-to-station-type mapping for all ISA opcodes |
| `RegisterFileView` | Read-only register file interface consumed at issue time (implemented by M3's register file) |
| `InstructionQueue` | PC, label map, FIFO fetched-instruction queue, loop iteration tracking, and PC redirection |
| `RegisterStatusTable` | 32 integer + 32 FP renaming tags (`Qi`), `R0` hardwired-zero handling, WAW-safe CDB clearing, and checkpoint restore |
| `BranchPredictor` | Per-branch 2-bit saturating counter table |
| `BranchCheckpoint` | Saved state at branch issue (issue order, target/fall-through PCs, prediction, register status snapshot) |
| `BranchResolution` | Structured result of resolving a branch (mispredicted flag, correct PC, flushed station tags and issue orders) |
| `BranchUnit` | `BNE`/`BEQ` evaluation, speculative execution gating (`canExecute`), checkpoint CDB syncing, and misprediction flush |
| `IssueStage` | Allocates stations, populates `Vj`/`Vk`/`Qj`/`Qk`/offset, renames destinations, and triggers branch prediction |

#### 6. Tests

**Unit tests** (`test/tomasulo/issue/`, plain Java): `InstructionQueueTest`, `RegisterStatusTableTest`, `BranchPredictorTest`, and `IssueAndFlushTest` cover sequential fetch, loop iteration tracking, PC redirection rollback, `R0` protection, RAW/WAR/WAW renaming, self-referential instructions (`ADDI R1, R1, #8`), load/store issue, structural stalls when stations are full, 2-bit counter saturation, `BNE`/`BEQ` evaluation, speculative execution gating, misprediction flush across station groups, and pre-branch CDB write-back during speculation.

**MIPS test programs** (`tests/`):

| Program | Preloaded values | What it checks | Expected result |
|---|---|---|---|


| `tests/m2_raw_war_waw.txt` | `F0=2, F2=4, F4=6, F6=3, F8=5` | RAW (`F0`), WAR (`F2`), and WAW (`F0`) in one sequence | `SUB.D` (WAR) and second `ADD.D` (WAW) do not stall on `MUL.D`; `ADD.D F6` (RAW) waits for `Mul1` on CDB. Final: `F0=10.0`, `F2=-1.0`, `F6=29.0` |
| `tests/m2_mispredicted_branch.txt` | `R1=0, R2=24, F0=1, F2=2, F4=0` | 3-iteration loop with 2-bit predictor (starts `STRONGLY_TAKEN` / `11`) | Iter 1 and Iter 2 predict taken correctly; Iter 3 mispredicts loop exit as taken (flushes speculative iter 4 `ADD.D`/`ADDI`, counter `11 -> 10`), then executes fall-through `ADD.D F6`; finishes in cycle 15. Final: `R1=24`, `F4=3.0`, `F6=5.0` |
| `tests/m2_full_stations.txt` | `FpAddLatency=4`, `F2=1, F4=2, F6=3, F8=4`, 3 FP Add stations | Structural hazard when all FP add stations are busy | First 3 `ADD.D` instructions issue to `Add1`–`Add3` in cycles 1–3; 4th `ADD.D` stalls in cycles 4–5 (`NO_FREE_STATION`) and issues in cycle 6 when `Add1` frees; finishes in cycle 11. Final: `F0=3.0`, `F10=4.0`, `F12=5.0`, `F14=5.0` |

### 3.3 Execution, write-back and cycle engine; CDB conflicts (M3)

This module runs the simulation. It holds the register files, executes issued instructions, sends results over the common data bus (CDB), drives every stage once per cycle, and records the timing table and a snapshot of the whole machine after every cycle.

#### 1. Order of the stages inside one cycle

Every cycle runs three stages in this order:

1. **Write-back.** One finished result goes on the CDB.
2. **Execute.** Instructions whose operands are ready start; running ones count down; finished ones compute their result.
3. **Issue.** The next instruction goes into a free reservation station or buffer (M2's issue stage).

What this order means in practice:

- A value written on the bus in cycle *t* is used by a waiting instruction from cycle *t + 1*, never in the same cycle. The execute stage remembers which stations received an operand during this cycle's write-back and does not start them until the next cycle.
- An instruction issued in cycle *t* can start executing in *t + 1* at the earliest, because execute runs before issue.
- A station freed by write-back in cycle *t* can take a new instruction in the same cycle *t*, because issue runs last.
- A branch that finishes executing in cycle *t* is resolved before issue runs in cycle *t*, so the correct next instruction can issue in that same cycle.

#### 2. Execute stage

An instruction starts executing in the first cycle in which all of these hold:

- both operands are values (`Qj` and `Qk` are empty), and neither arrived on the bus in this same cycle;
- it is not behind an unresolved branch (M2's `BranchUnit.canExecute`);
- for a load or store: its address is known, a store also has its value, M4's address-clash check lets it go, and fewer than two loads or stores are executing (see below).

All stations are checked before anything finishes in that cycle, so the order in which the stations are scanned never changes the result.

The cycle in which an instruction starts is its first execution cycle, so with latency *L* it runs from cycle *s* to *s + L − 1*.

| Instructions | Latency used |
|---|---|
| `ADD.D`, `SUB.D`, `ADD.S`, `SUB.S` | FP add/sub latency |
| `MUL.D`, `MUL.S` | FP multiply latency |
| `DIV.D`, `DIV.S` | FP divide latency |
| `ADDI`, `SUBI` | integer latency |
| `BNE`, `BEQ` | branch latency |
| loads and stores | load or store latency (the address calculation), plus the cycles the cache returns: hit latency, plus the miss penalty for each missing block |

**Loads and stores.** The project description asks for a latency for every instruction type, and also for a cache hit latency and miss penalty. We use both: the load or store latency is the address calculation in the buffer, and the cache access follows it. So a load takes *load latency + hit latency (+ miss penalty per missing block)*. The default load and store latency is 0, and 0 is allowed, so with the defaults a memory access costs exactly what the cache says. For example, with load latency 3, an `L.D` that misses takes 3 + 1 + 10 = 14 cycles.

**At most two memory accesses at once.** At most two loads or stores execute at the same time. A load or store holds one of the two slots from its first execution cycle to its last (address calculation and cache access). A load that has finished and is waiting for the bus does not hold a slot, and neither does a store still waiting for its value. When more are ready than there are free slots, the oldest start first and the others wait; the GUI's event log shows "waits: 2 loads/stores are already executing". Example: three loads that all miss, issued in cycles 1–3, run in cycles 2–12, 3–13 and 13–23. The regular pipeline has a single memory port, so it never runs two at once.

When the count reaches zero, the result is computed. The `.D` instructions use double precision. The `.S` instructions do the arithmetic in single precision and store the result in the FP register. `ADDI` and `SUBI` use 64-bit integers.

A branch compares its two registers (`BNE`: not equal, `BEQ`: equal) and hands the outcome to M2's branch unit, which updates the predictor and flushes the wrong path if the guess was wrong. A load reads memory when it finishes and then waits for the bus like any other result. A store writes memory when it finishes and frees its buffer at once. Stores and branches never use the bus.

#### 3. CDB conflicts: which result goes first

There is one CDB, so only one result can be written per cycle. When several instructions have finished and are waiting, **the oldest instruction wins**: the one that was issued first. The others keep their stations and try again next cycle, under the same rule.

We chose this rule because:

- it follows program order, which is also the order you use when tracing by hand, so timing tables are easy to check;
- no result waits forever, because every waiting result eventually becomes the oldest one;
- older instructions are usually the ones younger instructions depend on, so writing them first tends to unblock more work;
- the station type plays no part, so integer results are never always beaten by FP results (or the other way round).

**Example** (`tests/m3_same_cycle_finish.txt`). `ADD.D F2, F4, F6` issues in cycle 1 and runs in cycles 2–3. `ADDI R2, R1, #8` issues in cycle 2 and runs in cycle 3. Both finish in cycle 3. In cycle 4 the bus takes `ADD.D`, which was issued first, and `ADDI` waits. `ADDI` writes back in cycle 5, so the `SUBI` that needs `R2` starts in cycle 6, not 5.

#### 4. What the winning result does

1. Every busy reservation station, load buffer and store buffer whose `Qj` or `Qk` holds the winner's tag takes the value, and that `Q` field is cleared.
2. The register status table decides which registers take the value. A register is written only if it is still waiting for this tag. If a younger instruction has renamed the register since (WAW), the older result does not overwrite it. M2's `BranchUnit.onCdbBroadcast` does this check, so the register status copies saved at branches stay correct too.
3. The winner's station is freed.

#### 5. Register files

There are 32 integer registers (`R0`–`R31`) and 32 floating-point registers (`F0`–`F31`). They start with the values the user enters on the Setup screen (zero by default). `R0` is always 0: a value given for it is ignored, and writes to it are dropped. The issue stage reads ready operands from here, and the CDB writes results here by register name.

#### 6. Cycle engine, timing table and snapshots

`TomasuloEngine` implements the `SimulationEngine` interface the GUI uses:

- `load` checks the configuration, parses the program with M1's parser, and builds every part fresh: queue, stations, register status, register files, branch unit, cache and memory. Memory starts with M5's initial data (ten doubles at addresses 0–79), the same as in the regular pipeline, so both modes compute the same values. A memory size under 80 bytes is rejected with the same message as in the regular pipeline, and the previous program stays loaded. Each snapshot carries a copy of memory for the GUI. A bad program or configuration gives an error message, with line numbers for the program.
- `step` runs one cycle as described in section 1 and returns a snapshot.
- The run is finished when nothing is left to fetch, no station or buffer is busy, and no branch is unresolved. A program that is still running after 100,000 cycles is stopped with an error, in case its loop never ends.

**Timing table.** There is one row for every issued instruction, so an instruction inside a loop gets one row per iteration, numbered by iteration. Each row has the issue, execution start, execution end and write-back cycles; a cell stays empty until that event happens. Stores and branches never get a write-back cycle. Instructions flushed after a wrong branch guess never executed, so their rows are removed.

**Snapshots.** After every cycle the engine builds a snapshot of the whole machine:

- the timing table;
- every station and buffer, with `Busy`, `Op`, `Vj`, `Vk`, `Qj`, `Qk`, `A` and the cycles left;
- the next instructions in the queue;
- both register files with their status tags;
- what is on the bus and which results lost the bus;
- a copy of the cache;
- a copy of memory;
- short sentences describing what happened in this cycle.

A snapshot shares no objects with the engine, so the GUI can keep every snapshot and step backwards through them.

#### 7. Code structure

| Class | Package | What it does |
|---|---|---|
| `TomasuloEngine` | `tomasulo.engine` | Runs the three stages each cycle, keeps the timing table, builds snapshots |
| `ExecutionUnit` | `tomasulo.execution` | Execute stage and the CDB (`execute`, `writeBack`), with the timing of each instruction |
| `RegisterFile` | `tomasulo.execution` | The integer and FP register files |

#### 8. Tests

**Unit tests.** `ExecutionUnitTest` fills stations by hand. It covers:

- latency countdown;
- a RAW chain;
- two results in the same cycle, including across station groups;
- every operation;
- WAW;
- the branch gate and flush;
- load and store timing.

`RegisterFileTest` covers the preload, `R0`, and writes by register name. `TomasuloEngineTest` runs whole programs. It covers:

- final register and memory values;
- what the snapshots contain, and that they are independent;
- the PDF example loop, including the values the stores leave in memory;
- load and store latency added before the cache time;
- at most two loads or stores executing at once, oldest first, with stores counted and a load waiting for the bus not counted;
- a memory size too small for the initial data;
- wrong-path instructions leaving the table;
- bad input;
- an address outside memory;
- endless loops;
- driving the engine through the GUI's controller, including stepping back.

**Test programs.** The cycle numbers were traced by hand, written into `tests/NAME.expected`, and checked automatically with `TestRunner`. It also checks M1's hand-traced Tomasulo table for `m1_mode_comparison`. The M3 programs and their expected results are listed in section 4.


### 3.4 Reservation stations, load/store buffers and address clashes (M4)

This module provides the reservation stations and memory buffers used by the Tomasulo simulator. It finds free entries for instruction issue, checks when a memory instruction can proceed, and connects the load/store buffers to the cache and memory.

#### 1. Station and buffer organization

The simulator creates five groups using the configured capacities: floating-point add/subtract, floating-point multiply/divide, integer, load and store. Each entry has a fixed tag, such as `Add1` or `Store1`, and a busy flag. The issue stage can use `findFreeStation()` to find an available entry. A full group returns `null`, so issue must wait for a slot to open.

A station stores the opcode, ready operand values in `Vj` and `Vk`, and producer tags for pending operands in `Qj` and `Qk`. Clearing a station makes it available and removes the old instruction state while retaining its tag. A load/store buffer also clears its address offset and issue order when it is reused.

#### 2. Effective addresses and clash checks

The effective byte address is the base register value plus the instruction offset. The buffer can calculate it once the base value is available in `Vj` and its producer tag in `Qj` is cleared. For example, `L.D F4, 8(R1)` accesses byte address 40 when `R1 = 32`. A store also needs the value it will write in `Vk`.

`StationGroups.canStartMemoryAccess()` checks both buffer groups. Each memory instruction has an issue order, which distinguishes older instructions from younger ones even when a loop reissues the same instruction. The clash check applies these rules to busy older entries:

| Younger instruction | Older instructions that can block it |
|---|---|
| Load | A store with the same effective address or an address that is still unknown |
| Store | A load or store with the same effective address or an address that is still unknown |

Waiting on an unknown address preserves program order when the addresses could match. Once a relevant older instruction's address is known to be different, it stops blocking the younger access. This implementation compares effective addresses for equality.

#### 3. Cache and memory integration

`startMemoryAccess()` checks that the full access fits in memory, then calls Member 5's cache once to obtain the access cost in cycles. Word and single-precision operations use 4 bytes. Long and double-precision operations use 8 bytes.

At completion, `completeMemoryAccess()` reads the value from memory for a load or writes the store's operand to memory. A load returns its value for the execution engine to publish. A store returns no register result. The execution engine controls the cycle countdown and calls the completion method after the cache access finishes.

#### 4. Code structure

All four classes are in `src/tomasulo/stations`.

| Class | Responsibility |
|---|---|
| `ReservationStation` | Holds the busy flag, opcode, ready operands and pending producer tags |
| `StationGroup` | Creates a configurable number of entries and finds the first available one |
| `StationGroups` | Holds all five groups and checks for clashes across both memory buffer groups |
| `LoadStoreBuffer` | Calculates effective addresses, checks memory dependencies and handles cache timing and typed memory accesses |

#### 5. Verification

The Java demos were run in Eclipse. After PR #2 merged, the station and memory packages were compiled together with `javac` from `main` at commit `355af73`, and both demos were rerun successfully.

- `StationGroup` verified that an older load blocks a younger store at the same address, a completed slot can be reused, and a younger load can proceed once an older store's unknown address resolves to a different address.
- `LoadStoreBuffer` verified that an older same-address store blocks a younger load until the store completes. In the cache demo, the cold store took 11 cycles. Memory at address 32 held 2.0 before completion and 5.0 afterward. A subsequent load hit in 1 cycle and returned 5.0.

To run the Member 4 demos, open Micro_project in Eclipse. In src → tomasulo.stations, right-click StationGroup.java and choose Run As → Java Application. Repeat for LoadStoreBuffer.java and check the results in the Console.

I verified three memory-ordering cases in the Tomasulo GUI launched from Eclipse. For the same-address store followed by a load, the store finished in cycle 12, the load started in cycle 13, and F4 received 5.0 in cycle 14. In the reverse case, the load read the old value of 0.0 before the store began in cycle 13. For accesses at addresses 32 and 48 with 16-byte cache blocks, the store ran in cycles 2–12 and the load ran in cycles 3–13, confirming that accesses to different blocks can overlap.

##### MIPS test programs

For these cases, start with `R1 = 32`, `F2 = 5.0`, and double values 2.0 and 7.0 at addresses 32 and 40, respectively. The table records the expected results for the end-to-end simulator runs.

| Program | Expected result |
|---|---|
| `tests/load_after_store_same_address.txt` | The load waits for the older store at address 32 and reads 5.0 into `F4`. |
| `tests/store_after_load_same_address.txt` | The older load reads 2.0 into `F4` before the younger store changes address 32 to 5.0. |
| `tests/different_addresses.txt` | The store at address 32 does not cause an address-clash stall for the load at address 40. The load reads 7.0 into `F4`. |

### 3.5 Memory hierarchy (M5)

This module provides the data memory, the data cache, and the configuration that holds every value the user enters. Loads and stores ask the cache how many cycles they take; the memory holds the actual bytes.

#### 1. Memory model

Data memory is byte-addressable: a `byte[]` where each address holds one byte. Its size is 1024 bytes by default (a configuration value). An access of *n* bytes at address *A* uses bytes *A* to *A + n − 1*. An access outside memory stops the simulation with an error that names the address.

| Instructions | Bytes | Value type |
|---|---|---|
| LW / SW | 4 | 32-bit integer |
| LD / SD | 8 | 64-bit integer |
| L.S / S.S | 4 | single-precision float |
| L.D / S.D | 8 | double-precision float |

Multi-byte values are stored **little-endian**: the lowest byte goes at the lowest address, so the word `0x01020304` written at address 0 puts `04` at address 0 and `01` at address 3. Most real machines (x86, ARM, RISC-V) work this way.

**Initial contents.** As the project clarifications require, memory starts with ten doubles in its first 80 bytes. `Memory.withInitialData(size)` builds this memory: each value takes 8 consecutive bytes, and every byte from address 80 on is 0. It needs at least 80 bytes of memory.

| Addresses | 0–7 | 8–15 | 16–23 | 24–31 | 32–39 | 40–47 | 48–55 | 56–63 | 64–71 | 72–79 |
|---|---|---|---|---|---|---|---|---|---|---|
| Value | 4.0 | 2.0 | 3.0 | 6.0 | 5.0 | 10.0 | 7.0 | 8.0 | 9.0 | 9.0 |

Memory holds the binary (IEEE-754) form of each value, while the FP register file shows decimal values: `L.D F1, 0(R0)` puts `4.0` in F1. A store changes the 8 bytes it writes. For example, `S.D` of 6.0 to address 16 turns bytes 16–23 from `00 00 00 00 00 00 08 40` (3.0) into `00 00 00 00 00 00 18 40` (6.0), listed from address 16 up.

#### 2. Cache organisation

- **Data only.** Loads and stores go through the cache; instruction fetch does not, so only data misses are counted.
- **Fully associative.** Any block can be placed in any line.
- **Number of lines = cache size ÷ block size.** For example, a 64-byte cache with 16-byte blocks has 4 lines.
- **Starts empty.** Every line is invalid at the start, so the first access to each block is a compulsory miss. The initial memory data is not preloaded into the cache: the first `L.D` from address 0 misses.
- **Checked input.** Before the simulation starts, the configuration is rejected unless every size and latency is greater than 0, the block size is a power of 2 and no larger than the cache, and the cache size is a multiple of the block size.

#### 3. Addressing strategy

```
block number      = address ÷ block size      (integer division)
offset in block   = address mod block size
block b covers    = addresses b × block size  to  b × block size + block size − 1
```

Because the cache is fully associative, an address has no index bits: the block number itself is the tag, and a lookup compares it against every valid line.

**Worked address.** `L.D F0, 24(R0)` with 16-byte blocks: 24 ÷ 16 = block 1, offset 24 mod 16 = 8. The access reads bytes 24–31, which all lie in block 1 (addresses 16–31), so the cache checks one block.

**Access across a block boundary.** `L.D F0, 12(R0)` reads bytes 12–19. Byte 12 is in block 0 and byte 19 is in block 1, so the cache checks both blocks.

#### 4. Hit and miss timing

```
cycles for one access = hit latency + (number of missing blocks) × miss penalty
```

| Situation | Cycles |
|---|---|
| Every block touched is present (hit) | H |
| One block missing | H + P |
| Access crosses a boundary and both blocks are missing | H + 2P |

*H* is the cache hit latency and *P* the miss penalty, both entered by the user.

- **When a block counts as present.** A block counts as present from the cycle its miss starts. A second access to that block while the penalty is still being paid is a hit.
- **What the statistics count.** The hit and miss counters count blocks checked, so an access that touches two blocks adds 2 to their total.
- **How a load or store uses the cache.** When the access reaches memory, its buffer calls the cache once and stays busy for the returned number of cycles. It then reads the value from memory (load) or writes it (store).
- **Ordering is not the cache's job.** Keeping loads and stores to the same address in program order is handled by the load/store buffers (M4). The cache serves accesses in the order it receives them.

#### 5. Policies

| Decision | Choice | Reason |
|---|---|---|
| Which block is removed when the cache is full | LRU: each line records the cycle it was last used, and the line with the smallest value is evicted | Standard policy from the lectures; needs one number per line |
| Store hit | Write-through: memory is updated on every store | Memory always holds the latest value |
| Store miss | Write-allocate: the block is brought into the cache, like a load | Loads and stores follow one hit/miss rule |
| Access across a block boundary | Check every block touched; one penalty per missing block | Works for any block size the user picks |

Because of write-through, the cache does not need its own copy of the data. Each line stores only whether it is valid, which block it holds, and when it was last used. The GUI's cache table shows these fields and the address range of each line; the bytes themselves are shown in the Memory tab.

#### 6. Worked example: the project's loop

The example program sets R1 = 0 and R2 = 32, and each iteration runs `L.D F0, 0(R1)` … `S.D F2, 0(R1)`, then adds 8 to R1. It therefore makes 8 accesses, at R1 = 0, 8, 16 and 24. With a 64-byte cache and 16-byte blocks (4 lines):

| Iteration | Access | Address | Block | Result | Why |
|---|---|---|---|---|---|
| 1 | L.D | 0 | 0 | Miss | Cache is empty (compulsory) |
| 1 | S.D | 0 | 0 | Hit | Block 0 was just brought in |
| 2 | L.D | 8 | 0 | Hit | Bytes 8–15 are also in block 0 |
| 2 | S.D | 8 | 0 | Hit | |
| 3 | L.D | 16 | 1 | Miss | First access to block 1 |
| 3 | S.D | 16 | 1 | Hit | |
| 4 | L.D | 24 | 1 | Hit | Same block as address 16 |
| 4 | S.D | 24 | 1 | Hit | |

**Total: 2 misses, 6 hits.** Under Tomasulo, loads of later iterations can reach the cache before earlier stores. The counts stay the same, because the cache never fills and the first access to each block is a load either way. With 8-byte blocks the same loop gives 4 misses, and with 32-byte blocks it gives 1: larger blocks mean fewer misses when the program walks through consecutive addresses.

#### 7. Code structure

All classes are in the package `tomasulo.memory`.

| Class | Responsibility |
|---|---|
| `SimConfig` | Holds every user input (latencies, station and buffer sizes, cache settings, register values) with defaults from the lectures; `validate()` returns one message per invalid value |
| `Memory` | The byte array, with typed reads and writes for 4- and 8-byte integers and floats and a bounds check; `withInitialData(size)` builds the starting memory |
| `Cache` | Lookup, LRU replacement, timing and hit/miss statistics; `access(address, size, isWrite, cycle)` is the only call loads and stores need |
| `CacheLine` | One line: valid flag, block number, last used cycle, and the address range it covers (for the GUI) |
| `AccessResult` | The answer to one access: hit or not, cycles, number of missing blocks |

`Cache.copy()` and `Memory.copy()` make complete independent copies. The simulator saves them every cycle, so stepping backwards shows the exact earlier state.

#### 8. Tests

**Unit tests** (`test/tomasulo/memory/`, plain Java). They cover:
- input validation;
- round trips for each value type, byte order and out-of-range errors;
- the initial data: each of the ten values in its 8 bytes (checked byte by byte against its IEEE-754 bits), zeros from address 80 on, the store of 6.0 to address 16, and the 80-byte minimum;
- a new cache is empty even when memory holds the initial data;
- block and offset mapping;
- the example loop above;
- LRU eviction, write-allocate, and accesses across a block boundary;
- copies that stay independent of the original.

**MIPS test programs** (`tests/`). Each uses R0 = 0 as the base, so every address is known as soon as the load issues. Settings for all three: hit latency H, miss penalty P, 16-byte blocks, and at least 5 load buffers so no load waits for a free buffer.

| Program | Cache size | Address order | Expected result | Cycles per load |
|---|---|---|---|---|
| `m5_same_block.txt` | 64 | 0, 8 | Miss, hit (both in block 0) | H + P, H |
| `m5_block_boundary.txt` | 64 | 12 (bytes 12–19) | 2 misses (blocks 0 and 1) | H + 2P |
| `m5_lru_eviction.txt` | 32 (2 lines) | 0, 16, 0, 32, 16 | Miss, miss, hit, miss (evicts block 1), miss (evicts block 0); 4 misses, 1 hit; blocks 2 and 1 left in the cache | H + P, H + P, H, H + P, H + P |

The same address sequences, run directly on the cache, give exactly these results.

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
- a copy of memory, exposed through `getMemory()` (both modes)
- event sentences for this cycle

The GUI formats snapshot data for display. The simulation engine computes instruction results. A snapshot must not share mutable objects with the engine, because the controller keeps all of them.

#### 4. Timing conventions

The expected cycle numbers in section 5 follow M3's engine (see M3's section for the details):

- An instruction issues in cycle c and starts executing in cycle c+1 at the earliest.
- It writes its result in the cycle after its last execution cycle at the earliest. A dependent instruction starts executing the cycle after the broadcast.
- When two results are ready together, the oldest goes on the bus and the other waits a cycle.
- A load or store takes its load/store latency (the address calculation, 0 by default) plus the cycles `Cache.access` returns: the hit latency, plus the miss penalty for each missing block. At most two loads or stores execute at once in Tomasulo mode; ready ones start oldest first.
- Stores and branches never write back, so their write column stays empty.
- Branches are predicted. Instructions issued on a wrong guess are flushed and leave the timing table.

#### 5. Test cases

M6 has three test programs. The expected results below were worked out by hand before the programs were run, using the conventions in section 4. `M6ProgramsTest` checks them automatically, and `m6_register_preload.expected` and `m6_custom_configuration.expected` (the second configuration) are also run by the shared test runner. The GUI tests (`MainWindowTest`) drive the real window: they type values into the setup screen, press Start, Next, Previous and Run to end, and read the result.

| Program | What it checks | Expected result |
|---|---|---|
| `tests/m6_step_through_pdf_example.txt` | Next and Previous show matching state through the PDF example. | Four iterations, 26 timing rows, R1 = 32 at the end. First rows (issue, execution start, execution end, write): `ADDI R1` 1, 2, 2, 3; `ADDI R2` 2, 3, 3, 4; first `L.D` 3, 4, 14, 15. Stepping back from the last cycle to cycle 0 and forward again shows the same snapshot at every cycle. The timing table loses a row only when a wrong branch guess flushes an instruction (once, at the loop exit). |
| `tests/m6_custom_configuration.txt` | Every input changes what the simulator shows. | See the two columns below. |
| `tests/m6_register_preload.txt` | Values from the Setup tab appear in the register tables and are used. | With R1 = 16, F0 = 1.5, F2 = 2.25: R2 = 24, R3 = 12, F4 = 3.75, F6 = 3.375, F8 = 0.0 (address 16 holds zero), R1 unchanged. The register tables show the preloaded values at cycle 0. |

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

How to build and start the window is in section 5 of the team report.

## 4. Test cases

| Program | Module | What it checks | Expected result |
|---|---|---|---|
| `tests/m1_pdf_example.txt` | M1 | The project’s example loop runs end to end | Four iterations. The regular pipeline finishes in cycle 90. |
| `tests/m1_bad_input.txt` | M1 | Invalid instructions and operands produce line-numbered errors | The parser reports an unknown opcode, a missing operand, an undefined label, and invalid operands on their respective lines. |
| `tests/m1_mode_comparison.txt` | M1 | Default timing for the same program in both modes | Regular Pipeline finishes in 26 cycles and Tomasulo finishes in 24 cycles. |
| `tests/m2_raw_war_waw.txt` | M2 | RAW (`F0`), WAR (`F2`) and WAW (`F0`) hazards in one sequence | `SUB.D` (WAR) and second `ADD.D` (WAW) finish in cycles 6 and 7 without stalling on `MUL.D`; `ADD.D F6` (RAW) waits until cycle 13 after `MUL.D` writes back in 12; `F0 = 10.0`, `F2 = -1.0`, `F6 = 29.0` |
| `tests/m2_mispredicted_branch.txt` | M2 | 3-iteration loop with 2-bit predictor (starts `11`) and misprediction flush | Predicts iters 1–2 taken correctly, mispredicts iter 3 loop exit as taken (flushes speculative iter 4); finishes in cycle 15 with `R1 = 24`, `F4 = 3.0`, `F6 = 5.0` |
| `tests/m2_full_stations.txt` | M2 | Structural stall when all 3 FP add stations are busy (`FpAddLatency = 4`) | First three `ADD.D` issue in cycles 1–3; fourth stalls in cycles 4–5 and issues in cycle 6 when `Add1` frees; finishes in cycle 11 with `F0 = 3.0`, `F10 = 4.0`, `F12 = 5.0`, `F14 = 5.0` |
| `tests/m3_same_cycle_finish.txt` | M3 | Two instructions finish in the same cycle (twice) | The older one writes back first: write-backs in 4, 5, 7, 8 |
| `tests/m3_long_div_chain.txt` | M3 | Dependents of a 40-cycle `DIV.D` wait for it | `ADD.D` starts in 43, `MUL.D` in 46; the independent `SUB.D` is done by 7 |
| `tests/m3_integer_chain.txt` | M3 | `ADDI`/`SUBI` results feed later instructions and a branch | Loop runs twice; `R1 = 0`, `R2 = 10`, `R3 = 9`, ends in cycle 11 |

| `tests/load_after_store_same_address.txt` | M4 | A younger load waits for an older store at address 32 (`R1 = 32`, `F2 = 12.0`) | The load starts after the store completes and reads `12.0` into `F4`. |
| `tests/store_after_load_same_address.txt` | M4 | A younger store waits for an older load at address 32 (`R1 = 32`, `F2 = 12.0`, required memory preload) | The load reads the initial `5.0` into `F4` before the store writes `12.0` to address 32. |
| `tests/different_addresses.txt` | M4 | Addresses 32 and 40 share a cache block (`R1 = 32`, `F2 = 12.0`, 16-byte blocks, required memory preload) | The store at address 32 completes before the load at address 40 starts. The load reads `10.0` into `F4`. |
| `tests/m5_same_block.txt` | M5 | Two loads in one block | Miss, then hit |
| `tests/m5_block_boundary.txt` | M5 | One load across a block boundary | 2 misses, H + 2P cycles |
| `tests/m5_lru_eviction.txt` | M5 | LRU eviction with `CacheSize = 32` bytes and 16-byte blocks (2 cache lines) | 4 misses, 1 hit |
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
