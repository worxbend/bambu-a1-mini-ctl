# Using it with your printer

**This tool has never been connected to a real printer.** It is built from research into the protocol and tested only
with its own simulated printer. If you connect it to yours, you are among the first to try. Begin with `bambu doctor`,
which only reads, and stay beside the printer for everything else.

If you do, [a report](https://github.com/worxbend/bambu-a1-mini-ctl/issues/new?template=printer.yml) of what worked
would help a lot. Which firmware versions work will be written here; today none is known to work.

## First steps

```
bambu setup           # asks for address, serial number and access code, and saves them; changes nothing on the printer
bambu doctor          # checks the connection and says what the printer allows
bambu status
bambu tui
```

The screen of the printer shows all three. The access code goes to the keyring of your desktop, or to a file that only
you can read if you choose that. It is never taken from the command line, and never shown or logged.

## Developer Mode, and what it costs

Since firmware 01.05.00.00 the A1 mini takes most commands only from programs that Bambu Lab has approved, unless
**Developer Mode** is on, and that exists only while **LAN Only Mode** is on.

| | Without Developer Mode | With it |
|---|---|---|
| Watching the printer, switching its light | should work | should work |
| Pause, resume, stop, speed, temperatures, starting a print | refused | should work |
| Reading and writing files on the SD card | not known | should work |

What LAN Only Mode costs while it is on:

- Bambu Handy, the phone app, does not work, not even at home.
- You cannot watch or print from outside your network.
- Prints no longer appear in your history in the cloud.
- The printer finds no firmware updates; they go on the SD card by hand.

Bambu Studio and OrcaSlicer still work in your network, with the access code.

What Developer Mode costs on top of that:

- **Whoever is in your network and knows the access code controls the printer**: they can heat it, move it, start and
  stop prints. Do not turn it on in a network that you share with people you do not trust.
- Bambu Lab gives no help with problems that come from programs such as this one.

To turn it on, at the printer (the names may differ a little with the firmware, and some printers are said not to offer
it):

1. Settings > WLAN: turn LAN Only Mode on.
2. Turn the printer off and on again, not while it prints.
3. Settings > WLAN: turn Developer Mode on.
4. Read the access code there again, because LAN Only Mode has changed it. If the printer is already set up, store the
   new code with `bambu profile set-code`.

`bambu doctor` says whether it worked. Both can be turned off again at the printer. `bambu help setup` says all this in
the terminal.

## What it asks, and what it refuses

- `pause` never asks, because it is what you need when something goes wrong. `stop` wants the word `stop`. `print` shows
  what it has found out about the file and asks whether the plate is empty, which no sensor can tell.
- Scripts agree in advance with `--yes`. Without a terminal and without `--yes`, a command that has to ask sends nothing
  and ends with exit code 7.
- Above 300 °C at the nozzle or 80 °C at the bed it refuses, as it refuses commands that do not fit what the printer is
  doing. No option changes that.
- `--dry-run` shows the checks and the message, and sends nothing.

`bambu help safety` lists the rules for every command, `bambu help exit-codes` what the exit codes mean.

These rules cannot replace a look at the printer. Never let it print or heat unattended because of this tool.
