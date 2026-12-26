# In scripts

Four promises make it fit into scripts:

- **Standard output is only data.** Questions, progress, hints and errors go elsewhere.
- **It never hangs on a question.** Without a terminal, a command that has to ask sends nothing and ends with exit code 7.
- **The exit code says what went wrong.**
- **What is not known is `null`**, never 0.

Try your script with `BAMBU_DEMO=benchy` in the environment. Every command then uses a simulated printer.

## One value

`--field` prints one value of the JSON document, without quotes. It can be repeated:

```
$ bambu status --demo --field state --field job.percent
RUNNING
22
$ bambu status --demo --field filament.ams.0.slots.0.type
PLA
$ bambu status --demo=idle --field job.percent
null
$ bambu status --demo --field job.precent
error: there is no field 'job.precent'
› the same command with -o json shows all fields
```

The most useful fields of `bambu status`:

| Field | What it is |
|---|---|
| `state` | `IDLE`, `PREPARE`, `RUNNING`, `PAUSE`, `FINISH`, `FAILED` or another word of the printer |
| `job.name`, `job.percent` | what is printed, and how far it is |
| `job.layer.current`, `job.layer.total` | layers |
| `job.remainingSeconds`, `job.eta` | time left, and when it will be done |
| `temps.nozzle.current`, `temps.nozzle.target` | nozzle in °C; the same with `temps.bed` |
| `errors.printError.message` | why a print has stopped |
| `connection.controlAllowed` | whether the printer takes commands now |

## All as JSON

`--json` works with every command that has a result. It prints one document on one line, for `jq` or any language:

```
$ bambu temp --demo --json
{"schemaVersion":1,"kind":"Temps","nozzle":{"current":219.9688,"target":220},"bed":{"current":60.25,"target":60},"limits":{"nozzleMax":300,"bedMax":80}}
```

The [schemas](../../cli/test/resources/schema) describe every document. Before the first release the format may still
change; `schemaVersion` tells.

## Changes as they come

`bambu status --watch --json` prints one document per line, whenever something has changed. With `--field`, it prints the
value whenever that has changed:

```
$ bambu status --demo --watch --field job.layer.current | head -n 1
50
```

If the connection is lost, `connection.state` says `reconnecting`, and the output goes on when it is back.

## Exit codes

```
$ bambu help exit-codes
  0  ok              It worked. A printer that already was as you wanted counts, too.
  1  internal        A bug in this tool.
  2  usage           Wrong options or arguments.
  3  config          No printer is set up, or the settings cannot be used.
  4  unreachable     No connection, or the printer did not confirm what was sent.
  5  auth            Wrong access code, or another printer than the configured one.
  6  rejected        The printer refused, or this tool did: wrong state, over a limit.
  7  not-confirmed   A confirmation was needed and not given; -y gives it.
  8  job-failed      The job that was waited for failed or was cancelled.
  9  developer-mode  The printer takes commands only in Developer Mode.
 10  unsupported     The printer or this build cannot do that.
 11  tls-trust       The certificate is not that of your printer.
 12  partial         Some of several files failed.
124  deadline        The time of --timeout is over.
130  interrupted     Ctrl+C.

With -o json an error is one document on standard error, with this code
as 'exit', a stable 'code' and a 'hint'.
```

```
$ bambu pause --demo=idle --json
{"schemaVersion":1,"kind":"Error","code":"wrong_state","exit":6,"message":"cannot pause: the printer is IDLE","hint":"see what it is doing: bambu status","details":{"command":"pause","state":"IDLE"}}
$ echo $?
6
```

Exit code 6 also means that a file or the output could not be written, for example because the disk is full.

After exit code 4, do not simply repeat a command that changes something. It may have worked although the answer was lost.

## Agreeing in advance

```
$ bambu stop --demo
error: 'stop' needs confirmation and no terminal is available
› re-run with --yes
```

`--yes` answers the question. It does not lift a check: too hot stays refused, and so does a print during a print. Think
twice before a script uses it with `print`, because then nobody has looked whether the plate is empty.

## Examples

These scripts are run on every change of the tool, beside a simulated printer.

```
#!/bin/sh
# For cron: say once when the print is done.
state=$(bambu status --field state --timeout 30s) || exit
seen="$HOME/.bambu-state"
if [ "$state" = FINISH ] && [ "$(cat "$seen" 2>/dev/null)" != FINISH ]; then
  notify-send "The print is done"
fi
echo "$state" >"$seen"
```

```
#!/bin/sh
# For a key or a button: pause, and say what became of it.
bambu pause --timeout 30s
case $? in
  0) notify-send "Paused" ;;
  4) notify-send "No answer. Look at the printer!" ;;
  6) notify-send "There is nothing to pause" ;;
  *) exit 1 ;;
esac
```

```
#!/bin/sh
# For a status bar: "benchy 22 %", or nothing while nothing is printed.
bambu status --field state --field job.name --field job.percent --timeout 10s | {
  read -r state && read -r name && read -r percent
  if [ "$state" = RUNNING ]; then echo "$name $percent %"; fi
}
```

## Good to know

- `--timeout 30s` limits the whole call.
- Write commands and options in full. A unique beginning, such as `insp`, works too, but may not be unique in a later
  version.
- Each call opens a connection of its own. To follow a print, one `--watch` is better than many calls.
- Names from the printer can hold any character. JSON has odd ones as escapes, so they cannot harm your terminal.
