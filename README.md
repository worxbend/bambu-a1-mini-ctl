# bambu-a1-mini-ctl

Local-network control for the Bambu Lab A1 mini: a rich CLI and an animated TUI,
built with [Glyphora](https://github.com/worxbend/glyphora) and picocli. No cloud.

> Status: under construction. It has never been tried with a real printer; `--demo` is a simulated one. The plan is in
> [docs/ROADMAP.md](docs/ROADMAP.md), open decisions are in [docs/OPEN-QUESTIONS.md](docs/OPEN-QUESTIONS.md), and
> [docs/README.md](docs/README.md) indexes the rest.

## Build

Needs only a shell with `curl` and git: `./mill` downloads the build tool and JDK 25 on first use.

```
./mill __.compile
./mill __.test
./mill app.run --help
./mill app.run tui          # a first screen; q quits
```
