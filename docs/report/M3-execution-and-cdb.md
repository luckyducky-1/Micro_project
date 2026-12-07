# M3 — Execution and the common data bus

This part covers what happens to an instruction after it is issued: it waits for its operands, executes for its latency, and puts its result on the common data bus (CDB). It also includes the test runner we use to check whole programs against hand-traced timing tables.

## 1. Order inside a cycle

Each cycle the loop runs write-back first, then execute, then issue. A value that goes on the bus in cycle *t* can be used by a waiting instruction from cycle *t + 1*, never in the same cycle. The execute stage keeps a list of the stations that received an operand during this cycle's write-back and does not start them until the next cycle.

## 2. Execute stage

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

## 3. CDB conflicts: which result goes first

Only one result can use the bus per cycle. When several instructions have finished and are waiting, **the oldest instruction goes first**, meaning the one with the smallest issue order (the one that was issued earliest). The others keep their stations, stay finished, and try again next cycle; the same rule applies again then.

We picked this rule because:

- it follows program order, which is also the order you trace by hand, so the timing tables are easy to check;
- nothing waits forever: every waiting result eventually becomes the oldest one waiting;
- older instructions are usually the ones that younger instructions depend on, so freeing them first tends to unblock more work;
- the station type does not matter, so an integer result is not always beaten by an FP one (or the other way round).

Example (`tests/m3_same_cycle_finish.txt`): `ADD.D F2, F4, F6` issues in cycle 1 and runs 2–3; `ADDI R2, R1, #8` issues in cycle 2 and runs 3–3. Both finish in cycle 3. In cycle 4 the bus takes `ADD.D` (issued first) and `ADDI` waits; `ADDI` writes back in cycle 5. The `SUBI` that needs `R2` therefore starts in cycle 6, not 5.

## 4. What the winning result does

1. Every busy reservation station, load buffer and store buffer whose `Qj` or `Qk` holds the winner's tag gets the value, and that `Q` field is cleared.
2. The register status table is checked through `BranchUnit.onCdbBroadcast`. A register is written only if it is still waiting for this tag. If a younger instruction has since renamed it (WAW), the older result is not written to the register. This call also keeps the register status copies saved at branches up to date.
3. The winner's station is freed, so issue can use it in the same cycle (issue runs after write-back).

## 5. Code

All in `tomasulo.execution.ExecutionUnit`.

| Method | What it does |
|---|---|
| `writeBack(cycle, stations, regStatus, branchUnit, registers)` | The CDB. Returns what went on the bus (tag, value, registers written, tags still waiting) or `null` |
| `execute(cycle, stations, regStatus, branchUnit, queue, cache, memory)` | Starts, counts down and finishes instructions. Returns the branch result if a branch finished |
| `cyclesLeft(tag)` | Cycles left for a station, for the GUI |
| `timing(issueOrder)` | Execute start, execute end and write-back cycles of one instruction, for the timing table |
| `copy()` | Copy for the per-cycle snapshots |

The register file is written through a small `RegisterWriter` interface (`write(register, value)`), so it works with whatever register file class the loop uses.

## 6. Test runner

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

## 7. Tests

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
