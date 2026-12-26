# Security

## Reporting a vulnerability

Do not write details of an unfixed vulnerability in a public issue.

1. Open the repository's [Security tab](https://github.com/worxbend/bambu-a1-mini-ctl/security). If it offers
   **Report a vulnerability**, use that: only the maintainers see it.
2. If it does not, open an issue that says only that you have a security report and want a private channel. Leave out
   what it is about, and wait for an answer.

Helpful in the report itself: what somebody could do, what they need for it (the same network, the access code, a
prepared file), the steps with the simulated printer if it shows there, and the output of `bambu version`.

This is a project of volunteers. There is no fixed time for an answer and no reward.

## Keep these out of every report

Never paste a printer's **access code, serial number or address**, in an issue, a log or a screenshot. Write
`<ACCESS_CODE>`, `<SERIAL>` and `<PRINTER_IP>` instead. The access code gives full control of the printer to anyone on
the same network. If you have published one, get a new code on the printer's screen before anything else.

## Which versions get fixes

There is no release yet, so fixes go to the `main` branch. Later, only the latest release will receive them.

## What the tool is meant to protect

| | How |
|---|---|
| The access code | It is not accepted as a value on the command line, and never written to logs or output. It is kept in the keyring of the desktop, or in a file that only its owner can read. |
| The connection | The printer's certificate is checked: against Bambu Lab's certificate authority and the serial number, or against the key that was accepted at the first connection. `--tls insecure` turns this off. |
| The printer | Every command that changes something passes one set of safety checks before it is sent. The command line and the dashboard cannot go around them. |
| Your computer | Files and messages from the printer are treated as untrusted: their size is limited, and names cannot send control characters to the terminal. |

A way around any of these is a vulnerability; please report it. The rules are written down in
[docs/design/10-architecture.md](docs/design/10-architecture.md), sections 8 and 10. The
[threat model](docs/design/40-threat-model.md) lists who could attack, which test holds each promise, and the known
limits.

## What it cannot protect

- **Developer Mode** of the printer opens it to everybody in your network who knows the access code. That is how the
  printer works, and this tool needs it for control. [What it costs](docs/guide/printer.md#developer-mode-and-what-it-costs)
- None of this has been tried with a real printer yet. The protection of the connection is tested against test servers.
