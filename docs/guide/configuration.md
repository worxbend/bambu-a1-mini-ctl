# Settings

None are needed: `bambu setup` saves your printer, and everything else has a default. For more, write a settings file.

```
bambu config path             # where the file belongs
bambu config view --origin    # every setting, and where it comes from
bambu config validate         # checks all files
```

The format is [HOCON](https://github.com/lightbend/config/blob/main/HOCON.md), a JSON that allows comments and leaves out
most quotes. An unknown name is an error, so that a misspelt limit does not go unnoticed.

```
# ~/.config/bambu-a1-mini-ctl/config.conf
safety { nozzle-soft-max = 250 }    # ask above 250 °C
ui     { motion = "reduced" }
presets {
  pla { nozzle = 215, bed = 60 }    # for the dashboard
}
```

To see whether a setting has arrived:

```
$ mkdir -p ~/.config/bambu-a1-mini-ctl
$ echo 'safety.nozzle-soft-max = 250' >~/.config/bambu-a1-mini-ctl/config.conf
$ bambu config view | grep nozzle-soft-max
safety.nozzle-soft-max             = 250
$ rm ~/.config/bambu-a1-mini-ctl/config.conf
```

`--demo` stands for a printer with the default limits: your `safety` settings and your printers do not count for it.

## Which value counts

The first of these that names it:

1. an option on the command line
2. an environment variable
3. `.bambu.conf` in the current directory. It may only choose one of your printers and set defaults for options, so that
   a project from the internet cannot send your access code somewhere else. Options that give up a check, put a
   simulated printer in the place of yours or name a file to write are refused there, and so is a file that belongs to
   another user.
4. your settings file
5. the built-in default

## Files

| Where | What |
|---|---|
| `~/.config/bambu-a1-mini-ctl/config.conf` | your settings; `bambu` never writes there |
| `~/.config/bambu-a1-mini-ctl/profiles.d/` | one file per printer, written by `bambu setup` |
| `~/.config/bambu-a1-mini-ctl/credentials.conf` | access codes, only if you chose a file for them; only you can read it |
| `~/.local/state/bambu-a1-mini-ctl/` | the log, the chosen printer and the keys of certificates you trusted |

`XDG_CONFIG_HOME` and `XDG_STATE_HOME` move them. `bambu config path --all` lists the real places.

## Several printers

```
bambu setup --name shed        # one more
bambu profile use shed         # the one that commands use from now on
bambu status -p mini           # another one, this time
```

## The access code

The code goes to the keyring of your desktop, for which `secret-tool` must be installed, or to a file that only you can
read. `bambu setup` asks which. In the settings of a printer, `access-code.source` can also name an environment variable
or a command such as `pass`. No option takes the code itself, because other programs could read it there. For a script
without a keyring there are `--access-code-file` and `--access-code-stdin`.

## Environment variables

| Variable | Same as |
|---|---|
| `BAMBU_PRINTER` | `-p` |
| `BAMBU_CONFIG` | `--config` |
| `BAMBU_HOST`, `BAMBU_SERIAL` | `--host`, `--serial` |
| `BAMBU_ACCESS_CODE_FILE` | `--access-code-file` |
| `BAMBU_ACCESS_CODE` | the code itself; other programs of yours can read it |
| `BAMBU_OUTPUT`, `BAMBU_TIMEOUT`, `BAMBU_REDACT`, `BAMBU_ASCII`, `BAMBU_NO_INPUT` | `-o`, `--timeout`, `--redact`, `--ascii`, `--no-input` |
| `BAMBU_THEME`, `BAMBU_MOTION` | the settings `ui.theme` and `ui.motion` |
| `BAMBU_DEMO` | `--demo` |
| `NO_COLOR` | `--no-color` |

`--yes` and `--force` have no variable and no setting: you agree each time.

## All settings

[config.example.conf](../../config.example.conf) has every setting with its default and an explanation. Some are marked
as having no effect yet.

<!-- site: include ../../config.example.conf -->
