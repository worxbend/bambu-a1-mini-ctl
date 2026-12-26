# Quick start

You can look at everything without a printer: `--demo` stands for a simulated one. Nothing is sent over the network
then, and nothing is saved.

## Build it

There is no release to download yet. You need Linux, `git`, `curl` and Java 25 as `java`. Nothing is installed.

```
git clone https://github.com/worxbend/bambu-a1-mini-ctl
cd bambu-a1-mini-ctl
./mill desktop.writeAssembly            # makes dist/bambu.jar
alias bambu="java -jar $PWD/dist/bambu.jar"
```

The first call of `./mill` fetches the build tool and the libraries, which takes a few minutes. The last line is a
shortcut for this terminal only; [Installing](install.md) has the lasting way.

## Open the dashboard

```
bambu tui --demo
```

You join a print that is half an hour old. The numbers in the top line change the screen, `p` pauses, `X` asks whether to
stop, `?` shows the [keys](keys.md) and `q` quits. Other situations are `--demo=idle`, `--demo=runout` for an empty spool, and
[a few more](dashboard.md#other-simulated-situations).

## Try some commands

```
bambu status --demo                      # job, temperatures, filament
bambu status --demo --field job.percent  # one value, for a script
bambu status --demo --watch              # follow it; Ctrl+C ends
bambu files ls -l --demo                 # what is on the SD card
bambu stop --demo --dry-run              # what a stop would do
bambu temp set --nozzle 320 --demo       # refused: above the limit
```

Every command begins with a new simulated printer, so a pause in one is not seen by the next. In the dashboard it lasts.

## Print something

The simulated card holds a sliced file. Look into it, and see what a print of it would do:

```
bambu files download /benchy.gcode.3mf --demo
bambu inspect benchy.gcode.3mf
bambu print benchy.gcode.3mf --demo=idle --dry-run --ams-map 1=1,2=2,3=3
```

It works with your own sliced files as well. [Files and printing](printing.md) explains the last line.

## With a real printer

This tool has never been connected to one. Read [Using it with your printer](printer.md) first; it begins with
steps that change nothing on the printer.
