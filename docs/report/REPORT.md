# CSEN 702 — Tomasulo Simulator: Team Report

> **Editor notes (delete this block before submission)**
>
> Each member writes their section as `docs/report/Mx-<topic>.md` and sends it to M3, who merges it into this file. The sections below are copies; if you change your own `Mx-...md`, tell M3 so it gets merged again.
>
> Merged so far: M2, M3, M5. Still missing: M1 (parser, regular pipeline), M4 (stations, buffers, address clashes), M6 (GUI and how to use it), and section 5 (how to run).
>
> Before submitting, check that:
> - [ ] All six module sections are merged under section 3, in one style.
> - [ ] The four explanations the PDF asks for are present: cache addressing (M5, done), CDB conflicts when two instructions finish in the same cycle (M3, done), branch misprediction and flush approach (M2, done), address clashes (M4, missing).
> - [ ] Terms are spelled the same everywhere: "reservation station", "load buffer", "store buffer", "CDB", "regular pipeline".
> - [ ] Every test program in `tests/` is listed in section 4 with its expected result.
> - [ ] The zip `TeamXX` contains this report, the source code, and a text file with names, IDs and tutorial numbers.

## 1. Introduction

The simulator runs MIPS code through the Tomasulo algorithm one cycle at a time and shows the full machine state at every cycle: the instruction queue, every reservation station, the load and store buffers, both register files with their status, the data cache and a timing table (issue, execute start, execute end and write-back for each instruction). The user can step forward, step back, run to the end or reset.

The program is loaded from a text file. Supported instructions are `ADD.D`, `SUB.D`, `MUL.D`, `DIV.D` and their `.S` versions, `ADDI`, `SUBI`, the loads `LW`, `LD`, `L.S`, `L.D`, the stores `SW`, `SD`, `S.S`, `S.D`, and the branches `BNE` and `BEQ`.

Before a run the user enters:

- the latency of each instruction type;
- the number of entries in every reservation station group and buffer;
- the cache size, block size, hit latency and miss penalty;
- starting values for the registers;
- the mode: Tomasulo or the regular (in-order) pipeline.

## 2. Overall approach

The simulator is split into modules that only talk through a few shared classes (see `docs/INTERFACES.md`):

- the parser and instruction queue turn the file into instructions and fetch them in program order (M1, M2);
- the issue stage puts one instruction per cycle into a free reservation station or buffer and renames its destination register (M2);
- the execute stage and the CDB run instructions and send their results back (M3);
- the load and store buffers, data cache and memory handle every memory access (M4, M5);
- the branch predictor and branch unit decide what may run and undo wrong guesses (M2);
- the GUI only reads one snapshot per cycle and never touches the engine directly (M6).

Each cycle runs in this order: write-back, then execute, then issue. A value written on the bus in cycle *t* can be used by a waiting instruction from cycle *t + 1*. After every cycle the whole state is copied into a snapshot (every stateful class has a `copy()` method), which is what makes stepping back possible.

## 3. Modules

### 3.1 Parser and regular pipeline (M1)

*Waiting for M1's section.*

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

Counters default to `WEAKLY_NOT_TAKEN` (configurable via constructor). Once a loop branch is taken twice, it saturates at `STRONGLY_TAKEN` and predicts every remaining iteration accurately except the final loop exit.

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
| `tests/m2_mispredicted_branch.txt` | `R1=0, R2=24, F0=1, F2=2, F4=0` | 3-iteration loop with 2-bit predictor (starts `WEAKLY_NOT_TAKEN`) | Iter 1 mispredicts not-taken (flushes fall-through `ADD.D F6`), Iter 2 predicts taken correctly, Iter 3 mispredicts loop exit as taken (flushes speculative iter 4 `ADD.D`/`ADDI`), then executes fall-through. Final: `R1=24`, `F4=3.0`, `F6=5.0` |
| `tests/m2_full_stations.txt` | `F2=1, F4=2, F6=3, F8=4`, 3 FP Add stations | Structural hazard when all FP add stations are busy | First 3 `ADD.D` instructions issue to `Add1`–`Add3`; 4th `ADD.D` stalls at issue (`NO_FREE_STATION`) until `Add1` frees. Final: `F0=3.0`, `F10=4.0`, `F12=5.0`, `F14=5.0` |

