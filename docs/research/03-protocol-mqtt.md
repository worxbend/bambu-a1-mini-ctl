# 03 - Bambu Lab local MQTT protocol (A1 mini, model code N1)

> **Research, in use**, from before the code: still the source for every message that the tool sends or reads. What a
> real printer shows will be added here. The tool is called `bambu` today.

Research date: 2026-12-25. Nothing in this doc was tested against a real printer; it is derived from
reading source code and docs. Every section carries a confidence mark:

- **HIGH** - confirmed in at least two independent code bases (normally BambuStudio + ha-bambulab).
- **MEDIUM** - one code base or one primary doc, plausible, not cross-checked.
- **LOW / UNVERIFIED** - community claim, conflicting sources, or could not be read at all.

Placeholders used throughout: `<SERIAL>` (printer serial, A1 mini serials start with `030`),
`<ACCESS_CODE>` (8-char LAN access code), `<PRINTER_IP>`.

## 0. Sources and reference clones

All clones live under `$SCRATCH/refs/` (abbreviated `refs/` below).
That directory is session scratch and can be wiped; re-clone from the URLs if missing.

| Clone | Upstream | Commit / date | Used for |
|---|---|---|---|
| `refs/OpenBambuAPI` | https://github.com/Doridian/OpenBambuAPI | `cc383a2` 2026-08-07 | `mqtt.md`, `tls.md`, `cloud-x509-auth.md`, `gcode.md`, `examples/ca_cert.pem` |
| `refs/ha-bambulab` | https://github.com/greghesp/ha-bambulab | `ef04318` 2026-12-24 | `custom_components/bambu_lab/pybambu/{bambu_client,models,const,commands,utils}.py` - the most current third-party client |
| `refs/BambuStudio` | https://github.com/bambulab/BambuStudio | `9d78c04` 2026-12-21 | `src/slic3r/GUI/DeviceManager.cpp`, `src/slic3r/GUI/DeviceCore/*` - the vendor's own JSON builders/parsers (ground truth for payload shape; the transport/signing lives in the closed network plugin) |
| `refs/bambulabs_api` | https://github.com/mchrisgm/bambulabs_api | `c34af6d` 2026-08-13 | `bambulabs_api/mqtt_client.py` |
| `refs/bambu-mcp` | https://github.com/schwarztim/bambu-mcp | `c8be014` 2026-07-01 | `src/mqtt-client.ts` (signing implementation), README |
| `refs/bambu-farm` | (already present in refs, Java/Quarkus, uses `camel-quarkus-paho`) | `c0c0bd6` 2026-12-18 | JVM prior art, not read in depth |

Web pages actually read (others returned 402/403 to the fetcher and are marked where relied on):

- https://blog.bambulab.com/firmware-update-introducing-new-authorization-control-system-2/ (Jan 2025, read)
- https://blog.bambulab.com/updates-and-third-party-integration-with-bambu-connect (read)
- https://help.simplyprint.io/en/article/bambu-lab-lan-only-mode-and-developer-mode-how-to-enable-xa0hch/ (last updated 2026-05-25, read)
- https://forum.bambulab.com/t/new-firmware-01-09-00-00-a1-mini/262404 (Nov 2026, read)
- https://wiki.bambulab.com/en/knowledge-sharing/enable-developer-mode - **NOT readable (HTTP 402)**; only search-engine snippets seen
- https://wiki.bambulab.com/en/a1-mini/manual/a1-mini-firmware-release-history - **NOT readable (HTTP 402)**; snippets only
- https://all3dp.com/4/bambu-labs-controversial-authorization-control-hits-budget-3d-printers/ - **NOT readable (HTTP 403)**; snippets only

---

## 1. Connection

**Confidence: HIGH** (OpenBambuAPI `mqtt.md:20-35`, `tls.md`, `examples/mqtt.py:39-44`; ha-bambulab `bambu_client.py:660-691`, `1200-1232`).

| Item | Value |
|---|---|
| Host / port | `<PRINTER_IP>:8883`, MQTT over TLS (no plaintext listener) |
| Protocol | MQTT 3.1.1 (ha-bambulab pins `mqtt.MQTTv311`, `clean_session=True`, `bambu_client.py:669-674`) |
| Username | `bblp` |
| Password | `<ACCESS_CODE>` (LAN access code shown on the printer screen) |
| Client id | Free-form. ha-bambulab uses `ha-bambulab-<uuid4>`. Use a unique id per process (e.g. `a1ctl-<uuid>`); a duplicate id makes the broker kick the older session. |
| Keepalive | 30 s in ha-bambulab (`bambu_client.py:322`), 60 s in the OpenBambuAPI example. Broker drops a client after 1.5 x keepalive without a ping. |
| Subscribe | `device/<SERIAL>/report` (QoS 0). `#` wildcard is accepted locally (`mqtt.md:32`). |
| Publish | `device/<SERIAL>/request` |
| Payload | UTF-8 JSON, one top-level key naming the command class (`print`, `pushing`, `info`, `system`, `camera`, `xcam`, `upgrade`, `security`). ha-bambulab keeps a Latin-1 fallback decoder (`utils.py:619+`) because some firmware emits non-UTF-8 bytes in file names. |
| QoS | BambuStudio publishes `stop`/`pause`/`resume`/`get_version`/`skip_objects` with QoS 1, everything else QoS 0 (`DeviceManager.cpp:1310,1467,1477,1498,1510`). ha-bambulab uses QoS 0 for everything and works. |

### 1.1 TLS

- The printer presents a leaf cert with `CN=<SERIAL>`, issued by Bambu's private CA. It is not a
  public-CA cert and it contains no IP SAN.
- CA bundle: `refs/OpenBambuAPI/examples/ca_cert.pem`, byte-equivalent set in
  `refs/ha-bambulab/custom_components/bambu_lab/pybambu/certs/bambu.cert`. Five certs (checked with `openssl x509`):

  | Subject CN | Issuer CN | Valid | SHA-256 fingerprint (prefix) |
  |---|---|---|---|
  | BBL CA (root, 2022) | BBL CA | 2022-04-04 .. 2032-04-01 | `03:0B:CA:81:CE:CE:18:B7` |
  | BBL CA2 RSA (self-signed) | BBL CA2 RSA | 2025-06-17 .. 2050-06-17 | `E9:8F:19:57:8B:3F:12:4A` |
  | BBL CA2 ECC (self-signed) | BBL CA2 ECC | 2025-06-17 .. 2050-06-17 | `1F:99:D8:46:71:8C:8D:33` |
  | BBL CA2 RSA (cross-signed) | BBL CA | 2025-06-17 .. 2035-06-15 | `3D:13:01:9B:45:A4:FA:8A` |
  | BBL CA2 ECC (cross-signed) | BBL CA | 2025-06-17 .. 2035-06-15 | `E8:98:48:32:24:F9:09:2F` |

  ha-bambulab also ships newer per-model CA files (`bambu_p2s_250626.cert`, `bambu_h2c_251122.cert`,
  `bambu_h3c_260116.cert`, `bambu_x2c_260425.cert`) and loads every `*.cert` in the directory
  (`bambu_client.py:1207-1211`). Whether an A1 mini on late-2026 firmware chains to the 2022 root or
  to CA2 is **UNVERIFIED** - ship the whole bundle and load all of it.
- Hostname check: you connect to an IP but the cert CN is the serial. Correct approach is to send
  SNI = `<SERIAL>` and verify the cert against that name (`tls.md`, `examples/mqtt.py:20-36`).
  ha-bambulab instead sets `check_hostname = False` (still validates the chain) because some users
  hit "IP address mismatch" even with SNI (`bambu_client.py:1216-1217`).
- ha-bambulab clears `VERIFY_X509_STRICT` because the BBL CA lacks a key-usage extension
  (`bambu_client.py:1213-1215`). On the JVM the equivalent risk is PKIX rejecting the CA; test this
  early. **UNVERIFIED on JDK 25.**
- ha-bambulab caps TLS at 1.2 because P2S firmware 01.02.00.00 hangs on a TLS 1.3 ClientHello
  (`bambu_client.py:1218-1220`). Not reported for the A1 mini, but capping at TLS 1.2 is harmless.

**Recommended JVM approach:** build an `SSLContext` from a `TrustManagerFactory` seeded with the
bundled BBL CA PEMs; set `SSLParameters.setServerNames(List.of(new SNIHostName(<SERIAL>)))` and do the
CN check yourself (compare leaf CN to the configured serial) with endpoint identification disabled;
offer `--insecure` as an explicit opt-out, never the default. A cert-pinning mode (trust on first use,
store the leaf fingerprint in the profile) is a good fallback if PKIX rejects the CA.

### 1.2 Connect sequence used by every working client

1. TLS connect, MQTT CONNECT with `bblp` / access code.
2. On CONNACK 0: subscribe `device/<SERIAL>/report`.
3. Publish `info.get_version`, then `pushing.pushall` (`bambu_client.py:701-704`).
4. First message received confirms the device; start a 60 s no-data watchdog.

