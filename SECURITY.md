# Security

## Supported versions

There is no release yet. Once there is one, only the latest release receives fixes.

## Reporting a vulnerability

Do not put details of an unfixed vulnerability in a public issue. If the repository's **Security** tab offers
**Report a vulnerability**, use it. Otherwise open an issue that says only that you have a security report and want a
private channel, and wait for a reply.

## Keep these out of every report

Never paste a printer's access code, serial number or address, in an issue, a log or a screenshot. Write
`<ACCESS_CODE>`, `<SERIAL>` and `<PRINTER_IP>` instead. The access code gives full control of the printer to anyone on
the same network. If you published one, get a new code on the printer screen before anything else.

## What the tool is meant to protect

- The access code: it is never accepted as a command-line value and never written to logs or output.
- The connection: the printer's TLS certificate is verified against Bambu Lab's CA and the printer's serial, or a
  pinned key.
- The printer: every control command passes the safety guard before it is sent.

These are the design rules ([docs/design/10-architecture.md](docs/design/10-architecture.md)). Report any way around
them.
