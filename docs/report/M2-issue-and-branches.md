# M2 — Issue and Branches

This module handles instruction fetching and the instruction queue, the Tomasulo issue stage with register renaming, 2-bit branch prediction for `BNE` and `BEQ`, and branch misprediction flush and recovery.

## 1. Instruction queue, PC and fetch

`InstructionQueue` holds the program counter (`PC`), a label-to-PC map (for targets such as `LOOP:`), and a FIFO queue of fetched instructions waiting to be issued.

- **Sequential fetch.** Each call to `fetchNext()` fetches the instruction at `PC`, assigns it a 1-based loop iteration number (tracking how many times that `PC` has been fetched), appends it to the queue, and increments `PC` by 1.
- **Looping and PC redirection.** When a branch is predicted taken (or when recovering from a misprediction), `redirectPc(newPc)` discards any speculatively fetched instructions sitting in the queue (rolling back their uncommitted iteration counts) and sets `PC = newPc`. Jumping back to `LOOP` automatically increments the iteration counter for each instruction in the loop body, giving the timing table a distinct row per loop iteration.

## 2. Issue stage and register renaming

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

## 3. 2-bit branch predictor

`BranchPredictor` maintains one 2-bit saturating counter per branch `PC`:

| State | Bits | Prediction | On Taken | On Not Taken |
|---|---|---|---|---|
| `STRONGLY_NOT_TAKEN` | `00` (0) | Not taken | `WEAKLY_NOT_TAKEN` | `STRONGLY_NOT_TAKEN` |
| `WEAKLY_NOT_TAKEN` | `01` (1) | Not taken | `WEAKLY_TAKEN` | `STRONGLY_NOT_TAKEN` |
| `WEAKLY_TAKEN` | `10` (2) | Taken | `STRONGLY_TAKEN` | `WEAKLY_NOT_TAKEN` |
| `STRONGLY_TAKEN` | `11` (3) | Taken | `STRONGLY_TAKEN` | `WEAKLY_TAKEN` |

Counters default to `STRONGLY_TAKEN` (`11`, configurable via constructor). For loop branches, every taken iteration is predicted accurately from the first iteration, and only the final loop exit is mispredicted (stepping `11 -> 10`).

## 4. Branch approach: speculation, misprediction flush, and recovery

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

## 5. Code structure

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

## 6. Tests

**Unit tests** (`test/tomasulo/issue/`, plain Java): `InstructionQueueTest`, `RegisterStatusTableTest`, `BranchPredictorTest`, and `IssueAndFlushTest` cover sequential fetch, loop iteration tracking, PC redirection rollback, `R0` protection, RAW/WAR/WAW renaming, self-referential instructions (`ADDI R1, R1, #8`), load/store issue, structural stalls when stations are full, 2-bit counter saturation, `BNE`/`BEQ` evaluation, speculative execution gating, misprediction flush across station groups, and pre-branch CDB write-back during speculation.

**MIPS test programs** (`tests/`):

| Program | Preloaded values | What it checks | Expected result |
|---|---|---|---|
| `tests/m2_raw_war_waw.txt` | `F0=2, F2=4, F4=6, F6=3, F8=5` | RAW (`F0`), WAR (`F2`), and WAW (`F0`) in one sequence | `SUB.D` (WAR) and second `ADD.D` (WAW) do not stall on `MUL.D`; `ADD.D F6` (RAW) waits for `Mul1` on CDB. Final: `F0=10.0`, `F2=-1.0`, `F6=29.0` |
| `tests/m2_mispredicted_branch.txt` | `R1=0, R2=24, F0=1, F2=2, F4=0` | 3-iteration loop with 2-bit predictor (starts `STRONGLY_TAKEN` / `11`) | Iter 1 and Iter 2 predict taken correctly; Iter 3 mispredicts loop exit as taken (flushes speculative iter 4 `ADD.D`/`ADDI`, counter `11 -> 10`), then executes fall-through `ADD.D F6`; finishes in cycle 15. Final: `R1=24`, `F4=3.0`, `F6=5.0` |
| `tests/m2_full_stations.txt` | `FpAddLatency=4`, `F2=1, F4=2, F6=3, F8=4`, 3 FP Add stations | Structural hazard when all FP add stations are busy | First 3 `ADD.D` instructions issue to `Add1`–`Add3` in cycles 1–3; 4th `ADD.D` stalls in cycles 4–5 (`NO_FREE_STATION`) and issues in cycle 6 when `Add1` frees; finishes in cycle 11. Final: `F0=3.0`, `F10=4.0`, `F12=5.0`, `F14=5.0` |