CONNACK refusal code 5 (not authorized) means wrong access code or wrong serial in the topic
(`bambu_client.py:805-812`). Do not retry in a tight loop on code 5.

---

## 2. Message envelope and `sequence_id`

**Confidence: HIGH** (`mqtt.md:47-77`; BambuStudio `DevUtil.h:21-22,49`, `DeviceManager.hpp:210`).

Request:

```json
{ "<class>": { "sequence_id": "20001", "command": "<name>", "...": "..." } }
```

Reply (on the report topic) echoes the request fields plus `result` and `reason`:

```json
{ "print": { "sequence_id": "20001", "command": "pause", "param": "", "result": "success", "reason": "" } }
```

- `sequence_id` is a **string holding a decimal integer**. The printer echoes it, so it is the only
  request/response correlation key.
- BambuStudio uses a process-wide counter starting at 20000 and treats 20000..29999 as "mine"
  (`STUDIO_START_SEQ_ID`/`STUDIO_END_SEQ_ID`); command errors are only surfaced for that range.
  ha-bambulab sends the literal `"0"` on every command and never correlates. bambulabs_api sends
  `"10000000"` for `project_file`. So the printer does not validate the value.
- Recommendation: own counter starting at a distinct base (e.g. 40000), wrap at 65535, keep a
  `Map<String, CompletableFuture<Reply>>` with a timeout (3-5 s). Do not reuse the 20000-29999 range
  so Bambu Studio running in parallel does not pop error dialogs for our failures.
- `result` is **case-insensitive** (`"success"` / `"SUCCESS"` / `"fail"` / `"failed"`), `mqtt.md:71`.
- Failure replies can carry `err_code` (int). Known: `84033543` = `0x05024007` "mqtt message verify
  failed" (unsigned command rejected), `0x05024009` malformed signature envelope
  (`cloud-x509-auth.md` auth table; bambu-mcp README line 241 gives the decimal form).
- Unsolicited `push_status` messages carry their own printer-side `sequence_id`; ignore it for
  correlation.
- Not every command produces a reply. `gcode_line` usually does; `ledctrl` does; several AMS
  commands are documented as "TODO" in OpenBambuAPI. Treat a missing reply as "unknown", then confirm
  via the next status delta.

---

## 3. Status reporting: full vs delta, `pushall`

**Confidence: HIGH** for the merge requirement; **MEDIUM** for the exact rate limits.

- X1 series pushes the full `print` object every time. **P1 and A1 series push only changed keys**
  (`mqtt.md:141`, `mqtt.md:1102-1103`). Every pybambu parser is written as
  `x = data.get("key", previous)` for that reason (e.g. `models.py:1985-2065`).
- The client must keep a state document and **deep-merge** each `print` delta into it.
  Merge rules that match what the reference clients do:
  - scalar: replace;
  - object (`ams`, `ipcam`, `upgrade_state`, `online`, `xcam`, `upload`, `net`): merge key by key;
  - `ams.ams[]`: merge by `id`, and inside each unit merge `tray[]` by `id`. A tray that arrives with
    only `{"id":"N"}` in a *full* message is an empty slot; in a delta a short tray means "only these
    keys changed";
  - `hms`, `lights_report`, `stg`, `s_obj`: replace the whole array.
- `print.msg`: `0` = full message, `1` = diff (`DeviceManager.cpp:2790-2816`). When absent in LAN
  mode Studio treats the packet as full. Use `msg == 0` (or the reply to our own `pushall`) as the
  signal to reset the base document.
- Some fields are only present in full frames (`fun`, `fun2`, `flag3`, `cfg`, `aux`, `stat`); keep
  the last value (`models.py:7294-7308`).

### `pushing.pushall`

```json
{ "pushing": { "sequence_id": "40001", "command": "pushall", "version": 1, "push_target": 1 } }
```

(`DeviceManager.cpp:1401-1405`; ha-bambulab omits `version`/`push_target`, `commands.py:87`.)
The reply is an ordinary `print` / `push_status` message with `msg: 0`.

Rate limits:

- OpenBambuAPI: do not send more often than every **5 minutes** on a P1P, "may cause lag due to its
  hardware limitations" (`mqtt.md:143-144`). The A1 mini runs the same ESP32-class comms board, so
  apply the same rule. **MEDIUM**
- BambuStudio itself enforces only a 3 s minimum between pushalls (`REQUEST_PUSH_MIN_TIME`,
  `DeviceManager.hpp:41`) and 15 s between `pushing.start` (`REQUEST_START_MIN_TIME`).
- Policy for this tool: one `pushall` on connect, one on explicit user refresh (debounced to >= 5 s),
  and never on a timer. One-shot CLI commands (`status`) connect, pushall once, print, disconnect.

### `pushing.start` / `pushing.stop`

```json
{ "pushing": { "sequence_id": "40002", "command": "start" } }
```

ha-bambulab sends `start` when its 60 s watchdog sees no data (`bambu_client.py:889-892`). Idle
printers do go quiet for long periods; silence is not by itself a dead connection.

### Report cadence

Roughly one delta per second while printing; sparse when idle. **MEDIUM** (commonly stated, not
measured here).

### `mc_print.push_info`

Unsolicited log lines, e.g. `{"mc_print":{"command":"push_info","param":"[AMS][TASK]ams0 temp:18.4;humidity:30%;humidity_idx:4","sequence_id":"83"}}`
(`mqtt.md:1105-1145`). Useful for a TUI log pane. **MEDIUM** on whether A1 firmware emits these.

---

## 4. `print` report field reference (A1 mini relevant)

Sample full payload for an A1 (same family, N2S): `refs/ha-bambulab/custom_components/bambu_lab/pybambu/mock_data/MOCK-A1.json`
(keys `pushall` and `get_version`). No A1 mini capture is in any clone; treat A1 as the template and
verify against a real capture during implementation.

**Typing warning (HIGH):** the same field can be a number on one firmware and a string on another.
BambuStudio checks both for `mc_percent`, `mc_remaining_time`, `mc_print_stage`
(`DeviceManager.cpp:3290-3315`). Fan speeds, `tray_now`, `nozzle_diameter`, `wifi_signal`, AMS
`humidity`/`temp` are strings. Parse leniently: accept number or numeric string everywhere.

### 4.1 Job state and progress - HIGH

| Field | Type | Meaning |
|---|---|---|
| `gcode_state` | string | `IDLE`, `PREPARE`, `SLICING`, `RUNNING`, `PAUSE`, `FINISH`, `FAILED`, plus `INIT`, `OFFLINE` (list from `const.py:248-259`, upper-cased on the wire). Unknown values must not crash the parser. |
| `mc_percent` | int | 0-100. Keeps the previous job's value during `PREPARE`/`SLICING`; show 0 there (`models.py:1996-1998`). |
| `mc_remaining_time` | int | **minutes** remaining (Studio multiplies by 60, `DeviceManager.cpp:3311`). |
| `layer_num` / `total_layer_num` | int | current / total layer. |
| `gcode_file_prepare_percent` | string | download/prepare progress before the job starts. |
| `gcode_start_time` | string | unix seconds. |
| `subtask_name` | string | human job name (3mf title). Can arrive after `RUNNING` (`models.py:2020-2033`). |
| `gcode_file` | string | file being printed, e.g. `Metadata/plate_1.gcode` or an SD path. |
| `print_type` | string | `idle`, `local`, `cloud`, `system` (`const.py:292`). |
| `task_id`, `subtask_id`, `project_id`, `profile_id` | string | `"0"` for local jobs. |
| `plate_idx` | int | plate being printed (newer firmware). |
| `mc_print_stage` | string/int | coarse stage; `mc_print_sub_stage` int. Prefer `stg_cur`. |
| `mc_print_line_number` | string | current gcode line. |
| `stg_cur` | int | current stage code, table 4.2. |
| `stg` | int[] | planned stage list for the job. |
| `s_obj` | int[] | skipped object ids. |
| `queue_number`, `queue_total`, `queue_est`, `queue_sts` | int | cloud queue, irrelevant in LAN. |
| `fail_reason` | string | legacy; prefer `print_error`. |
| `lifecycle`, `mess_production_state` | string | `product` / `active`; ignore. |

### 4.2 `stg_cur` stage codes - HIGH (table copied from `const.py:114-199`)

