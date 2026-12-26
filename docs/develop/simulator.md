# The simulated printer

Nobody needs a printer to work on this project, and no test may use one. The module `sim` takes its place. It is also
what `--demo` shows.

It was written from [what is known about the protocol](../research/03-protocol-mqtt.md), not from a recording of an A1
mini. So a passing test says that the tool does what the documents say, not that a printer agrees.

## Try it

```
$ bambu status --demo=runout --field state
PAUSE
$ bambu status --demo=idle --field state
IDLE
```

The scenarios are `benchy`, `idle`, `runout`, `first-layer-fail`, `flaky-wifi`, `monitor-only` and `legacy-firmware`; a
wrong name lists them, too. A command joins at the moment that a scenario is about; for `benchy` that is half an hour
into the print. The dashboard begins there as well. Every command starts a new printer, so nothing
is left of the last one.

`bambu sim serve` runs the same printer as a server on 127.0.0.1, with TLS, MQTT and FTPS, and lives until `Ctrl+C`. It
prints a profile. With that in `profiles.d`, `bambu -p sim status` takes the same way as with a real printer.

## The parts

| Class | What it is |
|---|---|
| `Scenario` | a name and a list of steps: heat, print to layer 97, take out a spool, pause |
| `SimMachine` | plays the steps second by second and keeps the status document |
| `SimCommands` | answers commands, and refuses a field of the wrong type |
| `SimPrinter` | both together, with reports as a printer sends them: first all, then what has changed |
| `SimClock` | the time; it stands still until a test moves it, or runs as fast as you like |
| `SimConnector` | the printer as `core` sees one: status, commands and files, without a network |
| `SimServer` | the same behind real servers on 127.0.0.1 |
| `Recorder`, `Replay` | write down what a printer reports, and play it |

The same scenario, seed and requests always give the same bytes, however the clock is moved. `DeterminismSpec` holds
that. Golden files and the pictures of the dashboard depend on it.

## In a test

```
val clock     = SimClock()
val simulator = SimConnector(Scenarios.benchy, clock)
clock.advance(30.minutes)     // now it prints
```

In most tests `Shell` (command line) and `TuiRig` (dashboard) do this for you. `inject` lets something happen in the
middle: `rig.simulator.inject(Step.Disconnect(5.seconds))`.

## Recordings

`bambu mqtt dump --record session.jsonl` writes down what the printer reports, without serial number, access code,
addresses and account. `bambu status --replay session.jsonl` plays it. A replay takes no commands. Names of jobs stay in
unless you add `--redact-names`. Read a recording before you give it to anybody.
