# Open questions

Status: 2026-12-25. Two lists and one appendix:

- **D1..D17 — decisions only the owner can take.** Each but D17 has a recommended default; the plan proceeds on
  the default until the owner says otherwise, so nothing before hardware gate G1 is blocked.
- **H1..H14 — facts to verify on the real printer**, each with a read-only check. None of them changes anything on
  the printer.
- **W1..W7 — facts that can only be learned by sending something.** They are not checks to "just run"; each belongs to
  a supervised gate checklist in `docs/ROADMAP.md`.

How to answer: edit this file. Put the answer under the item (`Answer (date): …`), keep the question, and commit.
Use placeholders, never real values: `<PRINTER_IP>`, `<SERIAL>`, `<ACCESS_CODE>`. Raw observations go to
`docs/hardware-log.md` (created at gate G1), also with placeholders.

Nobody but the owner runs anything below against the printer. Agents and CI never do.

---

## Decisions for the owner

### D1. Which Glyphora release does the project build against?

The design was checked against `com.worxbend::tui-dsl:0.20.0` / `tui-test:0.20.0`, the newest on Maven Central
(0.21.0 and 0.21.1 return 404). The owner's checkout is about 120 commits past `v0.21.1` and already has things the
design works around (`ImageIoLoader`, `framework.`-prefixed keymap ids, `KeyBinding.unhinted`).

- **Default: 0.20.0 from Central**, version in one `Versions` constant in `build.mill`.
- Alternative A: publish 0.21.x (or 0.22) to Central; then re-run the API sweep of `docs/research/01-glyphora.md`
  against that tag before M4 (half a day) and drop the workarounds it makes unnecessary.
- Alternative B: `mill publishLocal` snapshot. Works on the owner's machine only; CI and other contributors break.
  Not recommended for a public repository.

### D2. Binary name and application id

- **Default: binary `bambu`, config/state directory name `bambu-a1-mini-ctl`, env prefix `BAMBU_`, package
  `io.worxbend.bambu`.** `bambu` is short; whether another package installs a binary of that name is UNVERIFIED
  (distribution package indexes were not searched). Alternative: `bambuctl` (longer, lower collision risk).

### D3. Licence

- **Default: MIT** (matches the reference projects and lets fixtures derived from MIT sources stay as they are). The
  bundled HMS text table (`source` in the file) and CA certificates (`SOURCE.txt` beside them) name their origin; what
  the release archives contain of others is in `THIRD-PARTY-LICENSES/`. See D17.

### D4. Default artifact, and the camera in it

The native binary cannot decode JPEG (ImageIO needs AWT, which breaks native-image), so it has **no live camera
preview**; snapshots to a file work everywhere, and the simulator's camera works everywhere.

- **Default: ship both from v0.1; the native binary is the headline download (instant start, no Java), and the JVM
  tarball is "the one with the camera pane".** Camera is backlog (M11) anyway, so v0.1 loses nothing.
- Alternative A: make the JVM launcher the default once the camera lands (about 150-400 ms slower start).
- Alternative B: write or upstream a pure-Scala baseline JPEG decoder (about 600 lines, no AWT) so the native binary
  gets the preview. Needs H10 first (baseline vs progressive JPEG).
- Spikes M0-08 and M0-09 passed, so the native binary is not ruled out; H14 repeats the check at the printer.

### D5. Noun for a saved printer

- **Default: `bambu profile …` with the selector flag `-p, --printer <NAME>` (alias `--profile`).** One printer today;
  the word "profile" also covers "same printer, different settings".

### D6. What does bare `bambu` do on a terminal?

- **Default: print the short help** (first run: point to `bambu setup`). `bambu tui` opens the dashboard.
- Alternative: bare `bambu` on a terminal with a configured profile opens the TUI. Convenient, but surprising in
  scripts that forget an argument. Easy to switch later; decide before v0.1 because it is a habit-forming default.
- Related TUI default: `q` quits at once, except that it asks `y/N` while an upload or download is in flight (the
  transfer would be cut). Alternative: always ask, or never ask.