| Code | Stage | Code | Stage |
|---|---|---|---|
| -1 | idle (X1) | 255 | idle (P1/A1) |
| 0 | printing | 1 | auto bed leveling |
| 2 | heatbed preheating | 3 | sweeping XY mech mode (vibration comp.) |
| 4 | changing filament | 5 | M400 pause |
| 6 | paused: filament runout | 7 | heating hotend |
| 8 | calibrating extrusion | 9 | scanning bed surface |
| 10 | inspecting first layer | 11 | identifying build plate type |
| 12 | calibrating micro lidar | 13 | homing toolhead |
| 14 | cleaning nozzle tip | 15 | checking extruder temperature |
| 16 | paused by user | 17 | paused: front cover falling |
| 18 | calibrating micro lidar | 19 | calibrating extrusion flow |
| 20 | paused: nozzle temperature malfunction | 21 | paused: heat bed temperature malfunction |
| 22 | filament unloading | 23 | paused: skipped step |
| 24 | filament loading | 25 | calibrating motor noise |
| 26 | paused: AMS lost | 27 | paused: low heat-break fan speed |
| 28 | paused: chamber temperature control error | 29 | cooling chamber |
| 30 | paused by user gcode | 31 | motor noise showoff |
| 32 | paused: nozzle filament covered | 33 | paused: cutter error |
| 34 | paused: first layer error | 35 | paused: nozzle clog |
| 36-38 | absolute accuracy check/calibration | 39 | calibrate nozzle offset |
| 40 | bed level high temperature | 41 | check quick release |
| 42 | check door and cover | 43 | laser calibration |
| 44 | check platform | 45-46 | birdseye camera check/calibrate |
| 47-48 | bed level phase 1/2 | 49 | heating chamber |
| 50 | heated bed cooling | 51 | print calibration lines |
| 52 | check material | 53 | calibrating live view camera |
| 54 | waiting for heatbed temperature | 55 | check material position |
| 56-62 | cutter/blade/camera offset calibration (H2/laser models) | 63 | waiting chamber temp equalize |
| 64 | preparing hotend | 65 | calibrating nozzle clumping detection |
| 66 | purifying chamber air | 67-70 | rotary/purge-chute/cooling/centering moves |
| 71 | active arc fitting | 72 | hotend type detection |
| 73-75 | build plate / heatbed foreign-object detection | 76 | pre-extrusion before printing |
| 77 | preparing AMS | 82 | heatbed stabilizing |

Note the mock A1 reports `stg_cur: 0` while `gcode_state` is `IDLE`. **Never derive "printing" from
`stg_cur` alone; gate on `gcode_state`.** Unknown codes: render `stage <n>`.

### 4.3 Temperatures - HIGH

| Field | Type | Notes |
|---|---|---|
| `nozzle_temper` / `nozzle_target_temper` | float / number | deg C, e.g. `27.8125`. |
| `bed_temper` / `bed_target_temper` | float / number | deg C. |
| `chamber_temper` | number | **A1 mini has no chamber sensor**; the A1 mock reports a constant `5`. Hide it (ha-bambulab gates on `Features.CHAMBER_TEMPERATURE`). |

Newer firmware lines (H2/P2/X2) move these under `print.device.{extruder,bed,ctc}.info` with packed
ints (`models.py:956,977,1003`). pybambu reads the `device.*` form first and falls back to the flat
fields. Whether A1 mini firmware 01.08+/01.09 has started emitting `device.*` is **UNVERIFIED**; write
the parser the same way (prefer `device.*` when present, else flat).

### 4.4 Fans - HIGH for encoding

| Field | Fan | A1 mini |
|---|---|---|
| `cooling_fan_speed` | part cooling | present |
| `heatbreak_fan_speed` | hotend heat-break | present |
| `big_fan1_speed` | auxiliary | no aux fan on A1 mini (reads `"0"`) |
| `big_fan2_speed` | chamber | none (reads `"0"`) |
| `fan_gear` | int | packed raw value, ignore |

Encoding: **string holding 0..15** (PWM steps). Percent = `ceil((v / 15 * 100) / 10) * 10`
(`utils.py:190-204`) - rounded up to the next 10 % so the display does not flicker between adjacent
raw steps. Setting a fan uses a 0-255 scale via G-code (section 6.4).

### 4.5 Speed - HIGH

| Field | Meaning |
|---|---|
| `spd_lvl` | 1 silent, 2 standard, 3 sport, 4 ludicrous (`const.py:268`; BambuStudio `DevDefs.h:195-203` names them SILENCE/NORMAL/RAPID/RAMPAGE). |
| `spd_mag` | int percent magnitude (100 at standard). Commonly quoted 50 / 100 / 124 / 166 for levels 1-4 - **MEDIUM**, display the reported number rather than a hardcoded table. |

### 4.6 Errors: `print_error` and `hms` - HIGH for decoding

**`print_error`** (int, 0 = none). Format as 8 hex digits and split 4-4:
`117473286` -> `07008006` -> `0700_8006` (`models.py:6934-6947`).
Known special values: `0x07FF8007` / `0x07FE8007` = printer waits for Retry/Continue after an
external-spool load; answer with `ams_control` `done` or `resume` (`const.py:236-240`).
`50348044` (`0x0300400C`) is a "print cancelled" marker ha-bambulab special-cases (`models.py:2191`).

**`hms`** is an array of `{ "attr": <uint32>, "code": <uint32> }`. Build the 16-hex-digit code
(`models.py:7006-7009`):

```
HMS_{attr>>16:04X}_{attr&0xFFFF:04X}_{code>>16:04X}_{code&0xFFFF:04X}   e.g. HMS_0300_0100_0001_0007
```

- Module = `(attr >> 24) & 0xFF`: `0x03` mc, `0x05` mainboard, `0x07` ams, `0x08` toolhead,
  `0x0C` xcam (`const.py:391-398`).
- Severity = `code >> 16`: 1 fatal, 2 serious, 3 common, 4 info (`const.py:383-389`).
- `0C00_0300_0003_000B` is routine ("inspecting first layer"), not an error (`const.py:401-405`).
- Wiki link pattern: `https://wiki.bambulab.com/en/x1/troubleshooting/hmscode/<code with underscores>`
  (exact per-model URL comes from `wiki_links.json.gz`).

**Where the text tables live:**

- Live source: `https://e.bambulab.com/query.php?lang=<lang>&d=<serial prefix>`; A1 mini prefix is
  `030` (`refs/ha-bambulab/scripts/update_error_text.py:21-33,71`). Returns JSON
  `{result:0, data:{device_hms:{...}, device_error:{...}}}`. This is a Bambu cloud endpoint: only hit
  it from a dev-time generator script, never at runtime (the tool is LAN-only).
- Vendored, already processed: `refs/ha-bambulab/custom_components/bambu_lab/pybambu/hms_error_text/hms_<lang>.json.gz`
  (24 languages) plus `wiki_links.json.gz`; uncompressed copies in `refs/ha-bambulab/scripts/hms_error_text/`.
  Structure: `{"device_hms": {"<16 hex>": {"<message>": ["<model>", ...]}}, "device_error": {"<8 hex>": {...}}}`.
  Lookup strips underscores, prefers a message whose model list contains `A1MINI`, then one with an
  empty list, then falls back to `en` (`utils.py:325-366`).
- Plan: add a build-time task that regenerates an `hms_en.json` resource filtered to `A1MINI` + generic
  entries. ha-bambulab is MIT licensed (`refs/ha-bambulab/LICENSE`), but the message texts themselves
  are Bambu Lab's; prefer regenerating from the endpoint over copying the processed files.

### 4.7 AMS (`ams` object) incl. AMS Lite - HIGH for structure, MEDIUM for AMS Lite specifics

```jsonc
"ams": {
  "ams": [ { "id": "0", "humidity": "5", "temp": "0.0", "tray": [ { /* tray */ }, ... ] } ],
  "ams_exist_bits": "1",        // hex bitmask of present AMS units
  "tray_exist_bits": "f",       // hex bitmask of slots holding filament
  "tray_is_bbl_bits": "f",      // slots with Bambu RFID spool
  "tray_read_done_bits": "f", "tray_reading_bits": "0",
  "tray_now": "255", "tray_pre": "255", "tray_tar": "255",
  "version": 2, "insert_flag": true, "power_on_flag": false
}
```

