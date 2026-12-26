# Using it with your printer

**This tool has never been connected to a real printer.** It is built from research into the protocol and tested only
with its own simulated printer. If you connect it to yours, you are among the first to try. `bambu setup`
and `bambu doctor` change nothing on it. Stay beside the printer for everything else.

If you do, [a report](https://github.com/worxbend/bambu-a1-mini-ctl/issues/new?template=printer.yml) of what worked
would help a lot. Which firmware versions work will be written here; today none is known to work.

## First connection

You need three things from the screen of the printer. The names may differ a little with the firmware.

| What | Where |
|---|---|
| the address, four numbers with dots | Settings > WLAN |
| the serial number; that of an A1 mini begins with 030 | Settings > Device |
| the access code; some firmware shows it only in LAN Only Mode | Settings > WLAN |

```
bambu setup
```

1. It asks for the address and the serial number, and connects.
2. It looks at the **certificate** of the printer. If Bambu Lab has signed it for this serial number, all is well. If
   that cannot be checked, it shows the key and asks whether you trust it. Say yes only in a network where nobody else
   could answer in place of your printer. From then on it accepts only this key.
3. It asks for the access code and logs in. You do not see the code while you type.
4. It says whether the printer takes commands. If not, you can go on and only watch.
5. It asks for a name, and where to keep the access code: in the keyring of your desktop, or in a file that only you can
   read.

Nothing on the printer changes, and nothing is saved before the end. `Ctrl+C` ends it at any time. The access code is
never taken from the command line, and never shown or logged.

Then look around, without changing anything:

```
bambu doctor          # checks the connection and says what the printer allows
bambu status
bambu tui
```

`bambu doctor` goes through everything, one thing after the other. This is what it says of the simulated printer:

```
$ bambu doctor --demo
bambu doctor · simulated printer

  ○ settings        a simulated printer has none
...
  ✔ login           the printer accepts the access code
  ✔ printer         Bambu Lab A1 mini, firmware 01.08.01.00, the expected serial number
  ✔ status report   complete after 0.2 s
  ✔ developer mode  on: the printer takes commands
  ✔ sd card         in place
  ✔ health          Wi-Fi -52 dBm, no messages

  everything is fine
...
```

The address can change when your router gives out new ones. Most routers can give the printer always the same one. For a
new address, change `host` in the file of the printer, which `bambu config path --all` helps to find.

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

`stop` wants the word `stop`, `print` asks whether the plate is empty, and `pause` never asks. Above 300 °C at the nozzle
or 80 °C at the bed it refuses, whatever the options. [Safety](safety.md) has all the rules.

These rules cannot replace a look at the printer. Never let it print or heat unattended because of this tool.
