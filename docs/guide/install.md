# Installing `bambu`

There is no release to download yet, so you build the tool from its source. That takes a few minutes.

| System | State |
|---|---|
| Linux on x86-64, with Java or as a native binary | built and tested on every push |
| Linux on ARM64, for example a Raspberry Pi | nothing has been built or run there yet |
| macOS, Windows | not tested; no binaries are planned for the first release |

## Only try it

Needs `git`, `curl` and Java 25 as `java`. Nothing is installed.

```
git clone https://github.com/worxbend/bambu-a1-mini-ctl
cd bambu-a1-mini-ctl
./mill desktop.writeAssembly
java -jar dist/bambu.jar tui --demo
```

The first call of `./mill` fetches the build tool and the libraries.

## Install it, with Java

Needs `python3` as well. If `JAVA_HOME` is set, it must name Java 25, too.

```
scripts/package.sh --jvm
scripts/install.sh --from dist/bambu-a1-mini-ctl_*_jvm.tar.gz
```

`package.sh` tries the tool out with the simulated printer, over connections within your computer, before it packs it.
`install.sh` works without sudo. The files go to `~/.local/lib/bambu-a1-mini-ctl`, with links in `~/.local/bin` and where
bash and zsh look for completions. It does not replace files that it has not made.

## Install it as a native binary

It starts at once and needs no Java. To build it you also need a C compiler, `objdump` and the headers of zlib, and some
minutes.

```
scripts/package.sh --target linux-amd64
scripts/install.sh --from dist/bambu-a1-mini-ctl_*_linux-amd64.tar.gz
```

## Settings

None are needed. [config.example.conf](../../config.example.conf) explains all of them, `bambu config path` says where
the file belongs, and `bambu config validate` checks it.

## Remove it

`scripts/install.sh --uninstall` takes everything back, but leaves your settings alone. `bambu config path` tells where
those are.