- `tray_now` / `tray_tar` / `tray_pre` (strings): global tray index = `ams_id * 4 + slot`;
  **`254` = external spool, `255` = none** (`mqtt.md:251`, `models.py:6017-6048`). Values
  128..135 are single-slot AMS HT units, whose unit id is also their tray index (`models.py`, `tray_now >= 80`;
  Studio's `command_ams_change_filament` sends `target = ams_id` for them).
- Tray keys: `id`, `tray_type` (`PLA`, `PETG`, ...), `tray_sub_brands`, `tray_color` (`RRGGBBAA`),
  `cols` (multi-colour list), `ctype`, `tray_info_idx` (filament profile id, e.g. `GFA00`; `P...` ids
  are user presets), `tray_id_name`, `tag_uid`, `tray_uuid` (all zeros = no RFID), `remain`
  (percent, -1 unknown), `tray_weight`, `tray_diameter`, `nozzle_temp_min`/`max`, `bed_temp`,
  `bed_temp_type`, `tray_temp`/`tray_time` (older: `drying_temp`/`drying_time`), `xcam_info`,
  `k` (pressure advance), `n`, `cali_idx`.
- **AMS Lite on the A1 mini**: reported as unit `id "0"` with 4 trays, identified in `get_version`
  by module name `ams_f1/0` with `hw_ver` like `AMS_F102` (`models.py:5867-5894`). It has no
  humidity/temperature sensor: the mock shows `humidity: "5"`, `temp: "0.0"`. ha-bambulab only exposes
  AMS humidity/temperature/remaining on A1 printers from firmware `01.06.10.33` (`models.py:446-449`,
  `488-492`, `518-521`), which is when A1 printers gained support for the regular AMS units. So on an
  A1 mini the attached unit can be an AMS Lite **or** (newer firmware) an AMS 2 Pro / AMS HT - detect
  from the module name, do not assume. **MEDIUM**
- `humidity` is an index 1..5; newer payloads add `humidity_raw` (percent) (`models.py:6108-6109`).
  Direction of the index (which end is dry) - **UNVERIFIED**, show the raw percent when present.
- `ams_status` (int): high byte = main state (`0x00` idle, `0x01` filament change, `0x02` RFID
  identifying, `0x03` assist/filament loaded, `0x04` calibration, `0x10` self check, `0x20` debug),
  low byte = sub step during a change (`0x02` heating nozzle, `0x03` cutting, `0x04` pulling back,
  `0x05`/`0x06` pushing new filament, `0x07` purging, `0x08`/`0x0B` checking position)
  (`const.py:205-234`). Good source for a TUI filament-change progress strip.
- `ams_rfid_status` (int), `hw_switch_state` (int, non-zero = filament present at the toolhead
  sensor on single-extruder printers, `models.py:6050-6051`).
- `filam_bak` (array): auto-refill backup groups.

### 4.8 `vt_tray` (external spool) - HIGH

Same shape as a tray, `id: "254"`. On an A1 mini without AMS this is the only filament slot. Newer
firmware may send `vir_slot` (array) instead of / in addition to `vt_tray` (`models.py:6694-6701`);
read both.

### 4.9 Lights, camera, network, misc - HIGH unless noted

| Field | Shape | Notes |
|---|---|---|
| `lights_report` | `[{"node":"chamber_light","mode":"on"|"off"|"flashing"}]` | On the A1 family the only node is `chamber_light` (the toolhead/camera LED). `work_light` is X1-only. |
| `ipcam` | `{ipcam_dev:"1", ipcam_record:"enable"|"disable", timelapse:"enable"|"disable", resolution:"1080p", tutk_server:"disable", mode_bits:3}` | A1 mini has no RTSP; `rtsp_url` is absent. Its camera is the JPEG-over-TLS stream on TCP 6000 (`bambu_client.py:110-129`), documented separately. |
| `wifi_signal` | string `"-48dBm"` | strip `dBm`, parse int (`models.py:5036`). |
| `online` | `{ahb:bool, rfid:bool, version:int}` | accessory board presence flags. |
| `net` | `{conf:int, info:[{ip:int, mask:int}]}` | `ip` is a little-endian packed IPv4 (`utils.py:268-270`). |
| `sdcard` | bool | legacy presence flag; prefer `home_flag` bits 8-9. |
| `nozzle_diameter` | string `"0.4"` | A1 mini options 0.2 / 0.4 / 0.6 / 0.8. |
| `nozzle_type` | string | `stainless_steel`, `hardened_steel` (more values in BambuStudio `DevNozzleSystem.cpp:864+`). |
| `upload` | `{status, progress, message}` | cloud upload status; mostly irrelevant in LAN. |
| `upgrade_state` | see 4.10 | |
| `xcam` | see 4.11 | |
| `k`, `cali_version` | string / int | active pressure-advance K. |
| `fun`, `fun2`, `flag3`, `cfg`, `aux`, `stat` | hex strings / int | capability bitfields, see 4.13. |
| `force_upgrade` | bool | |

### 4.10 `upgrade_state` - MEDIUM

```json
{ "sequence_id": 0, "progress": "", "status": "IDLE", "consistency_request": false, "dis_state": 0,
  "err_code": 0, "force_upgrade": false, "message": "0%, 0B/s", "module": "", "new_version_state": 2,
  "cur_state_code": 0, "new_ver_list": [] }
```

- `new_version_state`: `1` = update available, `2` = up to date (`models.py:1421-1440`).
- `new_ver_list`: `[{"name":"ota","cur_ver":"01.08.01.00","new_ver":"01.09.00.00"}, ...]`.
- `status`: `IDLE`, `UPGRADE_SUCCESS`, `UPGRADE_FAIL`, plus in-progress states; `progress` is a
  string percent and may be `""`.
- In LAN Only mode the printer cannot reach the cloud, so `new_ver_list` will normally stay empty.

### 4.11 `xcam` - MEDIUM for A1 mini

X1 reports `first_layer_inspector`, `spaghetti_detector`, `printing_monitor`,
`buildplate_marker_detector`, `print_halt`, `halt_print_sensitivity`, `allow_skip_parts`. The A1 mock
reports only `{"buildplate_marker_detector": true}`. The A1 mini has no lidar; expect a small subset.
Render whatever keys are present rather than a fixed list.

### 4.12 `home_flag` bits - HIGH (ha-bambulab `const.py:408-431` + BambuStudio `DeviceManager.cpp:1107-1149`)

Signed 32-bit int on the wire (can be negative); treat as unsigned.

| Bit | Mask | Meaning |
|---|---|---|
| 0 | `0x00000001` | X axis homed |
| 1 | `0x00000002` | Y axis homed |
| 2 | `0x00000004` | Z axis homed |
| 3 | `0x00000008` | 220 V mains |
| 4 | `0x00000010` | auto-recovery from step loss enabled |
| 5 | `0x00000020` | camera recording |
| 7 | `0x00000080` | AMS calibrate-remaining enabled |
| 8-9 | `0x00000300` | SD card state: 0 none, 1 normal, 2 abnormal, 3 read-only (`DevStorage.h:17-23`) |
| 10 | `0x00000400` | AMS auto-switch (auto refill) |
| 15 | `0x00008000` | supports flow calibration (Studio) |
| 16 | `0x00010000` | supports PA calibration (Studio) |
| 17 | `0x00020000` | prompt sound allowed |
| 18 | `0x00040000` | wired network |
| 19 | `0x00080000` | filament tangle detect supported |
| 20 | `0x00100000` | filament tangle detected |
| 21 | `0x00200000` | supports motor-noise calibration |
| 22 | `0x00400000` | supports user presets (Studio) |
| 23 | `0x00800000` | door open (X1 only) |
| 26 | `0x04000000` | P1S upgrade kit installed |
| 27 | `0x08000000` | P1S upgrade kit supported |
| 29 | `0x20000000` | supports air-print detection (Studio) |

The idle A1 of `MOCK-A1.json` (`863847839`) has bits 18 and 20 set although an A1 has no Ethernet port and nothing is
printing: do not read "wired" or "tangle detected" from them on the A1 family until a capture of the A1 mini settles it.
**UNVERIFIED**

Bits 15/16 conflict between the two sources only in that ha-bambulab leaves them unnamed.

### 4.13 Capability / authorization flags - HIGH for `fun` bit 29, MEDIUM for `flag3`

- `fun` (hex string, e.g. `"3EC1AFFF9CFF"`): **bit 29 (`0x20000000`) = MQTT signature required**,
  i.e. Authorization Control is active (`const.py:434-437`). Captured values in the source:
  `3EC1AFFF9CFF` dev mode disabled, `3EC18FFF9CFF` dev mode enabled.
- Some firmware reports an empty `fun` and signals the same thing through `flag3` (int). Constants:
  `AUTHORIZATION_CONTROL_ENABLED = 0x10`, `AUTHORIZATION_CONTROL_SUPPORTED = 0x10000`
  (`const.py:448-452`). The code comment at `models.py:7299-7302` says "bit 16" while the constant
  tested is `0x10` (bit 4) - the source is internally inconsistent; test `flag3 & 0x10` like the code
  does and verify on the real printer.
- Rule: if `fun` is non-empty it is authoritative; otherwise use `flag3` (`models.py:7309-7315`).
- **Use this at connect time to tell the user "Developer Mode is off; controls are read-only".**
- Other `fun` bits per BambuStudio (`DeviceManager.cpp:4868-4889`): 2 = 220 V, 6 flow cali, 7 PA
  cali, 10 motor-noise cali, 28 internal timelapse, 39 `set_bed_temp` MQTT command supported,
  49 part-skip supported. `fun2` bit 5 = remote AMS drying.

---

## 5. `info.get_version`

**Confidence: HIGH.**

```json
{ "info": { "sequence_id": "40003", "command": "get_version" } }
```

Reply: `info.module[]` with `{name, project_name, product_name, sw_ver, hw_ver, sn, loader_ver, flag}`.

- Module names on the A1 family: `ota` (the user-visible firmware version - compare this one),
  `esp32` (comms board), `mc` (motion controller), `th` (toolhead), `ams_f1/0` (AMS Lite).
- Model detection (`utils.py:397-470`): `project_name == "N1"` (with `hw_ver` `AP04`/`AP05`/`AP07` on
  the `esp32` module) = A1 mini; `N2S` = A1. Newer firmware leaves `project_name` empty and sets
  `product_name: "Bambu Lab A1 mini"` on the `ota` module. Check both.
- The printer serial is the `sn` of the `ota` module.

---

## 6. Commands

Notation: replace `"sequence_id": "N"` with the running counter. Topic is always
`device/<SERIAL>/request`. "Signed" column = needs Developer Mode (or a signature) on firmware with
Authorization Control; see section 7.

### 6.1 Job control - HIGH

```json
{ "print": { "sequence_id": "N", "command": "pause",  "param": "" } }
{ "print": { "sequence_id": "N", "command": "resume", "param": "" } }
{ "print": { "sequence_id": "N", "command": "stop",   "param": "" } }
```

(`DeviceManager.cpp:1470-1511`, QoS 1.) `stop` is irreversible: the job cannot be resumed.
`resume` is also how a filament-runout / HMS pause is cleared after the user fixed the cause.

Error-dialog variants Studio sends (`DeviceManager.cpp:1513-1562`) - MEDIUM:

```json
{ "print": { "sequence_id": "N", "command": "resume", "err": "07008006", "param": "reserve", "job_id": "<subtask_id>" } }
{ "print": { "sequence_id": "N", "command": "ignore", "err": "07008006", "param": "reserve", "job_id": "<subtask_id>" } }
{ "print": { "sequence_id": "N", "command": "clean_print_error", "subtask_id": "<id>", "print_error": 117473286 } }
```

### 6.2 Speed - HIGH

```json
{ "print": { "sequence_id": "N", "command": "print_speed", "param": "2" } }
```

`param` is a **string**: `"1"` silent, `"2"` standard, `"3"` sport, `"4"` ludicrous. Only meaningful
while a job is running.

### 6.3 Skip objects - HIGH

```json
{ "print": { "sequence_id": "N", "command": "skip_objects", "obj_list": [206, 311] } }
```

Ids are `identify_id` values from `Metadata/slice_info.config` in the 3mf. State comes back as `s_obj`.

### 6.4 Raw G-code: `gcode_line` - HIGH for shape, see caveats

```json
{ "print": { "sequence_id": "N", "command": "gcode_line", "param": "G28\n" } }
```

`param` may hold several lines separated by `\n`; end with `\n`. Studio also adds `"user_id"`
(optional). Useful lines, all taken from code that ships today:

| Action | G-code | Source |
|---|---|---|
| Home all | `G28\n` (Studio sends `G28 X\n` while printing) | `DevAxisCtrl.cpp:23`, `commands.py:216` |
| Jog X/Y/Z | `M211 S\nM211 X1 Y1 Z1\nM1002 push_ref_mode\nG91 \nG1 X10.0 F3000\nM1002 pop_ref_mode\nM211 R\n` | `DevAxisCtrl.cpp:57`, `commands.py:215` |
| Extrude / retract | `M83 \nG0 E10.0 F900\n` (negative E retracts) | `DevAxisCtrl.cpp:59`, `commands.py:217` |
| Nozzle target | `M104 S220\n` | `DeviceManager.cpp:1656` |
| Bed target | `M140 S60\n` | `DeviceManager.cpp:1636` |
| Heaters off | `M104 S0\nM140 S0\n` | derived |
| Part fan | `M106 P1 S<0-255>\n` | `DevFan.cpp:66`, `utils.py:207-223` |
| Aux fan / chamber fan | `M106 P2 S..` / `M106 P3 S..` (not fitted on A1 mini) | same |
| AMS: read RFID of tray | `M620 R<global_tray>\n` | `DeviceManager.cpp:1873` |
| AMS: calibrate | `M620 C<ams_id> \n` | `DeviceManager.cpp:1826` |
| Motors off | `M84\n` | standard Marlin, **UNVERIFIED on A1** |

Notes:

- Jog sign: on bed-slinger machines (A1 family, "not CoreXY") Studio **negates Y and Z** before
  building the G-code (`DevAxisCtrl.cpp:48-53`). That compensates for its pad: the Z "up" button passes
  `-10` (`StatusPanel.cpp`, `on_axis_ctrl_z_up_10`), so an A1 receives `G1 Z10.0`, and `G1 Z+` lifts the
  nozzle as in the slicer's own A1 mini end G-code (`G1 Z{max_layer_z + 100.0}`). A tool whose Z+ means
  "nozzle up" must therefore **not** negate. Test with a 1 mm move.
- `M211 S` / `M211 R` save/restore soft endstops; `M211 X1 Y1 Z1` keeps them enabled during the jog.
  Keep the whole wrapper - it is what stops a jog from crashing into the frame.
- Fan percent to PWM: `ceil(255 * pct / 100)` after rounding pct to a multiple of 10 (`utils.py:218-219`).
- Temperature via G-code may be refused on newer firmware: bambulabs_api only trusts `M104`/`M140`
  on A1 firmware `<= 01.04` (`mqtt_client.py:25-31`) and otherwise falls back to dedicated commands.
  BambuStudio uses `set_bed_temp` when `fun` bit 39 is set and `M140` otherwise; for the nozzle it has
  both `M104` and a newer `set_nozzle_temp`:

  ```json
  { "print": { "sequence_id": "N", "command": "set_bed_temp", "temp": 60 } }
  { "print": { "sequence_id": "N", "command": "set_nozzle_temp", "extruder_index": 0, "target_temp": 220 } }
  ```

  (`DeviceManager.cpp:1623-1682`.) Which path current A1 mini firmware honours is **UNVERIFIED**:
  implement capability detection (`fun` bit 39), try the dedicated command, fall back to G-code, and
  always confirm by watching `*_target_temper` in the next delta.
- Newer dedicated motion commands exist in Studio behind capability flags (`back_to_center`,
  `xyz_ctrl`, `set_extrusion_length`, `set_fan`; `DevAxisCtrl.cpp:14-45`, `DevFan.cpp:81-94`,
  `DeviceManager.cpp:2053-2064`). The flags that enable them are for newer models; assume the A1 mini
  uses the G-code path. **MEDIUM**
- G-code sent during a running job is executed in-line with the job. See section 8.

### 6.5 Start a print from a 3mf: `project_file` - HIGH for the core fields, MEDIUM for A1-mini URL form

The file must already be on the printer's SD card (uploaded over FTPS port 990, same `bblp` /
access-code credentials - see the FTP research doc). A `.gcode.3mf` / `.3mf` that was **sliced** (it
must contain `Metadata/plate_<n>.gcode`).

