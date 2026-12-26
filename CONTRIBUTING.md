# Contributing

Thank you for looking. You need no printer: everything is developed and tested with a simulated one.

For something larger, or a new command, please open an issue first, so that nobody works in vain. By taking part you
accept the [code of conduct](CODE_OF_CONDUCT.md).

## Two rules without exceptions

1. **No test, script or default talks to a real printer or searches the network.** Tests use the simulator, or servers
   on 127.0.0.1. If you try a change with your own printer, do it by hand and say so in the pull request.
2. **No access code, serial number or address** in code, tests, pictures, commits or issues. Write `<ACCESS_CODE>`,
   `<SERIAL>` and `<PRINTER_IP>`. The simulator's serial number is `03SIM0000000000`.

## Build and run

You need Linux, `git`, `curl` and `python3`. The build tool, `./mill`, fetches itself and the Java it needs. To start the
finished jar, as some of the checks do, you need Java 25 as `java`, too.

```
./mill __.compile
./mill __.test
./mill app.run tui --demo                    # the dashboard with a simulated printer
./mill app.run status --demo=runout          # any command, here with an empty spool
./mill core.test.testOnly '*ReportDocumentSpec'    # one test class
```

`bambu` **without** `--demo` connects to the printer in your settings, if you have one there.

For real connections within your computer, `bambu sim serve` runs the simulated printer as a server on 127.0.0.1.

## Before you send a pull request

These must pass; CI runs them as well:

```
./mill mill.scalalib.scalafmt/checkFormatAll    # to fix a module: ./mill core.reformat + core.test.reformat
./mill __.fix --check                           # to fix: ./mill __.fix
./mill __.compile
./mill __.test
scripts/check-boundaries.sh
scripts/check-docs.sh
scripts/check-snapshots.sh                      # to draw the pictures anew: scripts/capture-snapshots.sh
./mill desktop.writeAssembly && scripts/check-examples.py --jar dist/bambu.jar    # runs the examples of the guide
```

- A fixed bug has a test that failed before.
- The [website](https://worxbend.github.io/bambu-a1-mini-ctl/) is made of `docs/guide/`, `docs/develop/` and `site/`. To
  see a change: `pip install -r site/requirements.txt` in a Python environment of its own, `scripts/build-site.py`,
  `scripts/check-site.py`, then `python3 -m http.server --bind 127.0.0.1 --directory dist/site`.
- Tests do not sleep; they move a simulated clock (`SimClock`, `ManualTicker`).
- What people read is held by golden files. `BAMBU_GOLDEN_UPDATE=1 ./mill __.test` writes those of the command line
  anew, `GLYPHORA_GOLDEN_UPDATE=$PWD/tui/test/resources ./mill tui.test` those of the dashboard; run `./mill shutdown`
  before, because a running build does not see new variables. Read every changed file before you commit it.
- An example in the guide that begins with `$ ` shows its output, and `scripts/check-examples.py` compares it. A line
  `...` stands for lines that are left out.
- One topic is one small commit. The subject says in plain words what is different now.
- What a user notices gets a line in [CHANGELOG.md](CHANGELOG.md).

## Where things are

| Module | Holds |
|---|---|
| `core` | the model of the printer, commands, safety checks, the session, the 3MF reader |
| `protocol` | the connections: TLS, MQTT, FTPS |
| `config` | settings, printers, access codes |
| `sim` | the simulated printer |
| `uikit` | colours, symbols and views that both faces use |
| `cli`, `tui` | the command line and the dashboard |
| `app`, `desktop`, `native` | the programs made of them |

`scripts/check-boundaries.sh` holds who may use whom. Three things to know:

- **Safety is decided in `core` only.** The command line and the dashboard ask `CommandGuard`, show the question that it
  returns, and send what it has approved. They have no rules of their own.
- **An expected failure is a value**, `Either[BambuError, A]`, not an exception.
- **The protocol is not guessed.** What is known is in [docs/research](docs/research), with its source.

## Read next

| You want to | See |
|---|---|
| know where to look in the code | [A tour of the code](docs/develop/architecture.md) |
| add a command, a screen, a scenario or a fixture | [Adding things](docs/develop/extending.md) |
| know what stands in for the printer | [The simulated printer](docs/develop/simulator.md) |
| take a new version of a library or a tool | [New versions](docs/develop/updating.md) |
| know how a release is made | [Releasing](docs/develop/release.md) |

The design documents are long; look for the section that you need. [docs/README.md](docs/README.md) says which document
decides what. When code and document disagree, please repair both in one commit.
