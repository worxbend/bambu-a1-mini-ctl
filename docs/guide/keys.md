# Keys of the dashboard

<!-- Not written by hand: BAMBU_GOLDEN_UPDATE=1 ./mill tui.test.testOnly '*KeyReferenceSpec' -->

This page is made from the program itself. In the dashboard, `?` shows the keys of the open screen. Capital letters
want the shift key, and `g d` means `g`, then `d`.

## On every screen

| Key | What it does |
| --- | --- |
| `1` or `g d` | open Dash |
| `2` or `g j` | open Job |
| `3` or `g t` | open Temps |
| `5` or `g f` | open Files |
| `8` or `g e` | open Log |
| `p` | pause the print; while it is paused, go on with it |
| `X` | stop the print, after a question |
| `v` | next faster speed; after the fastest comes the slowest |
| `V` | next slower speed |
| `L` | switch the light on or off |
| `ctrl+r` | ask the printer for a complete report |
| `M` | animations: full, reduced or off |
| `?` | the keys of this screen, and what was sent, as commands for a shell |
| `q` | close the dashboard; a print goes on |
| `esc` | close what lies over the screen |
| `,` | previous screen |
| `.` | next screen |

## On Temps

| Key | What it does |
| --- | --- |
| `n` | a new target for the nozzle |
| `b` | a new target for the bed |
| `P` | heat both to one of your presets |
| `c` | switch both heaters off |
| `[` | show less of the past |
| `]` | show more of the past |

## On Files

| Key | What it does |
| --- | --- |
| `enter` | open the directory, or begin to print the file |
| `u` | choose a file of this computer and upload it |
| `d` | download the file to the directory in which the dashboard was started |
| `D` | delete the file, after a question |
| `i` | fetch the file and show its plates and filaments |
| `s` | next order: newest, by name, largest |
| `x` | stop the upload or download |
| `backspace` | directory above |
| `up` | previous file |
| `down` | next file |
| `pageup` | a page up |
| `pagedown` | a page down |
| `home` | first file |
| `end` | last file |

## On Log

| Key | What it does |
| --- | --- |
| `enter` | show the whole entry |
| `f` | next filter: all, problems, from the printer, sent, from the tool |
| `/` | show only entries with a text |
| `e` | save the entries that are shown in a file, in the directory of the terminal |
| `up` | newer entry |
| `down` | older entry |
| `pageup` | a page up |
| `pagedown` | a page down |
| `home` | newest entry |
| `end` | oldest entry |

## While something lies over the screen

Only its own keys work then, so that nothing happens behind it.

### A question

| Key | What it does |
| --- | --- |
| `y` | yes |
| `n` or `esc` | no |

### A question that wants a word

| Key | What it does |
| --- | --- |
| `enter` | confirm |
| `esc` | cancel |

### A new temperature

| Key | What it does |
| --- | --- |
| `0` to `9` | digit |
| `+` or `up` | more |
| `-` or `down` | less |
| `backspace` | erase |
| `enter` | set |
| `esc` | cancel |

### The presets

| Key | What it does |
| --- | --- |
| `1` to `9` | choice |
| `down` | next |
| `up` | previous |
| `enter` | heat |
| `esc` | cancel |

### The choice of a file to upload

| Key | What it does |
| --- | --- |
| `up` | previous file |
| `down` | next file |
| `pageup` | a page up |
| `pagedown` | a page down |
| `backspace` | directory above |
| `enter` | upload |
| `P` | upload and print |
| `esc` | cancel |

### The form before a print

| Key | What it does |
| --- | --- |
| `up` | line above |
| `down` | line below |
| `left` | choice before |
| `right` | next choice |
| `space` | tick the choice |
| `enter` | start |
| `esc` | cancel |

### An entry of the log

| Key | What it does |
| --- | --- |
| `esc` or `enter` | close |
| `up` | a line up |
| `down` | a line down |
| `pageup` | a page up |
| `pagedown` | a page down |
| `home` | to the beginning |
| `end` | to the end |

### The search in the log

| Key | What it does |
| --- | --- |
| `enter` | close the search; the list keeps showing what was found |
| `esc` | close the search and show all entries |

### The help

| Key | What it does |
| --- | --- |
| `esc` or `?` | close |
| `up` | a line up |
| `down` | a line down |
| `pageup` | a page up |
| `pagedown` | a page down |
| `home` | to the beginning |
| `end` | to the end |

### The message that there is no connection

| Key | What it does |
| --- | --- |
| `esc` | show the last state |
| `q` | quit |