```json
{
  "print": {
    "sequence_id": "N",
    "command": "project_file",
    "param": "Metadata/plate_1.gcode",
    "url": "file:///sdcard/my_model.gcode.3mf",
    "subtask_name": "my_model.gcode.3mf",
    "project_id": "0", "profile_id": "0", "task_id": "0", "subtask_id": "0",
    "md5": "",
    "bed_type": "auto",
    "timelapse": false,
    "bed_leveling": true,
    "auto_bed_leveling": 1,
    "flow_cali": false,
    "extrude_cali_flag": 0,
    "vibration_cali": false,
    "layer_inspect": false,
    "use_ams": true,
    "ams_mapping": [0, -1, 2]
  }
}
```

| Field | Meaning |
|---|---|
| `param` | path of the plate gcode **inside the 3mf**: `Metadata/plate_<plate index>.gcode`, 1-based. |
| `url` | where the 3mf is. ha-bambulab uses `file:///sdcard/<path>` for A1 / A1 mini / P1 / X1 and `ftp:///<path>` for newer models (`const.py:46-56`, `utils.py:106-111`). bambulabs_api uses `ftp:///<filename>` for all models (`mqtt_client.py:507`). OpenBambuAPI lists `file:///mnt/sdcard` and `ftp:///...` (`mqtt.md:837`). Start with `file:///sdcard/<path>`; keep `ftp:///<path>` as a fallback. **MEDIUM** |
| `file` | optional file name; not needed when `url` has the full path. |
| `subtask_name` | name shown on the printer screen and echoed in status. |
| `project_id`, `profile_id`, `task_id`, `subtask_id` | `"0"` for local prints. |
| `md5` | optional, upper-case hex MD5 of the 3mf; empty is accepted. |
| `bed_type` | `"auto"` for local prints; also seen `"textured_plate"`. Values in Studio: `cool_plate`, `eng_plate`, `hot_plate`, `textured_plate`. |
| `timelapse` | bool. |
| `bed_leveling` | bool. **Spelling differs between sources**: pybambu/bambulabs_api send `bed_leveling`; OpenBambuAPI documents `bed_levelling` (`mqtt.md:842`). Send `bed_leveling` (the two working clients) and additionally the integer `auto_bed_leveling` (0/1; Studio's `PrintParams.auto_bed_leveling` also allows 2 = auto-decide, `bambu_networking.hpp:274`). |
| `flow_cali` + `extrude_cali_flag` | bool + int 0/1, flow dynamics (pressure advance) calibration. ha-bambulab sends both because newer printers decide from the int fields and calibrate anyway when they are missing (`utils.py:95-98`). |
| `vibration_cali` | bool. |
| `layer_inspect` | bool, first-layer inspection; no lidar on A1 mini, send `false`. |
| `use_ams` | bool. `false` = print from the external spool. |
| `ams_mapping` | int array: **index = filament index in the sliced plate (slice_info `filament id` minus 1), value = global tray index (`ams_id*4 + slot`), `-1` = filament not used, `254` = external spool**. ha-bambulab example `"2,-1,0"` (`services.yaml:81-86`). OpenBambuAPI claims the array must always be 5 long and right-aligned (`mqtt.md:884-900`) - that contradicts the other clients and is **LOW confidence**; use the per-filament-index form. |
| `skip_objects` | optional int array (bambulabs_api `mqtt_client.py:512`). |

Newer Studio also sends `ams_mapping2` (array of `{ams_id, slot_id}`) and `ams_mapping_info`
(`bambu_networking.hpp:244-246`); the JSON is assembled inside the closed plugin, so exact shape is
**UNVERIFIED**. Not required for the A1 mini as far as any open client shows.

If the mapping is wrong the printer does not fail - it pauses and waits (`mqtt.md:906`).

### 6.6 Print a plain G-code file: `gcode_file` - HIGH

```json
{ "print": { "sequence_id": "N", "command": "gcode_file", "param": "/sdcard/benchy.gcode" } }
```

Absolute path on the printer filesystem (`mqtt.md:723-741`). Exact SD mount path on the A1 mini
(`/sdcard/` vs `/mnt/sdcard/`) is **UNVERIFIED**. Built-in maintenance files Studio references:
`/usr/etc/print/auto_cali_for_user.gcode`, `/usr/etc/print/filament_unload.gcode` (X1 paths;
existence on A1 **UNVERIFIED**). bambu-mcp's README says `.gcode` prints work even without Developer
Mode while `project_file` does not - **LOW**.

### 6.7 Light: `system.ledctrl` - HIGH

```json
{ "system": { "sequence_id": "N", "command": "ledctrl", "led_node": "chamber_light", "led_mode": "on",
              "led_on_time": 500, "led_off_time": 500, "loop_times": 0, "interval_time": 0 } }
```

`led_mode`: `on` / `off` / `flashing`. The four timing fields are required even when not flashing
(`mqtt.md:973-978`, `commands.py:3-26`, `DevLampCtrl.cpp:39-51`). This is the one control command
ha-bambulab reports as working even with Authorization Control active
(`translations/en.json:1596`).

### 6.8 Filament / AMS - MEDIUM (shapes are HIGH, behaviour on A1 mini unverified)

Load / unload (`DeviceManager.cpp:1701-1751`, `commands.py:148-158`):

```jsonc
// load AMS unit 0, slot 2  (target = ams_id*4 + slot)
{ "print": { "sequence_id": "N", "command": "ams_change_filament",
             "ams_id": 0, "slot_id": 2, "target": 2, "curr_temp": 215, "tar_temp": 215 } }
// unload whatever is loaded
{ "print": { "sequence_id": "N", "command": "ams_change_filament",
             "ams_id": 0, "slot_id": 255, "target": 255, "curr_temp": 215, "tar_temp": 215 } }
// external spool: ams_id 255, slot_id 0 / target 254 (ha-bambulab template default ams_id 255, target 255)
```

`curr_temp` / `tar_temp` are the old and new filament nozzle temperatures. Studio's quirk: when the
computed tray id is 0 it sends `target = ams_id`. bambulabs_api uses `target: 255` to *load* the
external spool and `target: 254` to *unload* (`mqtt_client.py:916-950`), the opposite of Studio's
reading - **conflicting; verify on hardware before exposing**.

Older alternative documented by OpenBambuAPI (`mqtt.md:794-817`): `{"print":{"command":"unload_filament"}}`.

Continue / retry / abort a filament operation (`DeviceManager.cpp:1929-1943`):

```json
{ "print": { "sequence_id": "N", "command": "ams_control", "param": "resume" } }
```

`param`: `resume` (retry), `done` (continue), `pause`, `reset`, `abort`.

Set what filament a slot holds (`DeviceManager.cpp:1831-1869`):

```json
{ "print": { "sequence_id": "N", "command": "ams_filament_setting",
             "ams_id": 0, "slot_id": 1, "tray_id": 1,
             "tray_info_idx": "GFL99", "setting_id": "",
             "tray_color": "FF6A13FF", "nozzle_temp_min": 190, "nozzle_temp_max": 240, "tray_type": "PLA" } }
```

External spool: `ams_id: 255, tray_id: 254` (bambulabs_api `mqtt_client.py:880-913`; Studio uses the
virtual tray ids). ha-bambulab follows it with `extrusion_cali_sel` so the slot does not keep the
previous filament's K value (`commands.py:174-188`):

```json
{ "print": { "sequence_id": "N", "command": "extrusion_cali_sel", "tray_id": 1, "ams_id": 0, "slot_id": 1,
             "cali_idx": -1, "filament_id": "GFL99", "nozzle_diameter": "0.4" } }
```

Here `tray_id` is the global tray index: `ams_id * 4 + slot`, the unit id for an AMS HT, and **255 for the external
spool** together with `ams_id: 255, slot_id: 0`, although `ams_filament_setting` calls the same spool `254`
(ha-bambulab `models.py`, `select_default_k_value`, which follows Studio).

Filament ids (checked in `refs/ha-bambulab/custom_components/bambu_lab/pybambu/filaments.json`, MIT
licensed repo): `GFL99` Generic PLA, `GFL98` Generic PLA-CF, `GFL96` Generic PLA Silk, `GFA00` Bambu
PLA Basic, `GFG99` Generic PETG, `GFG00` Bambu PETG Basic, `GFB99` Generic ABS, `GFU99` Generic TPU.
The id table at the end of `cloud-x509-auth.md` labels several of these wrongly (e.g. `GFB99` as
PETG); use `filaments.json` as the source for the bundled id-to-name map.

RFID re-read and AMS options:

```json
{ "print": { "sequence_id": "N", "command": "ams_get_rfid", "ams_id": 0, "slot_id": 1 } }
{ "print": { "sequence_id": "N", "command": "ams_user_setting", "ams_id": -1,
             "startup_read_option": true, "tray_read_option": true, "calibrate_remain_flag": true } }
{ "print": { "sequence_id": "N", "command": "print_option", "auto_switch_filament": true } }
```

(`ams_get_rfid` supported on A1 from firmware 01.06.00.00, `models.py:477-478`.)

### 6.9 Calibration - HIGH for shape

```json
{ "print": { "sequence_id": "N", "command": "calibration", "option": 6 } }
```

`option` bitmask (`DeviceManager.cpp:2087-2098`): bit 0 xcam/lidar, bit 1 bed leveling, bit 2
vibration compensation, bit 3 motor noise cancellation, bit 4 nozzle offset, bit 5 bed (high-temp)
calibration, bit 6 clumping-position. For the A1 mini the meaningful ones are bits 1, 2, 3
(`6` = bed leveling + vibration; `14` adds motor noise). Runs for several minutes and heats the bed.

### 6.10 Print options - MEDIUM

```json
{ "print": { "sequence_id": "N", "command": "print_option", "auto_recovery": true } }
{ "print": { "sequence_id": "N", "command": "print_option", "sound_enable": false } }
```

One key per message. Keys: `auto_recovery` (Studio also sends `"option": 1`), `air_print_detect`,
`filament_tangle_detect`, `nozzle_blob_detect`, `sound_enable` (A1 family only), `auto_switch_filament`
(`mqtt.md:939-953`, `commands.py:229-235`, `DeviceManager.cpp:2014-2051`).

### 6.11 xcam - MEDIUM on A1 mini

```json
{ "xcam": { "sequence_id": "N", "command": "xcam_control_set", "module_name": "buildplate_marker_detector",
            "control": true, "enable": true, "print_halt": true } }
```

`module_name`: `first_layer_inspector`, `buildplate_marker_detector`, `printing_monitor`,
`spaghetti_detector`, `pileup_detector`, `airprint_detector`, `clump_detector`. Optional
`halt_print_sensitivity`: `low`/`medium`/`high`. `enable` and `print_halt` are "old protocol" fields
Studio still sends (`DevPrintOptions.cpp:476-488`). Only offer modules the printer reports in `xcam`.

### 6.12 Camera recording / timelapse - HIGH

```json
{ "camera": { "sequence_id": "N", "command": "ipcam_record_set", "control": "enable" } }
{ "camera": { "sequence_id": "N", "command": "ipcam_timelapse",  "control": "disable" } }
{ "camera": { "sequence_id": "N", "command": "ipcam_resolution_set", "resolution": "1080p" } }
```

State comes back in `ipcam.ipcam_record` / `ipcam.timelapse`. Per-job timelapse is the `timelapse`
flag of `project_file`.

### 6.13 Nozzle accessory - MEDIUM

```json
{ "system": { "sequence_id": "N", "command": "set_accessories", "accessory_type": "nozzle",
              "nozzle_diameter": 0.4, "nozzle_type": "stainless_steel" } }
```

`nozzle_type`: `stainless_steel` or `hardened_steel` (`mqtt.md:1014-1028`). This only tells the
firmware what is installed; a wrong value affects flow/temperature limits.

### 6.14 Firmware - LOW / do not implement without hardware testing

```jsonc
{ "upgrade": { "sequence_id": "N", "command": "get_history" } }                 // list available versions
{ "upgrade": { "sequence_id": "N", "command": "upgrade_confirm", "src_id": 2 } } // start pending OTA (bambulabs_api)
{ "upgrade": { "sequence_id": "N", "command": "consistency_confirm", "src_id": 1 } }
```

ha-bambulab's fuller template (`commands.py:99-111`) adds `module: "ota"`, `upgrade_type: 4`,
`version`, and a `url` of the form
`https://public-cdn.bblmw.com/upgrade/device/{model}/{version}/product/{hash}/{stamp}.json.sig`.
bambulabs_api's downgrade sends `command: "upgrade_history"` with `firmware_optional.firmware`
(`mqtt_client.py:1200-1213`). "Performing firmware upgrades" is on Bambu's list of operations that
need authorization. In LAN Only mode the printer has no internet, so OTA cannot download anyway;
the supported path is an offline update from the SD card via the touchscreen. Recommendation: expose
`firmware show` (read-only, from `get_version` + `upgrade_state`) and nothing else.

### 6.15 Misc system - LOW

```json
{ "system": { "sequence_id": "N", "command": "get_access_code" } }
{ "system": { "sequence_id": "N", "command": "reboot" } }
```

`get_access_code` replies with `access_code` (`mqtt.md:987-1012`). `reboot` exists only in
bambulabs_api (`mqtt_client.py:1303-1320`); **UNVERIFIED on A1 mini**.

### 6.16 Signed-only security commands (informational)

`{"security":{"command":"app_cert_list","type":"app","timestamp":<ms>}}` lists client certs the
printer trusts (`cloud-x509-auth.md`). Not needed in Developer Mode.

---

## 7. Authorization Control (2025+) - what the A1 mini requires

### 7.1 Timeline

| Date | Event | Confidence |
|---|---|---|
| 2025-01-16 | Bambu announces "Authorization Control System" (X1 firmware 01.08.03.00 beta, Studio 01.10.02.64, Handy 2.17.0). | HIGH (blog, read) |
| 2025-01 | After backlash Bambu adds **Developer Mode** (opt-in, leaves MQTT, live stream and FTP open) and ships **Bambu Connect** as the sanctioned bridge for third-party slicers. | HIGH (blog, read) |
| 2025-01-19 | Bambu Connect's embedded X.509 cert + private key extracted and published. | MEDIUM (Hackaday link cited in `cloud-x509-auth.md`; article not read) |
| ~2025-06 | **A1 / A1 mini firmware 01.05.00.00** brings Authorization Control + Developer Mode to the A series. | MEDIUM-HIGH: ha-bambulab gates `MQTT_ENCRYPTION_FIRMWARE` at `01.05.00.00` for A1 printers (`models.py:562-564`); SimplyPrint lists A1 series 01.05.00.00+; All3DP article dated 2025-06-06 (snippet only). Exact release date UNVERIFIED. |
| 2025-12-10 | A1 firmware 01.07.01.00. | LOW (forum title only) |
| 2026-06-03 | A1 mini firmware 01.08.01.00 (notes mention "security updates", no detail). | MEDIUM (quoted inside the forum thread read) |
| 2026-11-09/10 | A1 mini firmware **01.09.00.00** rolling out; release notes not yet published at the time of the thread. | MEDIUM (forum thread read) |

**Not verified:** what 01.09.00.00 changed regarding Developer Mode, and what the newest A1 mini
firmware is on 2026-12-25. Evidence that the Developer Mode model still holds in December 2026:
ha-bambulab at commit `ef04318` (2026-12-24) still decides purely on `fun` bit 29 / `flag3` and still
tells users "The printer must be set to developer lan mode in order to allow control"
(`translations/en.json:1596`); SimplyPrint's guide (updated 2026-05-25) says the same. Re-check the
Bambu wiki release history before coding against a specific firmware.

### 7.2 What is restricted

Bambu's own list (blog, 2025-01-16) of operations that need authorization:

- binding / unbinding the printer;
- initiating remote video access;
- firmware upgrades;
- **initiating a print job (LAN or cloud)**;
- **controlling motion system, temperature, fans, AMS settings, calibrations, etc.**

Explicitly not restricted: "Sending status information from the printer (e.g., MQTT status push for
tools like HomeAssistant)", starting a print from the SD card on the touchscreen.

