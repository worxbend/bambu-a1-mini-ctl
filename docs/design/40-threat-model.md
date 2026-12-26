# Threat model

Who could harm the user of `bambu`, what stops them, and what does not. The rules themselves are in
[10-architecture.md](10-architecture.md) (safety in section 8, trust in 10, files in 14); this page says why they are
there and which test holds each promise. Nothing here has been tried against a real printer: the tests use servers on
`127.0.0.1` and the simulated printer.

What is worth protecting: the **access code** (whoever has it and can reach the printer controls it), the **printer**
with its heaters and motors, the **user's files and terminal**, and what the user **shares** (logs, dumps, screenshots).

## Somebody in the same network

They can answer in place of the printer, listen, and send whatever they like.

| Promise | Held by |
|---|---|
| Nobody hears the access code before the certificate is accepted: signed by Bambu Lab for exactly this serial number, or with the key of the first connection. A key that has changed is always refused. MQTT and FTPS are judged alike. | `LanConnectorSpec`, `PrinterTrustManagerSpec`, `FtpsFileStoreSpec` |
| A certificate that nobody known has signed needs an answer from the user, who is told that anybody can write a serial number into one. | `ProfileVerifySpec`, `SetupSpec` |
| If the file with the known keys cannot be read, that is an error, and the keys are not forgotten. | `StateStoreSpec` |
| FTPS data connections resume the TLS session of the control connection. They go to its address, whatever the server names; that is the default of Commons Net and has no test of its own. | `FtpsFileStoreSpec` |

## A printer that lies, by malice or by a bug

| Promise | Held by |
|---|---|
| A report of nonsense stops neither the session nor the dashboard. Longer than 4 MiB or nested too deep, it is ignored. | `HostileReportSpec`, `HostilePrinterSpec` |
| What waits for the session is limited to 2048 messages and 32 MiB, a directory listing to 4 MiB, the answers on one FTPS connection to 8 MiB. | `SessionResilienceSpec`, `FtpsFileStoreSpec` |
| Names and messages cannot control the terminal, turn the line around or hide characters; JSON has them as escapes. Only `--field` into a pipe gives invisible characters exactly, because a script may need the name. | `PlainTextSpec`, `OutputSpec` |
| A download is there whole or not at all, and replaces a file only with `--overwrite`. | `FilesReadSpec` |
| Connections that break or stall end as lost connections. Many sessions leave neither threads nor sockets. | `SessionResilienceSpec`, `LanConnectorSpec` |

## A prepared file

| Promise | Held by |
|---|---|
| Every entry of a 3MF file has a size limit, entities in its XML are refused, and damage is an answer, never a crash. | `ThreeMfSpec` |
| What it says about printer and nozzle is checked by the same guard as everything else. | `GuardMatrixSpec`, `PrintCmdSpec` |
| A file name is never read as a list of options (`@list`). | `CliSpec` |
| `.bambu.conf` in a directory from elsewhere cannot choose the address of a printer, agree to anything, give up a check, let a simulated printer answer in place of the real one, or name a file that is written. One that belongs to another user, as in `/tmp`, is refused. | `SettingsSpec`, `HostileFilesSpec` |

## Other users of the same computer

| Promise | Held by |
|---|---|
| The access code cannot be given as a value on the command line, where `ps` would show it. The keyring gets it on standard input, and a command that looks it up has an environment without it. | `GlobalOptsSpec`, `CredentialsSpec` |
| Settings, access codes, the state, the log and unredacted dumps are created with mode 0600. A credentials file that others can read is refused. | `AtomicFileSpec`, `CredentialsSpec`, `LogSpec`, `MqttDumpSpec` |
| A file that is replaced is replaced in one step, and a write that fails leaves the old one. | `AtomicFileSpec` |

## What the user shares

| Promise | Held by |
|---|---|
| The access code is in no output, log or stack trace, also not when a thread ends with an exception or a printer repeats the code. | `RedactionSpec`, `RedactorSpec` |
| Logs and dumps have placeholders for serial number, addresses and accounts, unless somebody asks for the real ones. | `RedactorSpec`, `MqttDumpSpec` |

## How it is built and installed

- `./mill` knows the SHA-256 of the launcher that it downloads. Libraries have exact versions, and a release is only
  packed from jars whose SHA-256 is in `scripts/library-checksums.txt`. Python packages and `actionlint` have
  checksums, too.
- GitHub Actions are pinned by commit. Workflows may only read, except for the job that publishes a release and the one
  that publishes the website. Names of tags and branches reach scripts as environment variables, never as script text.
  A release is built without a cache.
- The same commit gives the same jar in any directory, if `out/` was empty before (compared once, by hand). For the
  native binary nobody has tried that.
- `install.sh` needs no `sudo`, downloads over HTTPS only and checks the SHA-256.

## What is not covered

- **Developer Mode** opens the printer to everybody in the network who knows the access code.
- **`--tls insecure`** turns off all checks of the certificate.
- **The user's own account**: another program of the same user can read the credentials file, `BAMBU_ACCESS_CODE` in the
  environment of the process, and its memory. The code is not wiped from memory, so a core dump may hold it. The serial
  number is an argument of `secret-tool`, which other users can see for a moment.
- **A malicious device that was accepted** can announce an MQTT message of up to 256 MB, for which the MQTT library
  takes the memory at once, and it can send ever new fields, which are kept until the connection ends. When the memory
  is used up, that ends the connection or the tool. It can also answer so slowly that a connection takes long; Ctrl+C
  ends it.
- **File names that begin with a dash** and come from a shell pattern are options for every program: write
  `bambu files upload -- *.3mf`.
- **Checksums beside a release** protect against damage, not against somebody who can change the release. Releases are
  not signed. The JDK and GraalVM come over HTTPS from their projects, in the versions that Mill's index names, without
  a checksum of ours.
