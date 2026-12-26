# New versions

Nothing here updates itself. Every library, tool and action is named with its exact version, most of them with a
checksum, and somebody changes them by hand. One new version is one commit, so that it can be taken back.

Take a new version for a reason: a closed security hole, a repaired bug that matters here, or something the code needs.
Read what its release notes say has changed first.

## A library

1. Change its version in `Versions` in `build.mill`. Version numbers also stand in [CLAUDE.md](../../CLAUDE.md), and those
   of the build file in [10-architecture](../design/10-architecture.md).
2. Run `scripts/check-licences.py --jvm`. It names every jar that is new, gone or different, also those that the library
   brings along, and prints the SHA-256 of each new one.
3. For each of them, read the licence. Copy its texts to `THIRD-PARTY-LICENSES`, correct the row in the
   [list](../../THIRD-PARTY-LICENSES/README.md), and put the printed line into `scripts/library-checksums.txt`. Compare the
   checksum with the one that the project itself publishes, if it does.
4. Run the checks of [CONTRIBUTING](../../CONTRIBUTING.md). A library for tests only (ScalaTest, `tui-test`) needs
   nothing more.
5. The tests run on Java. That the native binary still works is shown by the job `native-smoke`, which runs after every
   push. A library that uses reflection or loads files may need an entry in the `reachability-metadata.json` of
   the module that uses it, under `resources/META-INF/native-image`.

What to look at after some of them:

| Library | Also |
|---|---|
| Glyphora | the golden frames and the pictures: `scripts/capture-snapshots.sh`, then look at them |
| picocli | the golden files of the help texts; `HelloCliSpec` names its version |
| Paho, Commons Net | `scripts/smoke-cli.sh --jar dist/bambu.jar --loopback`, and the rules in the [threat model](../design/40-threat-model.md) that rest on them |

## Scala, Java, GraalVM and Mill

| What | Where its version stands |
|---|---|
| Scala | `Versions.scala`; its library and licence texts are treated like any other library |
| Java for the build and the tests | `.mill-jvm-version` |
| GraalVM | `Versions.graalvm`; `scripts/check-licences.py --native` compares its licence texts, which are many |
| Mill | `.mill-version`, the first line of `build.mill`, and the script `mill` with its checksums. Take the script from the release of Mill |
| scalafmt, scalafix | `.scalafmt.conf`, the second line of `build.mill` |

A new formatter may want to format everything anew. That is a commit of its own.

## Python packages

`scripts/requirements.txt` and `site/requirements.txt` hold a version and a SHA-256 for each. PyPI shows the checksum of
every file on the page of a release. `pip install --require-hashes -r <file>` in a new environment shows whether they are
right and complete.

## Actions and tools of the workflows

Actions are named by the hash of a commit, with the version as a comment, because a tag can be moved:

```
git ls-remote https://github.com/actions/checkout 'v7*'
```

If a tag has a second line that ends in `^{}`, the hash of that line is the commit. Replace both the hash and the comment
wherever the action is used in `.github/workflows`. `actionlint` is a download with a version and a SHA-256 in
`checks.yml`; its release page has a file with the checksums.

A run on GitHub is the only real test of a changed workflow. `release.yml` runs for a tag only, so read a change there
twice.
