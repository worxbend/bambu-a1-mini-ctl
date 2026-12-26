# Controlling the printer

Everything here except the light needs [Developer Mode](printer.md#developer-mode-and-what-it-costs). Add `--dry-run` to
any command to see what it would do; nothing is sent then.

## Pause, resume, stop

```
$ bambu pause --demo
✔ pause acknowledged · PAUSE after 0.8 s          benchy · 22 % · layer 50/225
$ bambu pause --demo=idle
error: cannot pause: the printer is IDLE
› see what it is doing: bambu status
```

- `bambu pause` never asks. It is what you need when something goes wrong.
- `bambu resume` asks first if the printer still reports an error, such as a filament that has run out.
- `bambu stop` wants the word `stop`. A stopped print cannot go on.

The tool waits until the printer has confirmed the command and its status shows the effect. If neither comes, it says so
and ends with exit code 4. The command may have worked all the same: look at the printer before you repeat it.

## Speed

`bambu speed` shows it, and `silent`, `standard`, `sport` or `ludicrous` changes it, during a print only:

```
$ bambu speed sport --demo
✔ speed sport (124 %) · was standard
```

## Temperatures

```
$ bambu temp set --nozzle 220 --bed 60 --demo=idle
✔ nozzle target 220 °C · bed target 60 °C
⚠ heaters are on with no job running; they will stay on: bambu temp off
$ bambu temp off --demo=idle
✔ heaters off
$ bambu temp set --nozzle 320 --demo
error: nozzle target 320 is above the limit of 300
```

It does not wait until the printer is warm; `bambu status --watch` shows that. **The heaters stay on until something
switches them off.** During a print, `temp off` is refused. `bambu temp set --bed 0` switches off one heater, after a
question.

## Light

```
$ bambu light toggle --demo
✔ light on (was off)
```

`on`, `off` and `flash` work as well. The light is the only thing that can be switched without Developer Mode.

## When it asks

A question is about something that cannot be undone, or that could spoil the running print. [Safety](safety.md) lists
every case, and what is refused whatever you answer. `--yes` agrees in advance.