### D7. Will the printer run in LAN Only + Developer Mode?

Control from this tool (pause, stop, temperatures, printing, motion) needs **Developer Mode**, which exists only in
**LAN Only Mode** (research 03 §7.4). Consequences on the printer: Bambu Handy and cloud features stop, no remote
access, firmware updates from SD card only; anyone on the LAN who knows the access code has full control; toggling
LAN Only Mode generates a new access code.

- **Default assumed by the plan: yes, for gates G2 and later.** G1 and everything read-only work in any mode.
- Alternative: stay in cloud mode and use the tool as a monitor (status, TUI, light, possibly files and camera, see
  H4). Then M7 and the control half of M8 cannot be verified on hardware and v0.1 ships as "monitor + files".

### D8. Where is the access code stored by default?

- **Default: the desktop keyring through `secret-tool` when it and a session bus exist; otherwise ask each time.**
  A plaintext `credentials.conf` (mode 0600) is written only when the owner explicitly chooses `--store file`.
- Question behind it: does the owner's machine have `secret-tool` (libsecret) and a running keyring? Check:
  `command -v secret-tool && secret-tool search --all service bambu-a1-mini-ctl; echo "exit $?"` (reads only).

### D9. Reference terminal

The visual design (true colour, Unicode glyph tiers, optional Nerd Font tier, kitty graphics for the camera) needs
one terminal to be "the" target for screenshots and visual sign-off.

- **Default: a truecolor terminal with the kitty graphics protocol (kitty, Ghostty or WezTerm), 120x36, without a
  Nerd Font requirement; tmux and ssh must work in the degraded modes.**
- Please state: terminal emulator and version, font, whether tmux is in daily use, whether the tool will be used over
  ssh. Read-only check for the facts: `echo "$TERM $COLORTERM $TERM_PROGRAM"; tput colors; echo "${TMUX:+tmux}"`.

### D10. Default look and motion

- **Default: theme `molten` (dark, orange accent), motion `full` locally and `reduced` over ssh, mouse off, splash on.**
  v0.1 ships only `molten` plus the ASCII / 16-colour fallback; `frost` and `phosphor` are backlog.

### D11. Is the v0.1 box right, and what comes first after it?

`docs/ROADMAP.md` freezes v0.1 to monitoring, job control, temperatures, files, print start and five TUI screens.

- **Default order after v0.1: camera (M11), then motion (M12), then filament (M13), then the rest.**
- Alternative: the owner may value filament/AMS control or the animated "delight" pass (M16) more than the camera.

### D12. How strict are confirmations?

- **Default: `pause` never asks; `stop` asks for the word `stop`; `-y` satisfies any confirmation (for scripts);
  `safety.confirm = "auto"`** (ask for caution-tier commands only while a job is active).
- Alternative: `safety.confirm = "always"` as the shipped default, or forbidding `-y` for `stop` (then no script can
  stop a print, which also blocks a "stop on failure" hook).

### D13. Release targets

- **Default: Linux amd64 and arm64 native binaries plus one JVM tarball, from GitHub Releases.** No macOS or Windows
  builds, no Homebrew/AUR packaging in v0.1. Tell us if arm64 is not needed (it doubles release CI time).

### D14. May captures from the owner's printer be committed to the public repository?

Fixtures recorded at gate G1 make the parser tests real. `mqtt dump --record` masks serial, IP, SSID and `sn` fields
by default, and job names with `--redact-names`; a CI grep rejects serial-shaped and private-IP-shaped strings.

- **Default: yes, redacted and with `--redact-names`, after the owner has read the file once.**
- Alternative: keep real captures in a git-ignored directory and commit only synthetic fixtures (tests are then
  weaker against A1-mini specifics).

### D15. Shipped presets and soft limits

- **Default presets: `pla` 220/60, `petg` 250/70, `tpu` 230/35. Soft maxima (ask above): nozzle 280 °C, bed 70 °C.
  Hard maxima (refuse above): nozzle 300 °C, bed 80 °C. Jog step cap 10 mm, default step 1 mm. Extrude 10 mm per call
  (hard 50 mm).** The owner's usual filaments and temperatures may differ; presets are plain config.

