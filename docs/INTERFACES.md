# Shared interfaces

Public methods each module exposes to the others. Code against these signatures; if you need a change, ask the owner before editing their package.

## M1 — Parser, ISA table and regular pipeline (`tomasulo.parser`, `tomasulo.pipeline`)

Status: implemented and tested.

```java
ParsedProgram ProgramParser.parse(String text)      // throws ParseException (a SimulationException) listing every error with its line
ParsedProgram: List<Instruction> getInstructions(), Map<String,Integer> getLabels(), List<Integer> getSourceLines()
                // labels map to an instruction index: pass them to InstructionQueue(program, labels, capacity)

IsaTable.Entry IsaTable.lookup(String opcode)       // null if not supported
Entry: getStationType(), getFormat(), getDataSizeBytes(), latency(SimConfig), isLoad/isStore/isMemory/isBranch, writesRegister(), syntax()

new RegularPipelineEngine()                          // SimulationEngine for SimMode.REGULAR_PIPELINE
new ModeEngine(tomasuloEngine)                       // the GUI's engine: picks the engine by SimMode
new RegularPipelineRunner().run(config, text)        // TestRunner.ProgramRunner: timing table of the regular pipeline
```

SimulationSnapshot.getMemory()                       // copy of the data memory for that cycle, null if the engine does not provide it (M6 reads it; M3 can fill it the same way: builder.memory(memory.copy()))
```

The regular pipeline starts from `Memory.withInitialData(config.getMemorySize())` (M5's ten doubles); a memory smaller than 80 bytes is rejected with a `SimulationException`.

The regular pipeline starts from `Memory.withInitialData(config.getMemorySize())` (M5's ten doubles); a memory smaller than 80 bytes is rejected with a `SimulationException`. Every snapshot of the regular pipeline carries a copy of the memory: `SimulationSnapshot.getMemory()` (null if an engine does not provide it). M6 reads it for the memory view; M3 can fill it the same way with `builder.memory(memory.copy())`.

Rules of the regular pipeline: `docs/report/M1-parser-and-pipeline.md`. M3: when the real cycle engine exists, give it to `ModeEngine` (or the `-Dtomasulo.engine` property) and parse with `ProgramParser` instead of a private parser.

## M5 — Memory hierarchy (`tomasulo.memory`)

Status: everything below is implemented and tested.

### SimConfig — every user input

```java
SimConfig config = new SimConfig();     // defaults from the lectures, already valid
List<String> errors = config.validate(); // empty = OK; otherwise show the messages to the user
```

| Group | Getter / setter pair (`getX()` / `setX(int)`) | Default |
|---|---|---|
| Latencies (cycles) | `FpAddLatency` (ADD/SUB .D/.S), `FpMulLatency`, `FpDivLatency`, `IntAluLatency` (ADDI/SUBI), `BranchLatency`, `LoadLatency`, `StoreLatency` | 2, 10, 40, 1, 1, 0, 0 |
| Station / buffer sizes | `FpAddStations`, `FpMulDivStations`, `IntegerStations`, `LoadBuffers`, `StoreBuffers` | 3, 2, 2, 3, 3 |
| Cache and memory | `CacheSize`, `BlockSize` (bytes), `CacheHitLatency`, `CacheMissPenalty` (cycles), `MemorySize` (bytes) | 64, 16, 1, 10, 1024 |
| Registers | `getIntRegister(i)` / `setIntRegister(i, long)`, `getFpRegister(i)` / `setFpRegister(i, double)`, `i` in 0..31 | all 0 |

The station sizes are in the same order as M4's `StationGroups` constructor:

```java
new StationGroups(config.getFpAddStations(), config.getFpMulDivStations(),
                  config.getIntegerStations(), config.getLoadBuffers(), config.getStoreBuffers());
```

### Memory — byte-addressable data

```java
Memory(int sizeBytes)
int    readInt(int address)     void writeInt(int address, int value)        // LW / SW, 4 bytes
long   readLong(int address)    void writeLong(int address, long value)      // LD / SD, 8 bytes
float  readFloat(int address)   void writeFloat(int address, float value)    // L.S / S.S, 4 bytes
double readDouble(int address)  void writeDouble(int address, double value)  // L.D / S.D, 8 bytes
byte   getByte(int address)     // for the GUI
int    size()
void   preloadDoubles(int startAddress, double... values)  // consecutive 8-byte doubles, for test setup
Memory copy()                   // deep copy for cycle snapshots (Phase 6)
```

Little-endian. An out-of-range address throws `IllegalArgumentException` with the address in the message.

### Cache — timing only, never data

```java
Cache(SimConfig config)
AccessResult access(int address, int sizeBytes, boolean isWrite, int cycle)
List<CacheLine> getLines()      // read-only, for the GUI cache table
int getHits()
int getMisses()
Cache copy()                    // deep copy for cycle snapshots

AccessResult: boolean isHit(), int getCycles(), int getMissCount()
CacheLine:    boolean isValid(), int getBlockNumber(), int getLastUsedCycle(),
              int getFirstAddress(), int getLastAddress()
