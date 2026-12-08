# Micro_project

A Tomasulo algorithm simulator with a Swing GUI, for CSEN 702 Microprocessors.

## Run it

Install a JDK (8 or newer), then from the project root in PowerShell:

```
.\scripts\build-and-test.ps1              build and run every test
.\scripts\build-and-test.ps1 -App         build and open the simulator
```

Pass `-Jdk "C:\path\to\jdk"` if the JDK is not on the PATH or in JAVA_HOME. To start the window by hand after a build, run `java -cp out/classes tomasulo.gui.TomasuloApp`.

On the Setup tab, type a MIPS program or press "Open file..." to load one of the programs in `tests/`. Set the latencies, station sizes and cache values, then press Start.

## Layout

| Folder | Contents |
|---|---|
| `src/tomasulo/` | Source: `parser`, `pipeline`, `issue`, `execution`, `stations`, `memory`, `api`, `gui`, `engine`, `testing` |
| `test/tomasulo/` | Test classes, one `main` each, run by the build script |
| `tests/` | MIPS test programs, some with `.expected` results |
| `docs/` | `INTERFACES.md` and the team report in `docs/report/` |

Tomasulo mode runs on the cycle engine (`tomasulo.engine.TomasuloEngine`), and regular pipeline mode on `tomasulo.pipeline`. Both use the shared parser `tomasulo.parser.ProgramParser`. To try another engine without changing the GUI, start the app with `-Dtomasulo.engine=<class name>` for any class that implements `tomasulo.api.SimulationEngine`.