### D16. Which Glyphora gaps does the owner want to fix upstream?

The design implements local workarounds for: a render-thread mailbox (`RenderBridge`), no manual ambient ticker for
tests, no per-screen key scopes (prefix collisions throw), prompts that write to stdout when stdout is piped, no
reduced-motion switch, no JPEG decoder without AWT, no time-series chart helper (list: `docs/design/30-tui.md` §7).

- **Default: build locally now, upstream later; nothing in this project waits for Glyphora.**
- If the owner prefers to fix one upstream first, the two with the most leverage are the mailbox and the test ticker.

### D17. Licence duties that a file in the tarball does not settle

`THIRD-PARTY-LICENSES/` holds the licences and notices (M10-07). Three things are left, and nobody has decided them:

- **Source code of the Java runtime in the native binary.** GraalVM CE and OpenJDK are under GPL-2.0 with the Classpath
  Exception; section 3 of that licence asks whoever passes on a binary for the source code or an offer of it. The index
  names the upstream repositories and tags. Is that enough, or shall the release carry a copy or a written offer?
- **Five certificates of Bambu Lab in `bbl-ca.pem`.** They were copied from OpenBambuAPI, whose licence is the GNU Free
  Documentation License 1.3; its text is in the tarball. No terms of Bambu Lab for them are known.
- **The fault texts in `hms_en.json`** are by Bambu Lab, from its public endpoint. No licence for them is known.

There is no default: decide before the tag `v0.1.0`. Alternatives for the last one: ship codes without texts, or ask
Bambu Lab. The JVM tarball is not concerned by the first one.

---

## Facts to verify on the printer (read-only)

"Tool check" commands exist from the milestone named; before that, use the "No tool" column where one exists. All
tool checks send at most `info.get_version` and `pushing.pushall` over MQTT, an FTPS `LIST`, or a passive UDP listen.

| # | Fact | Why it matters | Default assumed |
|---|---|---|---|
| H1 | Firmware version | Developer Mode exists from 01.05.00.00; research covered up to 01.09.00.00 | 01.05 or newer |
| H2 | Does the MQTT broker care about the TLS SNI value? | decides whether `SniOverrideSocket` / `MiniMqtt` is ever needed | no |
| H3 | Are `fun` and/or `flag3` reported, and do bit 29 / `0x10` track Developer Mode? | monitor-only detection | yes; a frame with neither means control is open |
| H4 | What works with Developer Mode **off**: FTPS listing, camera | first-run messaging, capability matrix | unknown; errors are mapped to the Developer Mode hint |
| H5 | Does this printer offer the Developer Mode toggle, and what are LAN Only / Developer Mode set to now? | D7; some configurations reportedly hide it | toggle exists |
| H6 | SSDP announcements: port (2021 or 1990), interval, fields | `discover`, `setup` step 1 | both ports, 8 s window |
| H7 | Is an AMS Lite attached? How many spools? | filament features, `ams_mapping`, scenario fixtures | AMS Lite with up to four spools; external spool otherwise |
| H8 | Which certificate chain does the printer present; is `CN` the serial; does JDK 25 accept it? | trust model (CA + CN vs trust-on-first-use pin) | BBL CA chain, `CN == serial`; fallback pin |
| H9 | `home_flag` bits 0-2 after power-on (before any homing) | the "axis homed" precondition for jog | all clear until homed |
| H10 | Camera: resolution, frame interval, baseline or progressive JPEG, how many viewers | camera pane, D4 alternative B | about 1 fps, one viewer |
| H11 | Report shape: `msg` 0/1 present? `device.*` blocks? cadence while idle and printing; AMS tray arrays in deltas | full-frame detection, merge rules, staleness thresholds | heuristics cover both forms; about 1 report per second while printing |
| H12 | Does the broker accept a second client (this tool beside Bambu Studio, or two instances)? | "one connection per process" rule, `status --watch` beside the TUI | yes for two; limit unknown |
| H13 | SD-card layout: which directories exist (`/cache`, `/timelapse`, `/model`, `/image`, `/logger`, `/data/Metadata`) | files browser, thumbnails for jobs not started here | every directory optional |
| H14 | Does the native binary behave like the jar against the real printer (TLS, MQTT, FTPS)? | D4 | yes (spikes M0-08 / M0-09 passed on loopback) |