### 3.3 Execution and write-back; CDB conflicts (M3)

This part covers what happens to an instruction after it is issued: it waits for its operands, executes for its latency, and puts its result on the common data bus (CDB). It also includes the test runner we use to check whole programs against hand-traced timing tables.

#### 1. Order inside a cycle

Each cycle the loop runs write-back first, then execute, then issue. A value that goes on the bus in cycle *t* can be used by a waiting instruction from cycle *t + 1*, never in the same cycle. The execute stage keeps a list of the stations that received an operand during this cycle's write-back and does not start them until the next cycle.

#### 2. Execute stage

An instruction starts executing in the first cycle where all of these hold:

- both operands are values (`Qj` and `Qk` are empty);
- it did not get one of them on the bus this same cycle;
- it is not behind an unresolved branch (`BranchUnit.canExecute`, see the branch section);
- for loads and stores: the address is known, a store also has its value, and the address-conflict check (`StationGroups.canStartMemoryAccess`) lets it go.

All stations are checked before anything finishes in that cycle, so the order in which we loop over them does not change the result.

Once started, the instruction counts down its latency. The cycle it starts in counts as the first cycle, so with latency *L* it runs from cycle *s* to *s + L − 1*.

| Instructions | Latency |
|---|---|
| `ADD.D`, `SUB.D`, `ADD.S`, `SUB.S` | FP add/sub latency |
| `MUL.D`, `MUL.S` | FP multiply latency |
| `DIV.D`, `DIV.S` | FP divide latency |
| `ADDI`, `SUBI` | integer latency |
| `BNE`, `BEQ` | branch latency |
| loads and stores | what the cache returns: hit latency, plus the miss penalty for each missing block |

When the count reaches zero the result is computed. FP instructions use doubles; the `.S` versions do the arithmetic in single precision and keep the result as a double for the register file. `ADDI` and `SUBI` work on 64-bit integers. Branches compare their two registers (`BNE`: not equal, `BEQ`: equal) and the outcome is passed straight to `BranchUnit.resolveBranch`, which updates the predictor and flushes if the guess was wrong. A branch frees its station when it finishes and never uses the bus.

Loads read memory when they finish and then wait for the bus like any other result. Stores write memory when they finish and free their buffer right away; they do not use the bus.

#### 3. CDB conflicts: which result goes first

Only one result can use the bus per cycle. When several instructions have finished and are waiting, **the oldest instruction goes first**, meaning the one with the smallest issue order (the one that was issued earliest). The others keep their stations, stay finished, and try again next cycle; the same rule applies again then.

We picked this rule because:

- it follows program order, which is also the order you trace by hand, so the timing tables are easy to check;
- nothing waits forever: every waiting result eventually becomes the oldest one waiting;
- older instructions are usually the ones that younger instructions depend on, so freeing them first tends to unblock more work;
- the station type does not matter, so an integer result is not always beaten by an FP one (or the other way round).

Example (`tests/m3_same_cycle_finish.txt`): `ADD.D F2, F4, F6` issues in cycle 1 and runs 2–3; `ADDI R2, R1, #8` issues in cycle 2 and runs 3–3. Both finish in cycle 3. In cycle 4 the bus takes `ADD.D` (issued first) and `ADDI` waits; `ADDI` writes back in cycle 5. The `SUBI` that needs `R2` therefore starts in cycle 6, not 5.

#### 4. What the winning result does

1. Every busy reservation station, load buffer and store buffer whose `Qj` or `Qk` holds the winner's tag gets the value, and that `Q` field is cleared.
2. The register status table is checked through `BranchUnit.onCdbBroadcast`. A register is written only if it is still waiting for this tag. If a younger instruction has since renamed it (WAW), the older result is not written to the register. This call also keeps the register status copies saved at branches up to date.
3. The winner's station is freed, so issue can use it in the same cycle (issue runs after write-back).

