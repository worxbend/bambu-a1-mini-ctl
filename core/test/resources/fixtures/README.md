# Fixtures of `core`

Everything here is redacted. No file may hold a real serial, address or credential; `scripts/check-boundaries.sh`
rejects the shapes it can recognise.

## `reports/`: MQTT report payloads, one JSON document per file

None of these comes from an A1 mini. Captures of the owner's printer follow in roadmap gate G1.

| File | Content | Origin |
|---|---|---|
| `a1-full.json` | Full status frame (`msg: 0`) of an idle A1 with an AMS lite and four spools. `flag3` has bit `0x10` set and there is no `fun`: Authorization Control is on | key `pushall` of `MOCK-A1.json` |
| `a1-version.json` | Reply to `info.get_version` of the same printer | key `get_version` of `MOCK-A1.json` |
| `p1p-noams-deltas.json` | JSON array of frames in arrival order. The first is the full frame of a P1P without AMS, after a finished job | key `pushall` of `MOCK-P1PNOAMS.json` |
| the other frames of that file | **Synthetic**: deltas (`msg: 1`) written for this project, because the mock holds none: prepare, heat, print, light and timelapse change, pause on an HMS fault, resume. Keys and value types follow the full frame; `hms`, `stg_cur` and the short `vt_tray` follow `docs/research/03-protocol-mqtt.md` sections 3 and 4 | none |

Source: <https://github.com/greghesp/ha-bambulab>, commit `ef04318`, directory
`custom_components/bambu_lab/pybambu/mock_data/`.

Changed against the source:

- `sn`: the simulator serial `03SIM0000000000` for the `ota` module, `<SERIAL>` for the others.
- `net.info[].ip`: `16908480`, the packed form of the documentation address `192.0.2.1`.
- `project_id`, `profile_id`, `task_id`, `subtask_id`: `"1"` unless they were `"0"`. `subtask_name`: an invented name
  that keeps one non-ASCII letter.
- `tray_info_idx` of custom filament presets: `P0000001`, `P0000002`.
- `upgrade_state.idx2` and `online.version`: `1`. Their meaning is unknown and they look unique per printer.

## `streams/`: recordings, one JSON object per line

Format: `docs/design/10-architecture.md` section 13.2. `StreamReplaySpec` replays every file here. The `sim-*.jsonl` files
are **synthetic**: `bambu __sim` wrote them, with the arguments listed in `cli/test/.../StreamCmdSpec.scala`. After a change
of the simulator that test fails; `BAMBU_GOLDEN_UPDATE=1` writes them again.

## `golden/commands/`: request payloads

Written by `CommandEncoderSpec`, one file per sample of `CommandSamples` and one line per published payload. Every shape
was compared with the examples of `docs/research/03-protocol-mqtt.md` sections 3, 5 and 6. A wrong payload reaches a real
printer: after `BAMBU_GOLDEN_UPDATE=1` check the diff against that document, not against the code.

## `golden/*.json` and `golden/*.events.txt`: typed states and events

`a1-full.json` and `p1p-noams-<n>.json` are the typed state after a report (frame `n`, from 0) as
`core.report.CanonicalJson` writes it. `p1p-noams.events.txt` lists, for every frame, the sections that changed and the
events of `core.report.Differ`. `BAMBU_GOLDEN_UPDATE=1` rewrites them; compare every changed value with the report
before committing.

## Licence of the derived files

The files taken from ha-bambulab are used under its licence:

```text
MIT License

Copyright (c) 2023 ha-bambulab contributors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