Mapped to this protocol:

| Command class | With Authorization Control active, no Developer Mode | Source |
|---|---|---|
| subscribe to `report`, `pushing.pushall`, `pushing.start`, `info.get_version` | works | ha-bambulab read-only mode works in LAN mode; Bambu blog |
| `system.ledctrl` | works | ha-bambulab: "Only the light can be controlled" |
| `print.*` (pause, resume, stop, print_speed, gcode_line, project_file, gcode_file, ams_*, calibration, print_option, skip_objects) | **rejected**: `result: "failed"`, `reason: "mqtt message verify failed"`, `err_code: 84033543` (`0x05024007`) | `cloud-x509-auth.md` auth table; bambu-mcp README |
| `camera.*`, `xcam.*`, other `system.*` | OpenBambuAPI's table says no signed envelope needed; ha-bambulab nevertheless hides all of its switches/selects/buttons/fans when signing is required (`switch.py:63`, `select.py:36`, `button.py:109`, `fan.py:119`, `number.py:139`). **Conflicting - treat as unverified and expect rejection.** | |
| `upgrade.*` | rejected | Bambu blog list |

Conflict to be aware of: OpenBambuAPI's table also claims a TLS **client certificate** is required
even to subscribe. That was observed from a slicer talking to a cloud-bound printer; ha-bambulab
connects in LAN mode with username/password only and no client cert. For a LAN-mode A1 mini assume
no client cert is needed (**MEDIUM**).