#### 5. Code

All in `tomasulo.execution.ExecutionUnit`.

| Method | What it does |
|---|---|
| `writeBack(cycle, stations, regStatus, branchUnit, registers)` | The CDB. Returns what went on the bus (tag, value, registers written, tags still waiting) or `null` |
| `execute(cycle, stations, regStatus, branchUnit, queue, cache, memory)` | Starts, counts down and finishes instructions. Returns the branch result if a branch finished |
| `cyclesLeft(tag)` | Cycles left for a station, for the GUI |
| `timing(issueOrder)` | Execute start, execute end and write-back cycles of one instruction, for the timing table |
| `copy()` | Copy for the per-cycle snapshots |

The register file is written through a small `RegisterWriter` interface (`write(register, value)`), so it works with whatever register file class the loop uses.

#### 6. Test runner

`tomasulo.testing.TestRunner` runs a program and compares its timing table with a hand-traced one. Each program `tests/NAME.txt` can have `tests/NAME.expected` next to it:

```
# lines starting with # are comments
R1 = 16                 register values
FpMulLatency = 10       any setting of SimConfig (setter name without "set")

instruction       | issue | exec start | exec end | write-back
ADD.D F2, F4, F6  | 1     | 2          | 3        | 4
S.D F2, 0(R1)     | 2     | 5          | 5        | -
```

`-` means the cycle never happens (stores and branches have no write-back). Rows are compared in order; spacing, letter case and a leading label such as `LOOP:` are ignored. Instructions flushed after a wrong branch guess are not listed. For every difference the runner prints the row, the column, and the expected and actual cycle, for example `row 2 (ADDI R1, R1, #8): execute end expected 3, got 4`.

The runner does not depend on the simulator's internals. The loop plugs in as one function that takes the settings and the program text and returns the timing rows:

```java
new TestRunner((config, program) -> runToEndAndGetTimingRows(config, program))
        .runAll(Paths.get("tests"));
```

#### 7. Tests

Unit tests (`test/tomasulo/execution/ExecutionUnitTest.java`, with stations filled by hand):

- latency countdown, write-back and freeing the station;
- a RAW chain (`MUL.D` → `ADD.D` → `SUB.D`), each starting the cycle after its operand is on the bus;
- two instructions finishing in the same cycle, and the oldest winning even when it is in a different station group;
- every arithmetic operation and the configured latencies;
- WAW: an older result does not overwrite a renamed register;
- an instruction behind an unresolved branch does not start; a wrong guess flushes it;
- a load taking the cache's miss time and using the bus; a store writing memory without the bus;
- copies staying independent.

`test/tomasulo/testing/TestRunnerTest.java` checks the file format, the error messages and `runAll` with a fake engine.

Hand-traced programs (default settings unless the `.expected` file says otherwise):

| Program | What it checks | Expected result |
|---|---|---|
| `tests/m3_same_cycle_finish.txt` | Two pairs of instructions finishing in the same cycle (cycles 3 and 6) | Older one writes back first each time: write-backs in 4, 5, 7, 8. Final `F2 = 8`, `R2 = 24`, `F10 = 2`, `R3 = 20` |
| `tests/m3_spec_loop.txt` | The example loop from the spec, `R1 = 0`, `R2 = 32`, four iterations | Full table in the `.expected` file. Iteration 1 load misses (2–12), the first branch is mispredicted, bus conflicts in cycles 24, 25 and 29, the loop exit is mispredicted in cycle 31 and the extra load is flushed. Last store finishes in cycle 41 |

### 3.4 Reservation stations, load/store buffers and address clashes (M4)

*Waiting for M4's section.*

### 3.5 Memory hierarchy (M5)

This module provides the data memory, the data cache, and the configuration that holds every value the user enters. Loads and stores ask the cache how many cycles they take; the memory holds the actual bytes.

#### 1. Memory model

