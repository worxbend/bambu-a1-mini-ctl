# Installing `bambu`

There is no release to download yet, so you build the tool from its source. That takes a few minutes.

| System | State |
|---|---|
| Linux on x86-64, with Java or as a native binary | built and tested on every push |
| Linux on ARM64, for example a Raspberry Pi | nothing has been built or run there yet |
| macOS, Windows | not tested; no binaries are planned for the first release |

To only try it, nothing has to be installed: [Quick start](quick-start.md).

## Install it, with Java

Needs `git`, `curl`, `python3` and Java 25 as `java`. If `JAVA_HOME` is set, it must name Java 25, too.

```
git clone https://github.com/worxbend/bambu-a1-mini-ctl
cd bambu-a1-mini-ctl
scripts/package.sh --jvm
scripts/install.sh --from dist/bambu-a1-mini-ctl_*_jvm.tar.gz
```

`package.sh` tries the tool out with the simulated printer, over connections within your computer, before it packs it.
`install.sh` works without sudo. The files go to `~/.local/lib/bambu-a1-mini-ctl`, with links in `~/.local/bin`, where
bash and zsh look for completions, and where `man` looks for `man bambu`. It does not replace files that it has not made.

## Install it as a native binary

It starts at once and needs no Java. To build it you also need a C compiler, `objdump` and the headers of zlib, and some
minutes. In the directory of the project:

```
scripts/package.sh --target linux-amd64
scripts/install.sh --from dist/bambu-a1-mini-ctl_*_linux-amd64.tar.gz
```

## Settings

None are needed. [Settings](configuration.md) says what there is and where the file belongs.

## Remove it

`scripts/install.sh --uninstall` takes everything back, but leaves your settings alone. `bambu config path` tells where
those are.