### The checks

**H1 firmware.**
No tool: printer screen, `Settings → Device` (shows firmware and serial).
Tool (M6): `bambu doctor` (line `firmware`), or `bambu mqtt dump --save dump.json` and read the `ota` module's
`sw_ver` in the `get_version` reply (`info.module[]`, research 03 §5).
Record: the version string; whether an update is offered.

**H2 SNI.**
Tool (M6): `bambu doctor --verbose` prints the SNI value sent and whether the handshake and CONNACK succeeded. If it
succeeds with the default (the host), the answer is "does not care"; only if it fails, repeat once with
`bambu doctor --verbose -p <profile>` after adding the line `quirks.sni = "serial"` to `profiles.d/<profile>.conf`
(`bambu config path --all` shows where that is).
No tool: `openssl s_client -connect <PRINTER_IP>:8883 </dev/null` and
`openssl s_client -connect <PRINTER_IP>:8883 -servername <SERIAL> </dev/null`; both printing a certificate means the
handshake does not depend on SNI (it says nothing about MQTT acceptance).

**H3 authorization flags.**
Tool (M6): `bambu doctor --verbose` (lines `control`, `fun`, `flag3`), or
`bambu mqtt dump --save dump.json` then `python3 -c 'import json,sys; p=json.load(open("dump.json"))["print"]; print(p.get("fun"), p.get("flag3"))'`.
Run it once in the printer's current mode. If the owner later toggles Developer Mode (D7), run it again and record
both pairs. Expected from research 03 §4.13: `fun` bit 29 set = signature required (example values
`3EC1AFFF9CFF` off, `3EC18FFF9CFF` on).

**H4 without Developer Mode.**
Only meaningful while Developer Mode is off. Tool (M6 / M8 / M11): `bambu doctor --ftp` (opens an FTPS control
connection and lists `/`); from M11 on also `--camera` (opens the camera stream and reads one frame). Do **not** add `--write-test` here;
writes are W4.
No tool, FTPS listing only (the access code must not land in shell history):
`read -rs CODE; curl -sk --ftp-pasv --user "bblp:$CODE" ftps://<PRINTER_IP>:990/; unset CODE` (research 04 §1.6).
Record: listing works yes/no and the FTP reply code; camera first frame yes/no.

**H5 Developer Mode toggle.**
No tool: printer screen, `Settings → WLAN` (labels may differ by firmware, research 03 §7.4): note whether "LAN Only
Mode" and "Developer Mode" entries exist and their current state. **Do not change them for this check.**
Tool (M6): `bambu doctor` capability matrix (`control: ✔/✘`).

**H6 discovery.**
Tool (M6-11): `bambu discover --timeout 30s -v` (passive: binds UDP 2021 and 1990, sends nothing). Record the port
that received datagrams, the interval, and the header names (`USN`, `Location`, `DevModel`, `DevConnect`, …) with
values replaced by placeholders.

**H7 AMS Lite.**
No tool: look at the printer.
Tool (M6): `bambu doctor --verbose` lists modules (`ams_f1/0` = AMS Lite, research 03 §5);
`bambu status -o json` shows `ams` units and trays.
Record: present or not, number of loaded slots, whether RFID spools are in use.

**H8 certificate chain.**
No tool: `openssl s_client -connect <PRINTER_IP>:8883 -showcerts </dev/null 2>/dev/null | openssl x509 -noout -subject -issuer -dates -fingerprint -sha256`
(research 02 §7.1, 04 §6.1). Repeat with port `990`; port `6000` when the camera matters.
Tool (M6): `bambu doctor --verbose` (lines `tls`: issuer, which bundled CA validated the leaf, `CN == serial`, pin).
Record: issuer common name, subject CN shape (serial yes/no), validity dates, whether JDK validation passed or the
trust-on-first-use prompt appeared. Replace the serial and the fingerprint with placeholders in the log.