Data memory is byte-addressable: a `byte[]` where each address holds one byte. Its size is 1024 bytes by default (a configuration value), and it starts at all zeros. An access of *n* bytes at address *A* uses bytes *A* to *A + n − 1*. An access outside memory stops the simulation with an error that names the address.

| Instructions | Bytes | Value type |
|---|---|---|
| LW / SW | 4 | 32-bit integer |
| LD / SD | 8 | 64-bit integer |
| L.S / S.S | 4 | single-precision float |
| L.D / S.D | 8 | double-precision float |

Multi-byte values are stored **little-endian**: the lowest byte goes at the lowest address, so the word `0x01020304` written at address 0 puts `04` at address 0 and `01` at address 3. Most real machines (x86, ARM, RISC-V) work this way.

#### 2. Cache organisation

- **Data only.** Loads and stores go through the cache; instruction fetch does not, so only data misses are counted.
- **Fully associative.** Any block can be placed in any line.
- **Number of lines = cache size ÷ block size.** For example, a 64-byte cache with 16-byte blocks has 4 lines.
- **Starts empty.** Every line is invalid at the start, so the first access to each block is a compulsory miss.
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

Because of write-through, the cache does not need its own copy of the data. Each line stores only whether it is valid, which block it holds, and when it was last used. The GUI shows a block's contents by reading that block's addresses from memory.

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
| `Memory` | The byte array, with typed reads and writes for 4- and 8-byte integers and floats and a bounds check |
| `Cache` | Lookup, LRU replacement, timing and hit/miss statistics; `access(address, size, isWrite, cycle)` is the only call loads and stores need |
| `CacheLine` | One line: valid flag, block number, last used cycle, and the address range it covers (for the GUI) |
| `AccessResult` | The answer to one access: hit or not, cycles, number of missing blocks |

`Cache.copy()` and `Memory.copy()` make complete independent copies. The simulator saves them every cycle, so stepping backwards shows the exact earlier state.

#### 8. Tests

**Unit tests** (`test/tomasulo/memory/`, plain Java). They cover:
- input validation;
- round trips for each value type, byte order and out-of-range errors;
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

*Waiting for M6's section.*

## 4. Test cases

All programs are in `tests/`. Programs that have a `.expected` file next to them are checked automatically by the test runner (section 3.3).

| Program | Module | What it checks | Expected result |
|---|---|---|---|
| `m2_raw_war_waw.txt` | M2 | RAW, WAR and WAW in one sequence | `SUB.D` and the second `ADD.D` don't stall on `MUL.D`; `ADD.D F6` waits for `Mul1`. Final `F0 = 10`, `F2 = -1`, `F6 = 29` |
| `m2_mispredicted_branch.txt` | M2 | 3-iteration loop with the 2-bit predictor | Mispredicts iteration 1 and the loop exit, flushes the wrong-path instructions. Final `R1 = 24`, `F4 = 3`, `F6 = 5` |
| `m2_full_stations.txt` | M2 | All FP add stations busy | 4th `ADD.D` stalls at issue until `Add1` frees |
| `m3_same_cycle_finish.txt` | M3 | Two instructions finishing in the same cycle, twice | Older one writes back first: write-backs in 4, 5, 7, 8 |
| `m3_spec_loop.txt` | M3 | The example loop from the spec, 4 iterations | Full timing table in `m3_spec_loop.expected` |
| `load_after_store_same_address.txt` | M4 | Load after a store to the same address | *M4 to fill in* |
| `store_after_load_same_address.txt` | M4 | Store after a load from the same address | *M4 to fill in* |
| `different_addresses.txt` | M4 | Store and load to different addresses | *M4 to fill in* |
| `m5_same_block.txt` | M5 | Two loads in one block | Miss, then hit |
| `m5_block_boundary.txt` | M5 | One load across a block boundary | 2 misses, H + 2P cycles |
| `m5_lru_eviction.txt` | M5 | LRU eviction in a 2-line cache | 4 misses, 1 hit |

## 5. How to run

*JDK version, how to start the program, and how to load a code file. Waiting for M6.*
