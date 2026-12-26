# Releasing

There has been no release yet, so nobody has gone this way to its end. Only the owner of the repository makes a release,
and the first one waits until the tool has been tried with a real printer.

## Try it before

This builds the same archive that a release holds, installs it in a temporary home directory, and removes it again:

```
scripts/package.sh --jvm
scripts/test-install.sh dist/bambu-a1-mini-ctl_*_jvm.tar.gz
```

`scripts/package.sh --target linux-amd64` does it with the native binary. That takes several minutes and much memory.

## Steps

1. The version is `Versions.project` in `build.mill`, and nowhere else.
2. In `CHANGELOG.md`, give what is under "Unreleased" the version and the date.
3. Say in the README what is true now: which printer and firmware it was tried with.
4. Push that to `main`, and wait until the checks have passed.
5. Push a tag with a `v` and this version.
6. When the release is there, put the section of `CHANGELOG.md` into its text. GitHub fills in little more than
   a link to the commits.

The tag starts [release.yml](../../.github/workflows/release.yml):

```
tag ──► is it the version of build.mill? ──► all checks ──► amd64, arm64, Java ──► GitHub release
```

It tries out every archive before it publishes. If the build for arm64 fails, the release comes without it. The release
holds the archives, `install.sh` and `checksums.txt`.

## Afterwards

Run `scripts/install.sh` from the release page on another computer, and `bambu version`. If something is wrong, make a
new version. Do not move a tag: people compare checksums.
