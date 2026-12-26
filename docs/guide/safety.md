# Safety

A printer is hot, moves and can waste a day of work. So every command passes the same checks before it is sent, from the
command line and from the dashboard alike.

**None of this replaces a look at the printer.** Never let it print or heat unattended because of this tool. The checks
have been tested only with a simulated printer.

## What happens before a command is sent

1. **Is it possible now?** The tool compares the command with the last report of the printer. Without a recent report it
   asks for one. It refuses what does not fit, such as a new print during a print.
2. **Is it within the limits?** Nozzle and bed have a highest temperature.
3. **Must you be asked?** Then it asks, and says what will happen.
4. **Is all that still true?** Between question and answer the job may have ended. The checks run again right before
   sending.

## What asks

| Command | Before it is sent |
|---|---|
| `pause` | never asks, because it is what you need when something goes wrong |
| `light`, `speed`, `temp off` | do not ask |
| `resume` | asks when the printer reports an error |
| `temp set` | asks during a job, and above 280 °C at the nozzle or 70 °C at the bed |
| `files upload` | asks during a job, and wants `--while-printing` then |
| `files rm` | asks; for many files it wants their number |
| `print` | shows what it has found out about the file and asks whether the plate is empty, which no sensor can tell |
| `stop` | wants the word `stop`, because a stopped print cannot go on |

`bambu help safety` lists the rules for every command.

## What is always refused

- More than 300 °C at the nozzle or 80 °C at the bed. Your settings can lower these limits, not raise them.
- A command that does not fit what the printer is doing: a second print, or both heaters off during a job.
- Control while Developer Mode is off. The printer would refuse it as well.
- Deleting or replacing the file that is being printed.

No option changes that. Your settings can add questions, but not take one away. `--force` lifts only two things, and wants the typed word `force` for them: a file that was
sliced for another model, nozzle or filament, and a status that is out of date.

## In scripts

`--yes` agrees in advance to what would be asked. It lifts none of the checks. Without a terminal and without `--yes`, a
command that has to ask sends nothing and ends with exit code 7.

`--dry-run` shows the checks, the question and the message, and sends nothing:

```
$ bambu stop --demo --dry-run
dry run · nothing sent
  guard  dev-mode ✔  fresh ✔  job-active ✔ (RUNNING)
  would ask  Stop "benchy" at 22 % (layer 50/225)?
  would publish  device/03SIM0000000000/request  qos 1
  {"print":{"sequence_id":"40002","command":"stop","param":""}}
```

## Your access code

Whoever has the access code and is in your network controls the printer. The tool keeps the code in the keyring of your
desktop or in a file that only you can read, and never shows or logs it. It checks the certificate of the printer before
it sends the code. [Security](../../SECURITY.md) says what is protected, what is not, and how to report a hole.
