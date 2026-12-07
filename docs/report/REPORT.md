# CSEN 702 — Tomasulo Simulator: Team Report

> **Editor notes (delete this block before submission)**
>
> Each member writes their section as `docs/report/Mx-<topic>.md` and sends it to M3, who merges it into this file. The sections below are copies; if you change your own `Mx-...md`, tell M3 so it gets merged again.
>
> Merged so far: M2, M3, M5, M6. Still missing: M1 (parser, regular pipeline) and M4 (stations, buffers, address clashes).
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
- One table per station group or buffer (FP add/sub, FP mul/div, integer, load, store) shows Tag, Busy, Op, Vj, Vk, Qj, Qk, A and the execution cycles left. Busy rows are shaded.
- The two register tables show each value and its Qi, the tag of the station that will produce the next value. Rows that are waiting on a station are shaded.
- The data cache table shows each line's block number, address range and last-used cycle, with hit and miss counts under it.
- The instruction queue lists the instructions that have not issued yet, next one first.
- The bus line shows the tag and value on the common data bus this cycle, and any result that lost the arbitration.
- The "This cycle" box lists what happened in words, such as an issue stall or a load waiting for an older store to the same address.

#### 2. Code structure

| Package | What it holds |
|---|---|
| `tomasulo.api` | The contract between the GUI and the simulator core: `SimulationEngine`, `SimulationSnapshot`, `SimMode`, `SimulationException`. |
| `tomasulo.gui` | `MainWindow`, `SetupPanel`, `SimulationPanel`, and three classes with no Swing in them: `ConfigModel`, `SnapshotViews`, `SimulationController`. |
| `tomasulo.demo` | `DemoEngine`, a small stand-in engine used until M3's cycle engine is integrated. |

The GUI is built around one rule: it only talks to `SimulationEngine`. It loads a program, asks for one cycle at a time, and draws the `SimulationSnapshot` it gets back. It never looks inside the engine.

`SimulationController` implements Previous. The engine only moves forward, so the controller keeps every snapshot it has received. Going back moves an index through that list. Going forward again replays saved snapshots before asking the engine for a new cycle. This is why M3's snapshot must be a complete, independent copy of the state.

`ConfigModel` reads the text from the Setup tab, reports every unparsable value, and then calls `SimConfig.validate()` from M5 for the rules M5 owns. `SnapshotViews` decides what text each table shows. Both have unit tests because neither needs a window.

`TomasuloApp` starts the window with `DemoEngine`. To run another engine without editing the GUI, start it with `-Dtomasulo.engine=<class name>`. The class needs a public constructor with no arguments.

#### 3. Contract for M3

M3 owns the snapshot format. Because M3's engine did not exist when the GUI was written, `tomasulo.api` is M6's proposal. M3 can change it, and the GUI will follow.

`SimulationEngine` has four methods: `load(config, programText, mode)`, `snapshot()`, `step()` and `isFinished()`. `load` throws `SimulationException` with a readable message if the program is invalid.

A `SimulationSnapshot` is the full state at the end of one cycle:

- the cycle number, the mode and a finished flag
- timing rows (instruction text, iteration, and the four cycle numbers, null if not yet happened)
- station groups, each a list of rows with the fields above
- the instruction queue as text
- 32 integer and 32 FP register values, with the 32 + 32 register-status tags
- the bus broadcast (tag, value, instruction) and the tags that waited for the bus
- a copy of the cache from `Cache.copy()`
- event sentences for this cycle

Values are already formatted as strings, so the GUI does no arithmetic. A snapshot must not share mutable objects with the engine, because the controller keeps all of them.

#### 4. Assumptions in the stand-in engine

`DemoEngine` is not the project's simulator. It has no branch predictor: the front end stops fetching after a branch until it resolves. It issues one instruction per cycle and has a minimal parser. It follows these conventions, which M3 and M4 still have to decide for the real engine:

- An instruction issues in cycle c and starts executing in cycle c+1 at the earliest.
- It writes its result in the cycle after its last execution cycle at the earliest. A dependent instruction starts executing the cycle after the broadcast.
- When two results are ready together, the oldest goes on the bus and the other waits a cycle.
- A load or store takes its load or store latency plus the cycles `Cache.access` returns. INTERFACES.md lists this as an open question.
- Regular pipeline mode lets an instruction start executing only after every older instruction has started.

#### 5. Test cases

M6 has three test programs. The expected results below were worked out by hand before the programs were run, using the conventions in section 4. `M6ProgramsTest` checks them automatically. The GUI tests (`MainWindowTest`) drive the real window: they type values into the setup screen, press Start, Next, Previous and Run to end, and read the result.

| Program | What it checks | Expected result |
|---|---|---|
| `tests/m6_step_through_pdf_example.txt` | Next and Previous show matching state through the PDF example. | Four iterations, 26 timing rows, R1 = 32 at the end. First rows (issue, execution start, execution end, write): `ADDI R1` 1, 2, 2, 3; `ADDI R2` 2, 3, 3, 4; first `L.D` 3, 4, 16, 17. Stepping back from the last cycle to cycle 0 and forward again shows the same snapshot at every cycle. |
| `tests/m6_custom_configuration.txt` | Every input changes what the simulator shows. | See the two columns below. |
| `tests/m6_register_preload.txt` | Values from the Setup tab appear in the register tables and are used. | With R1 = 16, F0 = 1.5, F2 = 2.25: R2 = 24, R3 = 12, F4 = 3.75, F6 = 3.375, F8 = 0.0 (address 16 holds zero), R1 unchanged. The register tables show the preloaded values at cycle 0. |

`m6_custom_configuration.txt` is run twice. Configuration A is the defaults. Configuration B sets FP add latency 4, FP multiply latency 6, load and store latency 1, cache size 32, block size 8, hit latency 2, miss penalty 4 and one FP add station.

| Instruction | A: issue / start / end / write | B: issue / start / end / write |
|---|---|---|
| `L.D F0, 0(R1)` | 1 / 2 / 14 / 15 | 1 / 2 / 8 / 9 |
| `L.D F2, 8(R1)` | 2 / 3 / 5 / 6 | 2 / 3 / 9 / 10 |
| `ADD.D F4, F0, F2` | 3 / 16 / 17 / 18 | 3 / 11 / 14 / 15 |
| `ADD.D F6, F4, F2` | 4 / 19 / 20 / 21 | 15 / 16 / 19 / 20 |
| `MUL.D F8, F6, F0` | 5 / 22 / 31 / 32 | 16 / 21 / 26 / 27 |
| `S.D F8, 16(R1)` | 6 / 33 / 45 / 46 | 17 / 28 / 34 / 35 |

In A the second load hits because it falls in the block the first load fetched. In B the 8-byte blocks make all three accesses miss (3 misses, 0 hits). With one FP add station in B, the second add cannot issue until the first one frees the station in cycle 15, and the instructions behind it issue late with it.

The unit tests (`ConfigModelTest`, `SimulationControllerTest`, `SnapshotViewsTest`, `DemoEngineTest`) cover the parsing and validation of every field, Next, Previous, Run to end, Reset and the mode switch, the text of every table, and the cycle numbers the demo engine produces.

How to build and start the window is in section 5.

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
| `m6_step_through_pdf_example.txt` | M6 | Next and Previous show matching state through the PDF example | 4 iterations, 26 timing rows, `R1 = 32`; stepping back to cycle 0 and forward again shows the same snapshot at every cycle (cycle numbers follow the stand-in engine, see 3.6) |
| `m6_custom_configuration.txt` | M6 | Every setup input changes what the simulator shows | Run with the defaults and with a second configuration; per-instruction cycles in section 3.6 |
| `m6_register_preload.txt` | M6 | Register values from the Setup tab are shown and used | `R1 = 16`, `F0 = 1.5`, `F2 = 2.25` give `R2 = 24`, `R3 = 12`, `F4 = 3.75`, `F6 = 3.375` |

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
