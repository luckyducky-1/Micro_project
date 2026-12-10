# M1 — Parser, ISA table and regular pipeline

This part turns the user's text file into instructions every other module can use, and adds the second mode of the simulator: a regular (in-order) pipeline that runs the same program with the same latencies and the same cache, so its results can be compared with Tomasulo.

## 1. Parsing approach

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

## 2. ISA table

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

## 3. The regular pipeline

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

## 4. Code

| Class | Package | Job |
|---|---|---|
| `IsaTable` | `tomasulo.parser` | the ISA table |
| `ProgramParser`, `ParsedProgram`, `ParseException` | `tomasulo.parser` | text → instructions, labels, line-numbered errors |
| `RegularPipelineEngine` | `tomasulo.pipeline` | the in-order mode |
| `RegularPipelineRunner` | `tomasulo.pipeline` | run to the end, timing table for `TestRunner` |
| `ModeEngine` | `tomasulo.pipeline` | the GUI's mode switch picks the engine |

## 5. Tests

Unit tests: `ProgramParserTest` (every opcode and format, labels, comments, each error message) and `ModeComparisonTest` and `RegularPipelineEngineTest` (RAW stall, pipelined `DIV.D`, forwarding of ALU and load results, in-order write-back, branch stall, memory port, store-then-load values, single/double precision, operands read at start, stepping, rejected input). Test programs, with the expected result written by hand before the run:

| Program | What it checks | Expected |
|---|---|---|
| `tests/m1_pdf_example.txt` | the project's example loop runs end to end (4 iterations) | `m1_pdf_example.regular.expected`, ends in cycle 90 |
| `tests/m1_bad_input.txt` | wrong opcode, missing operand, missing label, bad operands: each reported with its line | `m1_bad_input.errors` |
| `tests/m1_mode_comparison.txt` | the same code takes more cycles in the regular pipeline | `m1_mode_comparison.regular.expected` (26 cycles) and `m1_mode_comparison.expected` (Tomasulo, 24 cycles); `ModeComparisonTest` also checks that both modes end with the same registers and memory |

The regular tables use the `.regular.expected` name so that `TestRunner.runAll`, which runs every `NAME.expected` with the Tomasulo engine, does not pick them up. The Tomasulo table for `m1_mode_comparison` is checked against M3's cycle engine (by `TomasuloEngineTest`) and matches it cycle for cycle.
