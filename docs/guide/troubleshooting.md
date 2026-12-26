# When something does not work

Begin with `bambu doctor`. It only reads, checks one thing after the other, and says at the first problem what to do.
`bambu doctor --verbose` shows the facts behind every check.

## The connection

| It says | Try |
|---|---|
| `no printer configured` | `bambu setup` |
| `cannot reach …`, `timed out` | Is the printer on, and in the same network as this computer? Compare the address with Settings > WLAN on the printer; it can change. A guest network or a VPN is often in the way. |
| `access code rejected` | Read the code on the printer again. It changes when LAN Only Mode is switched. Then `bambu profile set-code`. |
| `printer refused the connection` | Too many programs are connected. Close Bambu Studio and others. |
| the serial number is another one | Another printer answers at this address. |
| the certificate cannot be checked, or has changed | `bambu profile trust --show` shows it. After a reset or a repair of the printer a new one is expected, and `bambu profile trust --reset` accepts it. Otherwise do not accept it. |

## The printer refuses

| It says | Why |
|---|---|
| `only accepts control commands in Developer Mode` | Watching and the light work without it, everything else does not. [What it costs and how to turn it on](printer.md#developer-mode-and-what-it-costs) |
| `cannot … while the printer is …` | The command does not fit what the printer is doing. `bambu status` shows that. |
| `needs confirmation and no terminal is available` | A script has to agree with `--yes`. |
| `was sent but the printer did not confirm it` | It may have worked. Look at the printer or at `bambu status` before you repeat it. |
| `does not say which spool to take` | Several spools fit. Name them with `--ams-map`, or choose them in the dashboard. |
| `file was sliced for …` | Slice it again for your model and nozzle. |

## This computer

| It happens | Try |
|---|---|
| Java complains about a version, such as 69.0 | The tool needs Java 25. `java -version` shows yours; `JAVA_HOME` may name an older one. |
| the keyring is not available | Install `secret-tool`, or keep the code in a file: `bambu profile set-code --store file` |
| the settings cannot be used | `bambu config validate` names the file and the line |
| symbols, colours or keys are odd | [Which terminal](dashboard.md#which-terminal) |

## Report a bug

If it happens with `--demo`, too, say so with the command: then everybody can repeat it. If it needs your printer, these
two leave out the access code, the serial number, the address and, with these options, the names of your files. Look
through them all the same before you post them.

```
bambu doctor --json --redact
bambu mqtt dump --redact-names --save report.json
```

Then [open an issue](https://github.com/worxbend/bambu-a1-mini-ctl/issues/new/choose). If the tool says that it is a bug,
it also names the log file.