### 7.3 How signing works (for reference; not the recommended path)

From `refs/OpenBambuAPI/cloud-x509-auth.md` and `refs/bambu-mcp/src/mqtt-client.ts:299-330`:

- Add a top-level `header` next to the command object:

  ```json
  { "print": { "...": "..." },
    "header": { "sign_ver": "v1.0", "sign_alg": "RSA_SHA256", "sign_string": "<base64>",
                "cert_id": "<32 hex>CN=<name>.bambulab.com", "payload_len": 225 } }
  ```
- Bytes to sign = `{"print":` + canonical JSON of the inner object (keys sorted recursively, no
  whitespace) + `}`; RSA PKCS#1 v1.5 with SHA-256; `payload_len` = byte length of that string.
- `gcode_line` additionally replaces `param` with `param_enc` = base64(RSA-encrypt(param) with the
  **printer's** public key obtained from a `cert_report` message) before signing.
- Key material comes either from Bambu's cloud (`GET /v1/iot-service/api/user/applications/{appToken}/cert`,
  per-printer cert, needs a cloud-bound printer and account) or from the leaked Bambu Connect
  application cert that bambu-mcp bundles.

**Decision this doc supports: do not implement signing.** Reasons: (1) the cloud cert flow
contradicts the "local, no cloud" goal and does not work for a printer in LAN Only mode;
(2) shipping the leaked Bambu Connect key is legally and ethically questionable and Bambu can revoke
it in any firmware; (3) Developer Mode is the vendor-documented, supported-by-design opt-out.
Keep the publish path behind an interface (`CommandSigner` with a no-op default) so signing could be
added later without touching callers.

### 7.4 Practical setup for the user (goes into the README / `doctor` command)

Steps on the A1 mini touchscreen (**MEDIUM** - from SimplyPrint's guide dated 2026-05-25 and wiki
snippets; the wiki page itself could not be read, exact menu labels may differ by firmware):

1. Firmware must be 01.05.00.00 or newer for the Developer Mode toggle to exist (older firmware has
   no Authorization Control at all and accepts everything in LAN mode).
2. Settings -> WLAN / Network -> turn **LAN Only Mode** on. Power-cycle the printer after first enabling.
3. In the same menu a **Developer Mode** option appears once LAN Only is on. Turn it on. It is only
   available in LAN Only mode.
4. Read the **access code** from that screen (on the A1 / A1 mini it is only shown once LAN Only is
   on; if it shows zeros, toggle LAN Only off and on).
5. Read the **serial number** from Settings -> Device (starts with `030`) and the IP from the WLAN page.

Consequences to state clearly to the user:

