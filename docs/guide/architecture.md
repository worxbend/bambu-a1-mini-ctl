# How it works

One program with two faces: the command line and the dashboard. Both are thin. What the printer reports, what a command
means and what is allowed is known in one place, the core.

```
        bambu status, print, ...          bambu tui
                   │                          │
                   └───────────┬──────────────┘
                               ▼
        ┌─ core ───────────────────────────────────────┐
        │  safety checks ──► approved ──► session      │
        │       ▲                           │   ▲      │
        │       └── state of the printer ◄──┼───┘      │
        └───────────────────────────────────┼──────────┘
                               ┌────────────┴───────────┐
                               ▼                        ▼
                  MQTT and FTPS over TLS       simulated printer,
                               │               in the same program
                               ▼
                            A1 mini
```

It runs only while you use it. There is no background service, no server and no account, and it connects to nothing but
the printer.

## From the printer to the screen

The printer sends reports as JSON over MQTT, a local message service that it runs itself. The first is complete, later
ones hold only what has changed. The session merges them into one picture of the printer, gives it types, and tells
everybody who listens what is different. The command line prints that, the dashboard draws it.

Reports are treated as untrusted: their size is limited, unknown values stay unknown, and names cannot send control
characters to your terminal.

## From you to the printer

A face cannot send a command. It hands the command to the safety checks, shows the question that comes back, and gets an
approval if you agree. Only an approval can be sent, and nothing outside the core can make one: the compiler sees to
that. Right before sending, the checks run again with the newest report. [What they check](safety.md)

Files take another way, FTPS, which is file transfer over TLS. `bambu print` compares the size after the upload and then
tells the printer over MQTT to start.

## Whom it trusts

The connection is encrypted. The tool compares the certificate of the printer with the certificate authority of Bambu
Lab and with your serial number. If that does not work, it shows the key once and asks; from then on it accepts only this
key.

## The simulated printer

It is a part of the program, not of the tests only. `--demo` runs it in memory. `bambu sim serve` runs it as a real
server on 127.0.0.1, so that the encrypted connections are tested as well. It heats, prints layers, runs out of filament
and loses its connection, always in the same way.

It was built from the same research as the rest: the protocol is not documented by its maker. What the simulator gets
wrong, the tool gets wrong, too. That is why nothing here claims to work with a real printer yet.

## Built with

Scala 3 on Java 25, [picocli](https://picocli.info) for the command line,
[Glyphora](https://github.com/worxbend/glyphora) for the dashboard, Eclipse Paho for MQTT and Apache Commons Net for FTPS.
GraalVM turns it into a native binary that starts at once.

## Read more

- [A tour of the code](../develop/architecture.md): modules, threads, and where to look
- [CONTRIBUTING](../../CONTRIBUTING.md): building, checks, rules
- [Architecture](../design/10-architecture.md): every type, rule and decision, with reasons
- [The MQTT protocol](../research/03-protocol-mqtt.md) and [files, camera and discovery](../research/04-protocol-files-camera-discovery.md):
  what is known, and where from
