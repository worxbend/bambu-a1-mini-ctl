# A tour of the code

For people who want to change something. [How it works](../guide/architecture.md) is the short version for users;
[10-architecture](../design/10-architecture.md) has every type and reason. This page shows where to look.

## Modules

```
 desktop, native        programs: a jar, a native binary
        │
       app              Main puts the rest together and ends the process
   ┌────┴────┐
  cli       tui         the two faces; they do not know each other
   │         │
   ├──────►uikit        colours, symbols and views for both
   ├─ config            settings, printers, access codes
   ├─ protocol          TLS, MQTT, FTPS
   └─ sim               the simulated printer

  core                  below all of them: model, commands, safety,
                        session, 3MF reader
```

`scripts/check-boundaries.sh` holds who may import what. So `core` knows neither MQTT nor a terminal, and `tui` cannot
open a connection.

## The way of a report

```
printer ── JSON ──► MqttPort
                       │
                  SessionLoop        one thread owns the state of the printer
                  ReportDocument     merges the changes into the document
                  Projector          makes a typed PrinterState of it
                  Differ             says what has changed: PrinterEvents
                       │
                    EventHub
              ┌────────┴────────┐
          StateFeed        RenderBridge
          cli: prints      tui: Update writes signals, the screen follows
```

The packages are `core.report`, `core.session` and `core.event`. `SessionLoop` starts with the connection, `Projector`
is the best place to see what a printer reports.

## The way of a command

```
PauseCmd, or a key ──► Command.Pause
                  │
        CommandGuard.evaluate     CommandCatalog knows the rules for it
                  ├─ refused      a BambuError with a hint
                  ├─ must ask     a ConfirmRequest, which the face shows
                  └─ Approved     only core can make one
                         │
        PrinterSession.send       checks again; CommandEncoder writes JSON
                         │
        PendingAcks, CommandGoal  wait for the reply and for the effect
                         │
                  CommandOutcome
```

A face has no safety rules of its own. If one is missing, it belongs in `DefaultCommandGuard` or `CommandCatalog`.

## Threads

- **One thread per session** owns the state of the printer. Everybody else sends it messages. The thread of the MQTT
  library only puts messages into its queue.
- **Whatever may block** (files, sending, connecting) runs on `core.session.Io`, on virtual threads.
- **One thread draws** the dashboard. `RenderBridge` carries events to it. A view only reads signals; `Update` writes
  them.

## Errors

What can be expected to fail returns `Either[BambuError, A]`. The kind of the error gives the exit code, and `Errors` in
`cli` gives the words. An exception that reaches `Main` is a bug and says so.

## Tests

| What | Held by |
|---|---|
| JSON that is sent, safety rules, events | golden files in `core/test/resources/fixtures/golden` |
| output and help of every command | golden files in `cli/test/resources/fixtures/golden` |
| JSON output | the schemas in `cli/test/resources/schema` |
| screens | golden frames in `tui/test/resources`, and the pictures in `docs/assets` |
| the encrypted connections | servers on 127.0.0.1, in `protocol/test` |
| the finished program | `scripts/smoke-cli.sh`, `scripts/smoke-pty.py` |
| the examples in the guide | `scripts/check-examples.py` |

`Shell` runs a command line in a test, `TuiRig` a whole dashboard, both beside [the simulated printer](simulator.md).
Tests do not sleep: they move its clock.

## Read on

- [Adding things](extending.md): a command, a screen, a scenario, a fixture
- [The simulated printer](simulator.md)
- [New versions of libraries and tools](updating.md)
- [Releasing](release.md)
- [CONTRIBUTING](../../CONTRIBUTING.md): building, checks, rules