**H9 homed flags.**
Tool (M6): power-cycle the printer, wait until idle, then `bambu status --field device.homed` (`home_flag` bits 0-2 as
`x`, `y`, `z`). Do not home for this check. The "after `G28`" and "after `M84`" halves are part of gate G5.

**H10 camera.**
Tool (M11): `bambu camera snapshot /tmp/a1.jpg && file /tmp/a1.jpg` (resolution, baseline/progressive);
`bambu camera status`; `bambu camera show --follow` for one minute and note the frame interval. Open Bambu Studio's
camera at the same time and note who loses the stream.
No tool: none worth the trouble (the port speaks a small binary protocol, research 04 §2.1).

**H11 report shape.**
Tool (M6): `bambu mqtt dump --record idle.jsonl --duration 2m` with the printer idle, and once more for ten minutes
during a print started from Bambu Studio (gate G1). The recorder is read-only and redacts by default. Then:
`python3 -c 'import json; [print(sorted(json.loads(l)["payload"].get("print", {}).keys())) for l in open("idle.jsonl") if "\"rx\"" in l]' | sort | uniq -c | sort -rn | head`
(which `print` keys arrive how often; the JSONL line format `{"t","dir","topic","payload"}` is 10-arch §13.2).

**H12 second client.**
Tool (M6): with Bambu Studio connected in LAN mode, run `bambu status`; then run `bambu status --watch` in one
terminal and `bambu tui` in another. Record whether any client is disconnected. Do not try more than three.

**H13 SD layout.**
Tool (M8): `bambu files ls -l /` and `bambu files ls -l /cache` (and `/timelapse`, `/model`, `/image`, `/logger`;
a missing directory is a normal answer).
No tool: the `curl` listing of H4 with the directory appended to the URL.

**H14 native binary.**
Tool (M6): run `bambu doctor --verbose` and `bambu status` with the native binary and with the jar
(`java -jar bambu.jar …`); the outputs must agree. Repeat `bambu files ls /` at M8.

---

## Appendix: facts that need a write (gated, supervised)

Listed so they are not forgotten and not attempted casually. Each is a step of a gate checklist in
`docs/ROADMAP.md`; the design already has a default and a per-printer `quirks` key for each.

| # | Fact | Gate | Designed default |
|---|---|---|---|
| W1 | Temperature path: dedicated `set_nozzle_temp` / `set_bed_temp` or `gcode_line M104/M140` | G2 | try the dedicated command, observe the target, fall back; remember what worked |
| W2 | Is `pause` honoured during `PREPARE`? Do `pause`/`resume`/`stop` at QoS 1 get a reply, and how long until the state changes? | G2 | QoS 1, reply then observe, 5 s + 20-30 s |
| W3 | `project_file.url` form (`file:///sdcard/…` vs `ftp:///…`), leveling key spelling, `ams_mapping` layout | G3 | `file:///sdcard/…`; send both spellings |
| W4 | FTPS writes: is TLS session reuse enforced on the data channel; do `STOR`/`DELE` work with Developer Mode off | G3 | always reuse; map 530/550 to the Developer Mode hint |
| W5 | External-spool load/unload `target` value (254 or 255) | G6 | Studio's reading; behind an extra confirmation |
| W6 | Jog sign convention per axis on a bed-slinger; `home_flag` after `G28` and after `M84`; does `M84` work | G5 | Studio's wrapper; signs of the slicer G-code, Z+ lifts the nozzle (20-cli §8.5.5); `M84` hidden behind `ui.experimental` |
| W7 | Do `camera.*`, `xcam.*`, `system.set_accessories` need Developer Mode | G4 / backlog | assumed yes |

Things deliberately **not** to probe: malformed JSON, firmware-upgrade or reboot commands, signed-command schemes,
more than three simultaneous clients.
