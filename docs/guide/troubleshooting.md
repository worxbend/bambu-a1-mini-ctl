# When something does not work

Begin with `bambu doctor`. It only reads, checks one thing after the other, and says at the first problem what to do.
`bambu doctor --verbose` shows the facts behind every check.

Look for a part of the message on this page. `…` stands for names and numbers. Since the tool has only met a simulated
printer so far, a real one may well do something that is not here; please [report it](#report-a-bug).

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
| `is above the limit of …` | Nozzle and bed have a highest temperature that no option lifts. Your own settings may have lowered it. |
| `the last status of the printer is … old` | The connection hangs. The tool does not act on what may no longer be true. Try again, and see `bambu doctor`. |

## Files and printing

| It says | Try |
|---|---|
| `is not sliced` | Export the sliced plate in Bambu Studio or OrcaSlicer; a project file is not enough. [Files and printing](printing.md) |
| `file was sliced for …` | Slice it again for your model and nozzle. |
| `does not say which spool to take` | Several spools fit. Name them with `--ams-map`, or choose them in the dashboard. |
| `needs a spool that is not there` | No spool in the AMS lite is of this material. Load one, or use `--no-ams` for the external spool. |
| `no usable SD card` | The printer reports no card, or one it cannot use. Files go to the card only. |
| `belongs to the running job` | The file that is being printed can be neither replaced nor deleted. |
| `exists already` | A download does not replace files, unless you say `--overwrite`. |
| `(FTP 550)` | Mostly there is no such file on the card; `bambu files ls` shows the names. |

## This computer

| It happens | Try |
|---|---|
| Java complains about a version, such as 69.0 | The tool needs Java 25. `java -version` shows yours; `JAVA_HOME` may name an older one. |
| the keyring is not available | Install `secret-tool`, or keep the code in a file: `bambu profile set-code --store file` |
| the settings cannot be used | `bambu config validate` names the file and the line |
| symbols, colours or keys are odd | [Which terminal](dashboard.md#which-terminal) |
| `needs a terminal` | The dashboard cannot run in a pipe or from cron. `bambu status` can. |
| a script stops with exit code 7 | A command had to ask, and nobody was there. [Agreeing in advance](scripting.md#agreeing-in-advance) |
| `.bambu.conf` is refused | The file in this directory belongs to somebody else, or sets what such a file may not set. [Which value counts](configuration.md#which-value-counts) |
| bash or zsh does not complete `bambu` | `bambu completion --help` says where the file belongs. zsh finds it only in a directory of its `fpath`. |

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
