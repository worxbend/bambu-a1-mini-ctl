# Adding things

Each list names the places in the order in which they are easiest to do. If you miss one, a test or the compiler tells
you. [CONTRIBUTING](../../CONTRIBUTING.md) has the checks to run and how to update golden files.

## A command

`PauseCmd` is a small example, `LightCmd` one with arguments.

1. **Only if it sends something new to the printer:** add it to `Command`, `CommandCatalog` and `CommandEncoder` in
   `core/src/io/worxbend/bambu/core/command`, and an example of it to `CommandSamples` in the tests. The catalog says how
   careful the tool must be with it. In `SimCommands` give the simulator an answer, and the types of the fields in
   `Fields`. The JSON comes from [the research](../research/03-protocol-mqtt.md), with its source; it is never guessed.
2. **The command itself** goes to `cli/src/io/worxbend/bambu/cli/commands`. One that changes the printer extends
   `ActionCommand` and names its `core` commands, so that the help and the tests of the safety rules see it.
3. **Make it known:** in the list in `Cli.scala`, in [commands.tsv](../design/commands.tsv) and in
   [20-cli](../design/20-cli.md).
4. **Test it** with `Shell`, as `JobControlSpec` and `SpeedLightSpec` do: output, exit code, `--json` and `--dry-run`.
   JSON output has a schema in `cli/test/resources/schema`.
5. **Help:** the golden file of its help text appears when you update the golden files. Add its name to `REFERENCE` in
   `scripts/build-site.py`. Website and manual page follow from that.
6. **Guide:** a row in [Commands](../guide/commands.md), and an example where it belongs.

## A screen

`LogScreen` is a small example.

1. Add it to `ScreenId`, and its name to `Screens` in `TuiCmd.scala`. The compiler then shows where a case is missing.
2. Write the view in `tui/src/io/worxbend/bambu/tui/screens`. It only reads the state. What changes the state, or talks
   to the session, is in `Update`; keys are in `Keymap`.
3. Use the colours and symbols of `uikit`. The screen must also work in 40x10, without colours and with `--ascii`.
4. Test it with `TuiRig` and golden files, and add a picture to `SnapshotMain`.
5. Describe it in [30-tui](../design/30-tui.md). The page [Keys](../guide/keys.md) is written by `KeyReferenceSpec`:
   `BAMBU_GOLDEN_UPDATE=1 ./mill tui.test.testOnly '*KeyReferenceSpec'`.

## A scenario

A scenario is worth it when people want to see it with `--demo`. For one test, `inject` or a `Scenario` in the test is
enough.

1. Write it in `Scenarios.scala` from the steps in `Scenario.scala`, and add it to `all`. `cue` is the moment that it is
   about. `runout` is a good example: prepare, print 97 layers, take the spool out, pause.
2. Add it to the table in [10-architecture, section 13.2](../design/10-architecture.md#132-scenarios-and-replay).
3. Say what must happen in `ScenariosSpec`. That it always plays in the same way is tested for all of them.

Codes for errors and stages come from the research. If it is not known what an A1 mini sends, write UNVERIFIED beside it.

## A fixture

Reports of a printer are in `core/test/resources/fixtures`. [Its README](../../core/test/resources/fixtures/README.md)
says where each comes from.

1. Take only what is redacted: `bambu mqtt dump --record FILE --redact-names` does it. Then read the file yourself.
   Serial number, access code, address, network name, account and job names must be gone.
2. Put a single report into `reports/`, a recording into `streams/`. `StreamReplaySpec` replays every recording there.
3. Write its origin and licence into the README of the fixtures.
4. `scripts/check-boundaries.sh` looks for forgotten secrets. It knows only the common shapes.

A recording of a real A1 mini would help this project more than anything else.