```

How a load or store uses it (M4 in the load/store buffers, M1 in the regular pipeline):

1. When the access reaches memory, call `cache.access(address, size, isWrite, currentCycle)` exactly once.
2. The access takes `result.getCycles()` cycles.
3. Then read the value from `Memory` (load) or write it to `Memory` (store).

Policies: fully associative, starts empty, LRU replacement, write-through, write-allocate. Cost = hit latency + one miss penalty per missing block; an access that crosses a block boundary checks every block it touches. A block counts as present from the cycle its miss starts. `getHits()` and `getMisses()` count block lookups, so an access that touches two blocks adds 2 to their sum.

Addresses are `int`. `LoadStoreBuffer.effectiveAddress()` returns `Long`, so cast with `(int)` when calling the cache.

### Open questions for the team

- **Load/store latency vs. cache cost (M4, M3). Decided:** a load or store takes `LoadLatency`/`StoreLatency` (the address calculation, 0 by default, 0 allowed) plus the cache cycles. With the defaults this is the cache time alone, as in lecture 13.
- **Latency for integer ADD/SUB or BEQ** if the parser supports them (M1). Right now they share `IntAluLatency` / `BranchLatency`.

## M2 — Issue & Branches (`tomasulo.issue`)

Status: implemented and tested. Also exposed public getters/setters and `issueOrder` on `ReservationStation` / `LoadStoreBuffer` (backwards-compatible with M4's existing package-private fields).

### InstructionQueue — PC, labels and fetched queue

```java
InstructionQueue(List<Instruction> program)
InstructionQueue(List<Instruction> program, Map<String, Integer> labels, int capacity)
FetchedInstruction fetchNext()
void fill()
FetchedInstruction peek()
FetchedInstruction dequeue()
void redirectPc(int newPc)        // flushes queued items and sets PC
int resolveLabel(String label)
List<String> formatQueue()        // for SimulationSnapshot.getQueue()
InstructionQueue copy()
```

### RegisterStatusTable — renaming (Qi)

```java
String getStatus(String regName)
void setStatus(String regName, String stationTag)     // ignores R0
boolean clearIfMatches(String regName, String tag)
List<String> clearByTag(String stationTag)            // WAW-safe CDB clear
void restoreFrom(RegisterStatusTable checkpoint)
String[] toIntStatusArray()                           // 32 entries, "" if ready
String[] toFpStatusArray()                            // 32 entries, "" if ready
RegisterStatusTable copy()
```

### IssueStage — issuing into M4's StationGroups

```java
IssueResult tryIssue(InstructionQueue queue, StationGroups stations,
                     RegisterStatusTable regStatus, RegisterFileView regFile,
                     BranchUnit branchUnit)
IssueStage copy()
```

### BranchPredictor & BranchUnit — 2-bit prediction, execution gate, flush

```java
// 2-bit saturating predictor (default initial state: STRONGLY_TAKEN / 11)
boolean predict(int branchPc)
State update(int branchPc, boolean actuallyTaken)

// Branch evaluation, speculation guard, CDB checkpoint sync, and flush/recovery
static boolean evaluate(String opcode, Number vj, Number vk)   // BNE / BEQ
boolean canExecute(long issueOrder)                            // M3 calls before starting execution
boolean canExecute(ReservationStation station)
List<String> onCdbBroadcast(String tag, RegisterStatusTable liveRegStatus)
BranchResolution resolveBranch(String branchStationTag, boolean actuallyTaken,
                               StationGroups stations, RegisterStatusTable liveRegStatus,
                               InstructionQueue queue)
BranchUnit copy()
```

## M3 — Execute, write-back and engine (`tomasulo.engine`, `tomasulo.execution`)

Status: implemented and tested.

### TomasuloEngine — the cycle engine (implements `SimulationEngine`)

```java
new TomasuloEngine()                       // public no-argument constructor
void load(SimConfig config, String programText, SimMode mode)   // parses with ProgramParser; SimulationException if bad
SimulationSnapshot snapshot()              // cycle 0 right after load
SimulationSnapshot step()                  // one cycle: write-back, then execute, then issue
boolean isFinished()
```

To use it in the window: `java -Dtomasulo.engine=tomasulo.engine.TomasuloEngine tomasulo.gui.TomasuloApp`, or return `new TomasuloEngine()` from `TomasuloApp.createTomasuloEngine()`. `ModeEngine` already sends regular-pipeline mode to M1's engine.

Snapshot contents: one timing row per issued instruction and loop iteration (flushed instructions are removed), the five station groups (`A` is the effective address once known, "Left" is the execute cycles left), up to 8 queued instructions, both register files with their `Qi` tags, the bus value and the tags that lost the bus, a copy of the cache, and event sentences.

### ExecutionUnit — execute and write-back stages

```java
ExecutionUnit(SimConfig config)
BusResult writeBack(int cycle, StationGroups, RegisterStatusTable, BranchUnit, RegisterWriter)   // null if nothing ready
BranchResolution execute(int cycle, StationGroups, RegisterStatusTable, BranchUnit,
                         InstructionQueue, Cache, Memory)                                   // non-null when a branch finished
Integer cyclesLeft(String stationTag)      // null if not started
Timing  timing(long issueOrder)            // execStart, execEnd, writeBack (null = not yet / never)
```

- Bus rule: the oldest instruction (smallest issue order) wins; the others wait a cycle.
- Loads and stores take the cycles `Cache.access` returns (only the cache cycles, as in lecture 13). Stores and branches never use the bus.
- Branch outcomes go to `BranchUnit.resolveBranch` as soon as the branch finishes executing.

### RegisterFile — FP and integer registers

```java
RegisterFile(SimConfig config)             // preloaded with the user's values; R0 is always 0
long getIntRegister(int i)   double getFpRegister(int i)     // implements RegisterFileView (M2)
void write(String register, Number value)                    // "R3" or "F2", used by the CDB
long[] intValues()   double[] fpValues()   RegisterFile copy()
```

### TestRunner — checks a program against a hand-traced table

```java
new TestRunner(new RegularPipelineRunner(new TomasuloEngine(), SimMode.TOMASULO)).runAll(Paths.get("tests"));
```

Runs every `tests/NAME.txt` that has a `NAME.expected` next to it (so `NAME.regular.expected` files are skipped). The format is in `docs/report/M3-execution-and-cdb.md`.
