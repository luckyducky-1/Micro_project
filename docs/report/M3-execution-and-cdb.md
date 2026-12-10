# M3 — Execute, write-back and the cycle engine

This module runs the simulation. It holds the register files, executes issued instructions, sends results over the common data bus (CDB), drives every stage once per cycle, and records the timing table and a snapshot of the whole machine after every cycle.

## 1. Order of the stages inside one cycle

Every cycle runs three stages in this order:

1. **Write-back.** One finished result goes on the CDB.
2. **Execute.** Instructions whose operands are ready start; running ones count down; finished ones compute their result.
3. **Issue.** The next instruction goes into a free reservation station or buffer (M2's issue stage).

What this order means in practice:

- A value written on the bus in cycle *t* is used by a waiting instruction from cycle *t + 1*, never in the same cycle. The execute stage remembers which stations received an operand during this cycle's write-back and does not start them until the next cycle.
- An instruction issued in cycle *t* can start executing in *t + 1* at the earliest, because execute runs before issue.
- A station freed by write-back in cycle *t* can take a new instruction in the same cycle *t*, because issue runs last.
- A branch that finishes executing in cycle *t* is resolved before issue runs in cycle *t*, so the correct next instruction can issue in that same cycle.

## 2. Execute stage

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

## 3. CDB conflicts: which result goes first

There is one CDB, so only one result can be written per cycle. When several instructions have finished and are waiting, **the oldest instruction wins**: the one that was issued first. The others keep their stations and try again next cycle, under the same rule.

We chose this rule because:

- it follows program order, which is also the order you use when tracing by hand, so timing tables are easy to check;
- no result waits forever, because every waiting result eventually becomes the oldest one;
- older instructions are usually the ones younger instructions depend on, so writing them first tends to unblock more work;
- the station type plays no part, so integer results are never always beaten by FP results (or the other way round).

**Example** (`tests/m3_same_cycle_finish.txt`). `ADD.D F2, F4, F6` issues in cycle 1 and runs in cycles 2–3. `ADDI R2, R1, #8` issues in cycle 2 and runs in cycle 3. Both finish in cycle 3. In cycle 4 the bus takes `ADD.D`, which was issued first, and `ADDI` waits. `ADDI` writes back in cycle 5, so the `SUBI` that needs `R2` starts in cycle 6, not 5.

## 4. What the winning result does

1. Every busy reservation station, load buffer and store buffer whose `Qj` or `Qk` holds the winner's tag takes the value, and that `Q` field is cleared.
2. The register status table decides which registers take the value. A register is written only if it is still waiting for this tag. If a younger instruction has renamed the register since (WAW), the older result does not overwrite it. M2's `BranchUnit.onCdbBroadcast` does this check, so the register status copies saved at branches stay correct too.
3. The winner's station is freed.

## 5. Register files

There are 32 integer registers (`R0`–`R31`) and 32 floating-point registers (`F0`–`F31`). They start with the values the user enters on the Setup screen (zero by default). `R0` is always 0: a value given for it is ignored, and writes to it are dropped. The issue stage reads ready operands from here, and the CDB writes results here by register name.

## 6. Cycle engine, timing table and snapshots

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

## 7. Code structure

| Class | Package | What it does |
|---|---|---|
| `TomasuloEngine` | `tomasulo.engine` | Runs the three stages each cycle, keeps the timing table, builds snapshots |
| `ExecutionUnit` | `tomasulo.execution` | Execute stage and the CDB (`execute`, `writeBack`), with the timing of each instruction |
| `RegisterFile` | `tomasulo.execution` | The integer and FP register files |

## 8. Tests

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

**Test programs.** The cycle numbers were traced by hand, written into `tests/NAME.expected`, and checked automatically with `TestRunner`. It also checks M1's hand-traced Tomasulo table for `m1_mode_comparison`, which matches. Default settings are used unless the `.expected` file says otherwise.

| Program | What it checks | Expected result |
|---|---|---|
| `tests/m3_same_cycle_finish.txt` | Two instructions finish in the same cycle, twice (cycles 3 and 6) | The older one writes back first each time: write-backs in 4, 5, 7, 8. Final `F2 = 8`, `R2 = 24`, `F10 = 2`, `R3 = 20` |
| `tests/m3_long_div_chain.txt` | Instructions that depend on a 40-cycle `DIV.D` wait for it | `DIV.D` 2–41, written in 42; `ADD.D` starts in 43; `MUL.D` starts in 46 and writes back in 56; the independent `SUB.D` finishes by cycle 7. Final `F2 = 3`, `F8 = 4`, `F12 = 12`, `F14 = -2` |
| `tests/m3_integer_chain.txt` | `ADDI`/`SUBI` results feed later instructions and a branch | The loop runs twice. The predictor starts at strongly taken, so the first guess is right and the second (loop exit) is wrong, but each branch resolves before anything issues after it. Final `R1 = 0`, `R2 = 10`, `R3 = 9`; ends in cycle 11 |
