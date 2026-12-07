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
| `src/tomasulo/` | Source: `parser`, `pipeline`, `issue`, `execution`, `stations`, `memory`, `api`, `gui`, `demo`, `testing` |
| `test/tomasulo/` | Test classes, one `main` each, run by the build script |
| `tests/` | MIPS test programs, some with `.expected` results |
| `docs/` | `INTERFACES.md` and the team report in `docs/report/` |

The regular pipeline mode is real (`tomasulo.pipeline`), and the shared parser is `tomasulo.parser.ProgramParser`. For Tomasulo mode the GUI currently runs on a stand-in engine (`tomasulo.demo.DemoEngine`). The real cycle engine plugs in without GUI changes: start the app with `-Dtomasulo.engine=<class name>` for any class that implements `tomasulo.api.SimulationEngine`.