- LAN Only mode disconnects the printer from Bambu cloud: **Bambu Handy stops working**, no remote
  access, no cloud print history, no OTA firmware (update from SD card).
- Bambu Studio / OrcaSlicer still work in LAN mode by entering the access code.
- The access code can change after a firmware update or when it is refreshed on the screen; the
  symptom is CONNACK code 5.
- Developer Mode means anyone on the LAN who knows the access code has full control. Bambu states it
  does not affect warranty but they will not support MQTT integrations.
- A forum thread titled "No Dev Mode on A1-mini w. no AMS?" exists
  (https://forum.bambulab.com/t/no-dev-mode-on-a1-mini-w-no-ams/196045); content not read -
  **open question** whether some configurations hide the toggle.

### 7.5 What the tool should do

- On connect, compute `signatureRequired` from `fun` bit 29 / `flag3 & 0x10` (section 4.13).
- If true: run in **monitor-only** mode, show a persistent banner in the TUI and make every mutating
  CLI command fail fast with exit code and the four setup steps above (do not send the command and
  wait for a rejection).
- Still handle `err_code 84033543` on any reply and map it to the same message, in case detection
  is wrong on some firmware.
- `a1ctl doctor`: TCP 8883 reachability, TLS chain result, CONNACK code, model from `get_version`,
  firmware version, `signatureRequired`, SD card state.

---

## 8. Failure modes and safety

### 8.1 Connection - MEDIUM unless noted

- **Client limit.** The printer's broker supports only a small number of simultaneous clients and
  community reports describe it dropping connections when several tools (Studio, Handy via LAN, Home
  Assistant, this tool) are connected at once. The exact number for the A1 mini is **UNVERIFIED** -
  no reference clone states it. Design for it: one connection per process, share it between the TUI
  panes, make CLI one-shots short-lived, and document "close other LAN clients if connects fail".
- **Same client id** = older session is disconnected by the broker (standard MQTT). Use a random
  suffix; two instances with a fixed id would kick each other forever.
- **Malformed payloads.** Community reports say the printer closes the connection (or the comms
  board hiccups) on invalid JSON or wrong types. **UNVERIFIED in code**, but cheap to respect:
  always serialize through one typed builder, never hand-concatenate JSON, keep field types exactly
  as in section 6 (e.g. `print_speed.param` is a string, `calibration.option` is an int).
- **Publishing to the wrong serial** in the topic: silently ignored or disconnected. Validate the
  configured serial against `get_version` on first connect.
- **Silence is normal** when idle. ha-bambulab: after 60 s without data, send `pushing.start`; mark
  offline only after the connection actually drops plus a 10 s grace period
  (`bambu_client.py:57,85,889-892`). BambuStudio considers a device disconnected after 30 s without
  updates (`DISCONNECT_TIMEOUT`, `DeviceManager.hpp:37`).
- **Reconnect** with backoff 1 s doubling to 30 s (`bambu_client.py:682`). After every reconnect:
  re-subscribe, `get_version`, `pushall`, and discard the old merged state.
- **Callback blocking.** Anything slow on the MQTT network thread delays PINGREQ and the broker drops
  the client after 1.5 x keepalive (`bambu_client.py:319-321`, `906-915`). Parse and merge off the
  network thread; the TUI must consume from a queue.
- **Printer power-off / Wi-Fi drop**: TCP half-open; rely on keepalive (30 s) to detect.
- **`pushall` spam** lags the A1/P1 comms board (section 3).
- **TLS**: unknown-CA failures after a firmware update that rotates to a new Bambu CA
  (ha-bambulab has had to add four new CA files since mid-2025). Surface the exact PKIX error and
  point to `--insecure` / re-pinning.
- **Wrong access code after firmware update**: CONNACK 5; do not retry automatically.

### 8.2 Things that can damage a print or the machine - HIGH that they are possible

| Action | Risk | Guard to implement |
|---|---|---|
| `gcode_line` while `gcode_state == RUNNING` | Executed in the middle of the job: moves (`G0/G1/G28`) crash the nozzle into the part, `M104/M140` changes ruin layers, `G92` corrupts coordinates. | Refuse motion / homing / extrusion G-code unless state is `IDLE`/`FINISH`/`FAILED` (or `PAUSE` with `--force`). Allow-list for "safe while printing": speed, fan, light. |
| `G28` / jog with a finished part still on the bed | Homing Z on the A1 mini probes the bed with the nozzle; a part in the way is a crash. | Confirmation prompt; never auto-home. |
| Jog beyond limits | A1 mini travel is 180 x 180 x 180 mm. | Keep the `M211` wrapper; clamp step sizes (max 10 mm per jog like Studio's buttons). |
| Cold extrusion (`G0 E..` below ~170 C) | Grinds filament / strips gears. Firmware may block it, not guaranteed. | Require `nozzle_temper >= 170` before extrude/retract. |
| Leaving heaters on (`M104`/`M140` with no job) | Fire/heat-creep risk; firmware idle timeout not guaranteed. | Show targets prominently; `cooldown` command; warn when targets are non-zero while idle. |
| Temperature targets out of range | A1 mini limits: nozzle 300 C, bed 80 C. | Clamp in the CLI. |
| `stop` | Irreversible; also triggered by fat-fingering in a TUI. | Typed confirmation in the TUI, `--yes` in the CLI. |
| `project_file` with wrong `ams_mapping` / wrong plate / wrong bed type | Wrong filament, or a pause waiting for the user. Wrong `bed_type` vs actual plate affects adhesion/temps. | Parse `Metadata/slice_info.config` from the 3mf, show the filament-to-slot mapping, require confirmation. |
| `project_file` while not idle | Undefined; at best rejected. | Check `gcode_state` first. |
| Skipping bed leveling (`bed_leveling:false`) after the plate was moved | First-layer failure / nozzle scraping the plate. | Default `true`. |
| `calibration`, `ams_change_filament`, unload during a job | Interrupts the job. | Idle-only. |
| `resume` while the cause of the pause is still there (runout, clog, HMS fault) | Air printing or further damage. | Show the active `print_error`/HMS text next to the resume action. |
| `set_accessories` with the wrong nozzle | Wrong flow limits for subsequent prints. | Confirmation. |
| `upgrade.*`, `reboot` | Bricking / mid-print reboot. | Not implemented (6.14). |
| Deleting / overwriting the file being printed over FTP | Print failure. | Compare with `gcode_file` / `subtask_name` before upload-overwrite. |

General rule for the implementation: every mutating command goes through one `CommandGuard` that
checks `signatureRequired`, `gcode_state`, and command-specific preconditions against the merged
state, and the state must be fresher than N seconds (otherwise `pushall` first).

---

## 9. Implementation notes for the JVM client

- MQTT library candidates (versions to be pinned in the build research doc): Eclipse Paho Java
  (`org.eclipse.paho:org.eclipse.paho.client.mqttv3`, MQTT 3.1.1, simple custom `SocketFactory` for
  the SNI + BBL-CA context) or HiveMQ MQTT Client (`com.hivemq:hivemq-mqtt-client`, Netty based).
  bambu-farm (Java) uses Paho through Camel. Coordinates/versions were not checked here - **UNVERIFIED**.
- State model: keep the merged `print` document as a generic JSON tree (source of truth, tolerant of
  unknown/new keys) and project it into typed immutable snapshots for the UI. Unknown keys must
  survive the merge so `a1ctl status --raw` shows everything.
- Number parsing helper that accepts JSON number or numeric string (section 4).
- Record real traffic early: `a1ctl mqtt dump --redact` writing JSONL (serial, access code, IP, `sn`
  fields masked) gives fixtures for parser tests and answers most UNVERIFIED items below.
- Test fixtures available now: `refs/ha-bambulab/custom_components/bambu_lab/pybambu/mock_data/MOCK-A1.json`,
  `MOCK-P1PNOAMS.json` (delta-style printer without AMS), and `refs/ha-bambulab/tests/pybambu/P1P.json`.

---

## 10. Open questions (resolve with the real printer)

1. Does current A1 mini firmware (01.09.00.00) still offer Developer Mode with the same semantics,
   and is `fun` bit 29 the right detector on it (or `flag3`)?
2. Exact simultaneous-client limit of the A1 mini broker.
3. Which CA does the A1 mini leaf cert chain to (BBL CA 2022 vs CA2), and does JDK 25 PKIX accept it?
4. `project_file.url` form that works on the A1 mini: `file:///sdcard/...` vs `ftp:///...`.
5. Are `M104`/`M140` via `gcode_line` honoured on current firmware, or are `set_nozzle_temp` /
   `set_bed_temp` required?
6. Does the A1 mini send `device.*` (new-style) blocks, and `msg: 0/1`?
7. Which non-`print` commands (camera/xcam/system) are accepted without Developer Mode.
8. External-spool load/unload `target` values (254 vs 255) and whether `unload_filament` still exists.
9. `spd_mag` values per level; AMS Lite `humidity` semantics.
10. Does the printer really drop the connection on malformed JSON (and after how many)?
