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

You need Linux, `git`, `curl` and `python3`. The build tool, `./mill`, fetches itself and the Java it needs.

```
./mill __.compile
./mill __.test
./mill app.run tui --demo                    # the dashboard with a simulated printer
./mill app.run status --demo=runout          # any command; --demo=? lists the situations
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
```

- A fixed bug has a test that failed before.
- The [website](https://worxbend.github.io/bambu-a1-mini-ctl/) is made of `docs/guide/` and `site/`. To see a change:
  `pip install -r site/requirements.txt` in a Python environment of its own, `scripts/build-site.py`,
  `scripts/check-site.py`, then `python3 -m http.server --bind 127.0.0.1 --directory dist/site`.
- Tests do not sleep; they move a simulated clock (`SimClock`, `ManualTicker`).
- What people read is held by golden files. `BAMBU_GOLDEN_UPDATE=1 ./mill __.test` writes those of the command line
  anew, `GLYPHORA_GOLDEN_UPDATE=$PWD/tui/test/resources ./mill tui.test` those of the dashboard; run `./mill shutdown`
  before, because a running build does not see new variables. Read every changed file before you commit it.
- One topic is one small commit. The subject says in plain words what is different now.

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

## Add a command

`PauseCmd` is a small example, `LightCmd` one with arguments.

1. If it sends something new to the printer: add it to `Command`, `CommandCatalog` and `CommandEncoder` in
   `core/src/io/worxbend/bambu/core/command`, and teach the simulator to answer.
2. Write the command in `cli/src/io/worxbend/bambu/cli/commands`. One that changes the printer extends `ActionCommand`
   and names its `core` commands, so that the help and the tests of the safety rules see it.
3. Add it to the list in `Cli.scala`, to [docs/design/commands.tsv](docs/design/commands.tsv) and to
   [docs/design/20-cli.md](docs/design/20-cli.md). If it has JSON output, add a schema in `cli/test/resources/schema`.
4. Test it with `Shell`, as `JobControlSpec` and `SpeedLightSpec` do: output, exit code, `--json` and `--dry-run`.

## Add a screen

`LogScreen` is a small example.

1. Add it to `ScreenId`, and its name to `Screens` in `TuiCmd.scala`.
2. Write the view in `tui/src/io/worxbend/bambu/tui/screens`. It only reads the state. What changes the state, or talks
   to the session, is in `Update`; keys are in `Keymap`.
3. Use the colours and symbols of `uikit`. The screen must also work in 40x10, without colours and with `--ascii`.
4. Test it with `TuiRig` and golden files, and add a picture to `SnapshotMain`.
5. Describe it in [docs/design/30-tui.md](docs/design/30-tui.md).

The design documents are long; look for the section that you need. [docs/README.md](docs/README.md) says which document
decides what. When code and document disagree, please repair both in one commit.
