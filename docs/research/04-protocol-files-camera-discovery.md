# 04 — Non-MQTT local interfaces: FTPS files, camera, discovery, 3MF, timelapse/logs, security

> **Research, in use**, from before the code: still the source for files and trust; camera and discovery are not
> built. The tool is called `bambu` today.

Scope: everything the A1 mini exposes on the LAN besides MQTT (8883), written for a JVM implementation
(JDK 25, picocli CLI + Glyphora TUI). Research date: 2026-12-25. No printer was contacted; facts come from
community code, Bambu Studio sources, and loopback experiments on this machine.

Placeholders used throughout: `<PRINTER_IP>`, `<ACCESS_CODE>` (8 chars), `<SERIAL>` (15 chars, A1 mini starts `030`).

Confidence tags: **[H]** read in code of 2+ independent projects or Bambu Studio sources / reproduced locally;
**[M]** one source or indirect; **[L]** forum hearsay; **UNVERIFIED** = must be checked against the real printer.

Reference clones (ephemeral, re-clone if missing) under `$SCRATCH/refs/`:

| Dir | Repo | Commit (date) | Used for |
|---|---|---|---|
| `OpenBambuAPI` | github.com/Doridian/OpenBambuAPI | cc383a2 (2026-08-07) | `ftp.md`, `video.md`, `tls.md`, `lan-file-tunnel.md`, `mqtt.md`, `examples/ca_cert.pem` |
| `ha-bambulab` | github.com/greghesp/ha-bambulab | ef04318 (2026-12-24) | most complete, actively maintained client (`custom_components/bambu_lab/pybambu/`) |
| `bambu-farm` | github.com/TFyre/bambu-farm | c0c0bd6 (2026-12-18) | **Java** FTPS (Commons Net + BouncyCastle), 3MF parsing |
| `bambulabs_api` | github.com/BambuTools/bambulabs_api | c34af6d (2026-08-13) | FTP + camera clients |
| `OctoPrint-BambuPrinter` | github.com/jneilliii/OctoPrint-BambuPrinter | c1e96b2 (2025-04-21) | FTP quirks per server type, timelapse layout |
| `bambu-connect` | github.com/mattcar15/bambu-connect | 56749e1 (2025-06-28) | curl-based FTP usage |
| `bambu-mcp` | github.com/schwarztim/bambu-mcp | c8be014 (2026-07-01) | print commands, Developer Mode note |
| `BambuStudio` | github.com/bambulab/BambuStudio | 9d78c04 (2026-12-21) | 3MF writer, printer capability JSON (`resources/printers/N1.json`) |
| `glyphora` | github.com/worxbend/glyphora | eaf677bc (2026-12-12) | `PixelImage` widget for camera frames |
| `go2rtc` | github.com/AlexxIT/go2rtc | d9f8b7a (2026-12-22) | no Bambu-specific code found (grep `bambu` = 0 hits); only relevant for X1 RTSPS |

---

## 0. Port map and what applies to the A1 mini

| Port | Proto | Purpose | A1 mini |
|---|---|---|---|
| 8883/tcp | MQTT over TLS | control + status (other doc) | yes |
| 990/tcp | FTPS, implicit TLS | SD-card file access | yes **[H]** |
| 6000/tcp | TLS + proprietary framing | camera JPEG stream on A1/P1 | yes **[H]** |
| 322/tcp | RTSPS | camera on X1/P2S/H2 (`rtsps://<ip>:322/streaming/live/1`) | **no** |
| 2021/udp (also 1990, 1900) | SSDP-like NOTIFY broadcast | discovery | yes **[M]** |
| 6000/tcp "LAN file tunnel" | TLS + JSON frames | file list/upload/download on newer models (H2, P2S…) | **no** — on A1/P1 port 6000 is the camera (`OpenBambuAPI/lan-file-tunnel.md` "Caveats") |

A1 mini identity (`BambuStudio/resources/printers/N1.json`): `model_id`/`printer_type` = `N1`, `sn_prefix` = `030`,
`ftp_folder` = `sdcard/`, `ipcam.resolution_supported` = `["720p"]`, `ipcam.liveview.local` = `"local"` (= the port-6000 protocol),
`support_send_to_sd: true`, `support_print_without_sd: false` (an SD card is mandatory for printing), `support_timelapse: true`.

All three TCP services use the same credentials: user `bblp`, password = LAN access code, and the same TLS server certificate (see §6).

---

## 1. FTPS file access (port 990)

### 1.1 Facts

- URL `ftps://<PRINTER_IP>:990`, **implicit** TLS (TLS handshake first, then the `220` banner). User `bblp`, password `<ACCESS_CODE>`. **[H]** (`OpenBambuAPI/ftp.md`; `ha-bambulab/.../bambu_client.py:1026-1036`; `bambulabs_api/ftp_client.py:66-92`)
- After login send `PBSZ 0` + `PROT P`; data channel is TLS too. **[H]**
- **Passive mode only.** Active mode (`PORT`) is rejected. **[M]** (forum/FileZilla write-ups). Use `PASV`; `EPSV` support is UNVERIFIED — do not enable it.
- `PASV` reply can carry `0,0,0,0` as the address: `227 (0,0,0,0,7,232)` was reported on P1 firmware **[L]** (forum thread 6464). Always connect the data socket to the control connection's IP and ignore the address in the 227 reply.
- **TLS session reuse on the data connection.** X1 runs vsFTPd with `require_ssl_reuse` and answers `522 SSL connection failed: session reuse required` otherwise **[H]** (`bambu-farm/README.md:39-40,347-351`). P1/A1 run a different, home-grown server (banner does not contain `vsFTPd`; `OctoPrint-BambuPrinter/.../ftps_client.py:112-123` branches on that). Whether the A1 mini server *enforces* reuse is **UNVERIFIED**; every Python client resumes the control session on the data socket unconditionally (`ha-bambulab bambu_client.py:454-463` "Increases reliability with some printers"; `bambulabs_api/ftp_client.py:25-31`; OctoPrint `ftps_client.py:61-68`). **Decision: always resume; it is harmless when not required.**
- TLS version: cap the client at **TLS 1.2**. ha-bambulab does this for all local connections because P2S firmware hangs on a TLS 1.3 ClientHello (`bambu_client.py:1218-1221`); `lan-file-tunnel.md` observed `TLS 1.2 / ECDHE-RSA-AES256-GCM-SHA384`. What the A1 mini negotiates when offered 1.3 is UNVERIFIED; 1.2-only also makes session-ID resumption deterministic.
- The server is slow (ESP32-class MCU on A1/P1: ~150 KB/s reported **[L]**) and effectively single-session. Use **one control connection, one transfer at a time**, never parallel transfers. A refused connection may come back as a *cleartext* `421 ...` line on port 990 instead of a TLS record (ha-bambulab detects `WRONG_VERSION_NUMBER` and re-reads the line in plaintext, `bambu_client.py:1038-1058`). On the JVM this surfaces as `SSLException: Unsupported or unrecognized SSL message`; on that error open a plain socket, read one line (≤256 bytes, 3 s timeout) and show it to the user ("printer busy / too many connections").
- Charset: ASCII/UTF-8 bytes in names work for listing, but the server does not implement `OPTS UTF8 ON` ("Server does not support non-ASCII characters" in FileZilla **[L]**). Set control encoding to UTF-8 in the client and do not send `OPTS`.

### 1.2 Commands

| Command | Status on P1/A1 | Evidence |
|---|---|---|
| `USER`/`PASS`, `PBSZ 0`, `PROT P`, `TYPE I`/`TYPE A`, `PASV`, `PWD`, `CWD`, `QUIT` | work **[H]** | all clients |
| `LIST [path]` | works; Unix `ls -l` format **[H]** | `ha-bambulab media_sources.py:179-213`, sample lines `models.py:3225-3228` |
| `NLST [path]` | works; **P1/A1 return bare filenames, X1 returns full paths** **[H]** | `ha-bambulab models.py:2410-2412` — always normalise with `basename` |
| `RETR`, `STOR`, `DELE` | work **[H]** | ha-bambulab, bambulabs_api, bambu-farm |
| `SIZE` | works **[H]** | `models.py:3058`, `4623`, `4714` (used to verify uploads) |
| `MKD` | works (errors if exists) **[M]** | `models.py:4668-4675` |
| `RNFR`/`RNTO` | used by OctoPrint plugin (`ftps_client.py:141-143`) **[M]**; A1 UNVERIFIED |
| `MDTM` | used by OctoPrint (`ftps_client.py:206-214`) **[M]**; A1 UNVERIFIED — prefer the LIST timestamp |
| `MLSD`/`MLST` | **not supported** **[M]** (FileZilla needs patching to fall back to LIST) |
| `PORT`/`EPRT` (active mode) | **not supported** **[M]** |
| `REST` (resume), `APPE`, `RMD`, `FEAT`, `OPTS`, `EPSV`, `SITE` | UNVERIFIED — do not depend on them; `FEAT` should be probed once in a diagnostics command |

`LIST` line format (regexes from `ha-bambulab media_sources.py:185-188`):

```
-rw-r--r--    1 1000     1000      1632221 Jun 17  2025 video_2025-06-17_12-12-18.mp4   # older than ~6 months: year
-rw-r--r--    1 1000     1000      1640240 Jun 18 00:27 video_2025-06-17_14-48-33.mp4   # recent: HH:MM, no year
^\S+\s+\d+\s+\S+\s+\S+\s+(\d+)\s+(\S+\s+\d+\s+\d+:\d+)\s+(.+)$     # time form
^\S+\s+\d+\s+\S+\s+\S+\s+(\d+)\s+(\S+\s+\d+\s+\d+)\s+(.+)$         # year form
```

Timestamps are printer-local-clock, no zone; for the year-less form pick the latest year that does not put the file more than
~31 days in the future (`media_sources.py:138-166`). Commons Net's `UnixFTPEntryParser` parses this format (verified against
pyftpdlib output, not the printer); force it with `new FTPClientConfig(FTPClientConfig.SYST_UNIX)` so the client never depends on `SYST`.

### 1.3 Known-broken behaviour and workarounds

1. **Upload completion / TLS shutdown.** On STOR, Python's `ftplib` calls `conn.unwrap()` (bidirectional close_notify) and hangs on P1/A1; all clients skip it and just close (`ha-bambulab bambu_client.py:465-478` `storbinary_no_unwrap`; OctoPrint `ftps_client.py:112-123`: `unwrap()` only if banner contains `vsFTPd`, else `shutdown(SHUT_RDWR)`). JVM equivalent: close the data `SSLSocket` without waiting for the peer's close_notify — JSSE's `SSLSocket.close()` on a socket created with `autoClose=true` does not block on it (worked in the loopback test below). Set `setSoTimeout`/data timeout so a stuck close cannot hang the CLI.
2. **Spurious `426` after a successful STOR.** `426 Failure reading network stream` can be returned although the file is complete; ha-bambulab treats it as benign and then **verifies with `SIZE`** (`models.py:4696-4722`). Do the same: after STOR, if reply is 226 *or* 426, issue `SIZE <path>` and compare with the local length; fail only on mismatch.
3. **Large uploads on old P1 firmware** reportedly failed >~256 KB and could reset the printer **[L]** (2023 forum reports, P1P). Not reported for A1 on current firmware, but: never upload during a print unless the user passes an explicit flag; show progress; verify size.
4. **Overwrite**: bambu-farm deletes the target before STOR (`BambuFtp.java` `doUpload`: `deleteFile(fileName)` then `storeFile`). Do the same (ignore 550 on DELE).
5. **X1-only**: `/data/Metadata/...` of the running job is a RAM disk not reachable by FTP on X1; on P1/P2/A1 ha-bambulab *does* try `CWD /data/Metadata` then `/Metadata` and reads `slice_info.config`, `plate_N.png`, `plate_N.json`, `pick_N.png`, `project_settings.config` of the **currently printing job** from there (`models.py:4043-4160`). **[M]** for A1 mini — worth probing: it gives cover image + per-filament usage of the active job without downloading the whole 3MF.

### 1.4 Directory layout (FTP root = SD card root)

| Path | Content | Confidence |
|---|---|---|
| `/` | user-uploaded / "send to printer" files: `*.gcode.3mf`, `*.3mf`, `*.gcode` | [H] |
| `/cache/` | 3MFs of jobs sent via cloud / slicer "Print" (`/cache/<subtask_name>.3mf` or `.gcode.3mf`) | [H] (`models.py:2414-2450`, search order `["/cache/", "/"]` at `:3170`) |
| `/model/` | pre-loaded sample models shipped on the card | [M] (forum; also the P1 SD "model" folder) |
| `/timelapse/` | timelapse videos; `/timelapse/thumbnail/<video-stem>.jpg` thumbnails | [H] dir (`media_sources.py:236-237`), [M] thumbnail subdir (OctoPrint `bambu_print_plugin.py:252`) |
| `/logger/`, `/recorder/`, `/corelogger/` | exported logs (after "Export log to SD card" on the printer) | [M] (Bambu wiki "how to upload log", A1 mini) |
| `/image/` | print-preview images of recent jobs | [M] (`bambulabs_api/ftp_client.py:125-133,165-180`) |
| `/ipcam/` | X1 manual video recordings | X1 only; on A1 UNVERIFIED (a forum post mentions a `cam` folder on an early A1 mini firmware **[L]**) |
| `/data/Metadata/`, `/Metadata/` | unpacked metadata of the active job (see 1.3 #5) | [M] |
| `/verify_job`, `/x1plus`… | other firmware/mod artefacts | ignore |

The implementation must treat every directory as optional (`550` → "not present"), and `ls /` at first connect is the
ground truth. Add a `bambu fs tree --depth 2` diagnostic early; its output on the real printer resolves the UNVERIFIED rows.

`file:///sdcard/` in MQTT `project_file.url` maps to FTP `/` on A1/P1/X1 (`ha-bambulab const.py:46-56`, `utils.py:88-111`;
`BambuStudio N1.json "ftp_folder": "sdcard/"`; `bambu-farm BambuPrinterImpl.java:488`). So FTP `/cache/foo.gcode.3mf` ⇒ `file:///sdcard/cache/foo.gcode.3mf`.

### 1.5 A1 series vs X1 vs P1 summary

| Aspect | X1/X1C/X1E | P1P/P1S | A1 / A1 mini |
|---|---|---|---|
| FTP server | vsFTPd | custom (MCU) | custom (MCU) |
| Session reuse enforced | yes (`522`) | not proven, clients always do it | UNVERIFIED, always do it |
| NLST output | full paths | bare names | bare names |
| STOR close | `unwrap()` OK | must not wait for close_notify | same as P1 |
| Timelapse container | `.mp4` | `.avi` (older) / `.mp4` | `.avi` or `.mp4` depending on firmware — match `.mp4,.avi,.mov` (`models.py:3531`; OctoPrint `bambu_print_plugin.py:64-67`) |
| Active-job metadata dir via FTP | no (RAM disk) | yes (`/data/Metadata` or `/Metadata`) | yes [M] |
| project_file URL | `file:///sdcard/…` (also `ftp:///…`, `file:///mnt/sdcard/…`) | `file:///sdcard/…` | `file:///sdcard/…` |
| Print without SD card | yes | no | no |

### 1.6 JVM library choice and the session-reuse problem (verified on this machine)

**Choice: Apache Commons Net `FTPSClient`.**

```
commons-net:commons-net:3.13.0          (latest on Maven Central 2026-12-25)
commons-io:commons-io:2.22.0            (3.13.0 declares 2.21.0; REQUIRED at runtime — see pitfall)
```

Pitfall found by experiment: commons-net 3.13.0 throws `NoClassDefFoundError: org/apache/commons/io/IOUtils` from
`FTPClient.initiateListParsing` if commons-io is not on the classpath. Maven/Gradle resolve it transitively; a hand-rolled
fat jar / jlink / native-image config must include it.

Why stock `FTPSClient` does not resume (commons-net 3.13.0 `FTPSClient.java`):
- after `execPROT("P")` the socket factory becomes `FTPSSocketFactory(context)`; passive data sockets are created unconnected
  and connected to `<host>:<dataPort>` (`openDataSecureConnection`, lines ~843-880), then `_prepareDataSocket_(socket)` (no-op hook, line 315) and `startHandshake()` (lines 281-304).
- JSSE's client session cache is keyed by `peerHost:peerPort` (lower-cased). Data port ≠ 990 ⇒ cache miss ⇒ full handshake ⇒ server sees a new session. Commons Net issue NET-408 is still open.

Experiment (`JDK Temurin 25.0.5.1`, loopback only; server = Python `ssl`/pyftpdlib 2.2.0 with TLS 1.2, tickets off,
server-side session cache, data channel rejecting non-resumed sessions with `522`; "no-EMS" = server without the
Extended Master Secret extension, as old embedded TLS stacks behave):

| Client technique for the data socket | server with EMS | server without EMS | no EMS + `-Djdk.tls.useExtendedMasterSecret=false` |
|---|---|---|---|
| stock `SSLSocketFactory.createSocket(host, dataPort)` | not resumed | not resumed | not resumed |
| layered `createSocket(plainSocket, host, 990, true)` | not resumed (JSSE takes the port from the underlying socket, the `port` argument is ignored) | not resumed | not resumed |
| reflection: put session into `SSLSessionContextImpl.sessionHostPortCache` under `host:dataPort` (needs `--add-opens java.base/sun.security.ssl=ALL-UNNAMED --add-opens java.base/sun.security.util=ALL-UNNAMED`) | **resumed** | resumed only with endpoint identification set | **resumed** |
| **port-spoof**: plain `Socket` subclass overriding `getPort()` → 990, then layered `createSocket(spoof, host, 990, true)` | **resumed** | **resumed if `setEndpointIdentificationAlgorithm("HTTPS")`** on the data socket, else not | **resumed** |
| `SSLEngine` created with `createSSLEngine(host, 990)` driving the data socket | **resumed** | same EMS rule | **resumed** |
| BouncyCastle JSSE `BCSSLSocket.setBCSessionToResume(...)` | not re-tested here; used in production by bambu-farm against X1C (`BambuFtp.java` `_prepareDataSocket_`, with `-Djdk.tls.useExtendedMasterSecret=false`) | | |

`-Djdk.tls.allowLegacyResumption=true` alone did **not** help in the no-EMS case.

The EMS rule: when the server did not negotiate Extended Master Secret, JSSE refuses to resume unless an endpoint
identification algorithm is configured (or EMS is disabled JVM-wide). Setting `"HTTPS"` identification is safe here **only
because we supply our own `X509ExtendedTrustManager`** — with an extended trust manager JSSE hands hostname checking to it,
so the mismatch "connected to IP, cert CN = serial" is handled by our code (§6), not by the default checker. Whether the A1 mini
negotiates EMS is UNVERIFIED; the recipe below works either way and needs no JVM flags, no `--add-opens`, no reflection
(so it is also GraalVM native-image friendly).

End-to-end verified client: this exact class was compiled and run on JDK 25 with Commons Net 3.13.0 against the
reuse-enforcing implicit-FTPS loopback server (with and without EMS): LIST, NLST, STOR (2 MB, name with spaces/`+`/`ü`),
SIZE, RETR, DELE all succeeded, every data connection was a resumed session, and no `SYST`/`FEAT`/`OPTS` was sent.
A stock `FTPSClient` against the same server gets `522` on LIST and `Broken pipe` on STOR. Not yet run against a printer.

```java
final class PrinterFtpsClient extends org.apache.commons.net.ftp.FTPSClient {
    private final SSLContext ctx;

    PrinterFtpsClient(SSLContext ctx) {
        super(true, ctx);                                  // true = implicit TLS, default port 990
        this.ctx = ctx;
        setEnabledProtocols(new String[] {"TLSv1.2"});
        setEndpointCheckingEnabled(true);                  // sets "HTTPS" endpoint id on the CONTROL socket
        setControlEncoding("UTF-8");
        setAutodetectUTF8(false);                          // never send OPTS UTF8 / FEAT implicitly
        setUseEPSVwithIPv4(false);
        setStrictReplyParsing(false);                      // bambu-farm does this for the printer's replies
        configure(new FTPClientConfig(FTPClientConfig.SYST_UNIX));
    }

    /** Call once, AFTER execPROT("P") (execPROT replaces the socket factory). */
    void installReuse() {
        final int controlPort = getRemotePort();
        setSocketFactory(new javax.net.SocketFactory() {
            @Override public Socket createSocket() {
                return new Socket() { @Override public int getPort() { return controlPort; } };  // JSSE cache key = host:990
            }
            @Override public Socket createSocket(String h, int p) { throw new UnsupportedOperationException(); }
            @Override public Socket createSocket(String h, int p, InetAddress l, int lp) { throw new UnsupportedOperationException(); }
            @Override public Socket createSocket(InetAddress h, int p) { throw new UnsupportedOperationException(); }
            @Override public Socket createSocket(InetAddress h, int p, InetAddress l, int lp) { throw new UnsupportedOperationException(); }
        });
        // PASV may answer 0.0.0.0 or a wrong address: always use the control connection's address.
        setPassiveNatWorkaroundStrategy(replyHost -> getRemoteAddress().getHostAddress());
    }

    @Override
    protected Socket _openDataConnection_(String command, String arg) throws IOException {
        Socket plain = super._openDataConnection_(command, arg);   // PASV + connect + sends command, waits for 1xx
        if (plain == null || plain instanceof SSLSocket) return plain;
        SSLSocket ssl = (SSLSocket) ctx.getSocketFactory()
                .createSocket(plain, _hostname_, getRemotePort(), true);   // same host string + port as control
        ssl.setUseClientMode(true);
        SSLParameters p = ssl.getSSLParameters();
        p.setProtocols(new String[] {"TLSv1.2"});
        p.setEndpointIdentificationAlgorithm("HTTPS");     // needed for resumption if the server lacks EMS
        ssl.setSSLParameters(p);
        ssl.startHandshake();
        return ssl;
    }
}
```

Usage order (the order matters):

```java
ftp.setConnectTimeout(5_000); ftp.setDefaultTimeout(15_000); ftp.setDataTimeout(Duration.ofSeconds(30));
ftp.connect("<PRINTER_IP>", 990);            // connect(String), so _hostname_ is that exact string for the cache key
if (!ftp.login("bblp", accessCode)) throw …  // 530 = wrong access code
ftp.execPBSZ(0); ftp.execPROT("P");
ftp.installReuse();
ftp.enterLocalPassiveMode();
ftp.setFileType(FTP.BINARY_FILE_TYPE);
ftp.setControlKeepAliveTimeout(Duration.ofSeconds(10));   // NOOPs during long transfers; UNVERIFIED that the printer tolerates NOOP mid-transfer — make it configurable, default off
```

Code-level pitfalls:
- `_hostname_` is `null` when `connect(InetAddress)` is used; then JSSE keys the session by the IP literal. Use `connect(String)` and pass the same string in the layered `createSocket`.
- The session object must still be in the client cache: keep the control connection open during transfers (normal FTP anyway) and build one `SSLContext` per printer profile, reused for control + data.
- Our `X509ExtendedTrustManager` runs again for a *full* handshake but not on resumption; that is fine.
- `retrieveFile`/`storeFile` return `false` on a non-2xx final reply instead of throwing: always check, and read `getReplyString()`.
- `FTPFile.getTimestamp()` is interpreted in the JVM default zone; the printer reports its local clock — set `FTPClientConfig.setServerTimeZoneId(...)` only if the printer's zone is known, otherwise treat mtimes as approximate.
- For progress bars use `setCopyStreamListener(...)` (bytes transferred, total unknown for RETR unless `SIZE` was called first).
- Do the `SIZE`-after-`STOR` verification and accept reply 426 when sizes match (§1.3 #2).
- A `Socket` subclass that only overrides `getPort()` is deliberately minimal; do not override `getInetAddress()`.
- Detect session-reuse rejection explicitly: reply code `522`, or `425/426` right after the 150/125 preliminary reply, or `SSLException`/`SocketException: Broken pipe` on the data socket → error message "data channel TLS was refused (session reuse)".

Alternatives considered:

| Option | Verdict |
|---|---|
| Commons Net + port-spoof subclass (above) | **Recommended.** ~40 lines, no flags, verified on JDK 25 |
| Commons Net + reflection into `sessionHostPortCache` | Works on JDK 25 (verified) but needs `--add-opens` (or `Add-Opens:` manifest entry) and breaks silently on JDK internals changes; keep only as documented fallback |
| Commons Net + BouncyCastle JSSE (`org.bouncycastle:bctls-jdk18on:1.87` + `bcprov-jdk18on:1.87`) and `setBCSessionToResume` | Proven with X1C by bambu-farm; +9 MB, needs `-Djdk.tls.useExtendedMasterSecret=false` per bambu-farm README; second TLS stack to configure for pinning. Fallback #2 |
| Shell out to `curl --ssl-reqd … ftps://` (as bambu-connect does, `FileClient.py`) | Useful as a debugging comparison only: `curl -k --ftp-pasv --user bblp:<ACCESS_CODE> ftps://<PRINTER_IP>:990/` (curl/OpenSSL resumes sessions by default) |
| Own minimal FTP client on `SSLEngine` | Not needed |
| JSch / sshj | Irrelevant (that is SFTP, not FTPS) |

### 1.7 Example sessions

List + download + delete:

```
C: (TLS handshake to :990, TLS 1.2)             S: 220 …
C: USER bblp                                    S: 331 …
C: PASS <ACCESS_CODE>                           S: 230 …            (530 = bad code)
C: PBSZ 0                                       S: 200
C: PROT P                                       S: 200
C: TYPE I                                       S: 200
C: PASV                                         S: 227 (h1,h2,h3,h4,p1,p2)   → connect <PRINTER_IP>:(p1*256+p2)
C: LIST /timelapse                              S: 150 …   [data socket: TLS handshake resuming control session] … S: 226
C: SIZE /timelapse/video_2026-12-01_10-00-00.mp4   S: 213 1632221
C: PASV / RETR /timelapse/video_….mp4           S: 150 … 226
C: DELE /timelapse/video_….mp4                  S: 250
C: QUIT
```

Upload for printing:

```
DELE /job.gcode.3mf            (ignore 550)
PASV ; STOR /job.gcode.3mf     → 150 … 226   (426 tolerated)
SIZE /job.gcode.3mf            → must equal local size
→ then MQTT project_file with url "file:///sdcard/job.gcode.3mf", param "Metadata/plate_1.gcode" (see §4.4)
```

Suggested CLI surface: `fs ls [-l] [path]`, `fs tree`, `fs get <remote> [local]`, `fs put <local> [remote]`, `fs rm`, `fs mkdir`,
`fs du`, `timelapse ls|get|rm|prune`, `logs ls|get`. Remote file names with spaces/`+`/non-ASCII occur (`Cube + Cube.3mf`); never build
paths by shell-style splitting and reject `\r`/`\n` in names (FTP command injection).

---

## 2. Camera

### 2.1 A1 / A1 mini / P1: JPEG frames over TLS on port 6000 **[H]**

Sources: `OpenBambuAPI/video.md` ("A1 and P1"), `ha-bambulab bambu_client.py:112-284` (`ChamberImageThread`), `bambulabs_api/camera_client.py:67-140`.

Transport: TCP → TLS (same cert/trust as FTPS, cap TLS 1.2) → client sends one 80-byte auth packet → server pushes frames
forever. All integers **little-endian**. There is no request/response after auth and no keep-alive message.

Auth packet (80 bytes):

| Offset | Size | Value |
|---|---|---|
| 0 | u32 | `0x00000040` (64 = size of the payload that follows the 16-byte header) |
| 4 | u32 | `0x00003000` (type) |
| 8 | u32 | `0` (flags) |
| 12 | u32 | `0` |
| 16 | 32 bytes | username `bblp`, ASCII, right-padded with `0x00` |
| 48 | 32 bytes | access code, ASCII, right-padded with `0x00` |

```
40 00 00 00  00 30 00 00  00 00 00 00  00 00 00 00
62 62 6c 70  00 × 28
<8 ASCII bytes of access code>  00 × 24
```

Frame, repeated:

| Offset | Size | Value |
|---|---|---|
| 0 | u32 | `payload_size` = JPEG length in bytes |
| 4 | u32 | `itrack` = 0 |
| 8 | u32 | `flags` = 1 |
| 12 | u32 | 0 |
| 16 | `payload_size` | one complete JPEG: starts `FF D8 FF E0` (JFIF), ends `FF D9` |

Behaviour:
- Wrong access code → the server closes the connection without sending anything (read returns EOF right after auth) (`bambu_client.py:249-254`). Map EOF-before-first-frame to "access code rejected or camera unavailable".
- Frame rate is low: ha-bambulab notes a new image "1-2 seconds later" (`bambu_client.py:168`); users report ~0.5–1 fps. Design the TUI for ≤1 fps (show frame age, animate a "live" pulse between frames rather than expecting video).
- Resolution: `video.md` says 1280x720; `N1.json` lists only `720p`; the A1 mini camera sensor is 1920x1080 per the store page. **Do not hard-code**; read width/height from the decoded JPEG. Typical frame size tens of KB to ~150 KB (UNVERIFIED) — reject `payload_size` > 8 MiB as a protocol error.
- Viewer limit: "the printer limits the number of viewers" (`bambu_client.py:279-281`) — open **one** camera connection per process, close it deterministically (try-with-resources + shutdown hook), and offer `camera snapshot` that connects, reads one frame, disconnects.
- Stall handling: if no bytes for 30 s, drop and reconnect (`CHAMBER_STALL_TIMEOUT = 30`); backoff: fast retries (≈12), then every 60 s. Connect timeout 10 s.
- Whether the stream is available while the printer sleeps, or needs any toggle on the A1 mini after the 2025 firmware, is UNVERIFIED (the "LAN Only Liveview" toggle documented in `video.md` is for X1/H2 RTSPS).
- Python clients detect the header by "a read that returns exactly 16 bytes" and ha-bambulab parses only 3 size bytes (`int.from_bytes(dr[0:3])`, `bambu_client.py:245`). Do not copy either: use exact-length reads.

JVM reader (blocking, virtual-thread friendly):

```java
record Frame(byte[] jpeg, Instant receivedAt) {}

try (SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket()) {
    s.connect(new InetSocketAddress(host, 6000), 10_000);
    SSLParameters p = s.getSSLParameters();
    p.setProtocols(new String[] {"TLSv1.2"});
    p.setEndpointIdentificationAlgorithm("HTTPS");        // checked by our X509ExtendedTrustManager (§6)
    s.setSSLParameters(p);
    s.setSoTimeout(30_000);                               // stall watchdog → SocketTimeoutException → reconnect
    s.startHandshake();

    ByteBuffer auth = ByteBuffer.allocate(80).order(ByteOrder.LITTLE_ENDIAN);
    auth.putInt(0x40).putInt(0x3000).putInt(0).putInt(0);
    auth.put(16, "bblp".getBytes(US_ASCII));
    auth.put(48, accessCode.getBytes(US_ASCII));          // validate: 1..32 ASCII bytes
    s.getOutputStream().write(auth.array());
    s.getOutputStream().flush();

    DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 1 << 16));
    byte[] hdr = new byte[16];
    while (!Thread.currentThread().isInterrupted()) {
        in.readFully(hdr);                                // EOFException here on first frame = auth rejected
        int size = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN).getInt(0);
        if (size <= 4 || size > 8 << 20) throw new ProtocolException("bad frame size " + size);
        byte[] jpeg = in.readNBytes(size);
        if (jpeg.length != size) throw new EOFException();
        if ((jpeg[0] & 0xFF) != 0xFF || (jpeg[1] & 0xFF) != 0xD8
                || (jpeg[size - 2] & 0xFF) != 0xFF || (jpeg[size - 1] & 0xFF) != 0xD9) continue;   // resync is impossible; drop frame, or reconnect after N bad ones
        sink.accept(new Frame(jpeg, Instant.now()));      // latest-wins: AtomicReference, never queue frames
    }
}
```

Interrupting a thread blocked in `SSLSocket` read does not unblock it: stop the reader by closing the socket from another thread.

### 2.2 X1 / P2S / H2 (not for A1 mini, for completeness)

`rtsps://bblp:<ACCESS_CODE>@<PRINTER_IP>:322/streaming/live/1`, H.264 over RTSP-in-TLS; off by default on some firmwares
("LAN Only Liveview" toggle); MQTT `ipcam.rtsp_url` reports `"disable"` when off (`OpenBambuAPI/video.md:1-34`). A JVM client would
need ffmpeg/go2rtc as a helper. Out of scope; keep the `CameraSource` interface open for it (`Jpeg6000Source`, later `RtspSource`).

### 2.3 Related MQTT bits (details belong to the MQTT doc)

`push_status.ipcam` = `{ipcam_dev, ipcam_record, timelapse, resolution, …}`; commands `camera.ipcam_record_set` and
`camera.ipcam_timelapse` with `control: "enable"|"disable"` (`OpenBambuAPI/mqtt.md:1030-1065`). `project_file.timelapse: true` enables a
timelapse for that job.

### 2.4 Showing a frame in a terminal

Glyphora already has the needed widget: `widgets/src/main/scala/io/worxbend/tui/widgets/PixelImage.scala` —
`PixelImage(image: RgbaImage, options: PixelImageOptions)` draws via **kitty graphics protocol or iTerm2 inline images**, with a
**half-block (`▀`, 2 pixels per cell, truecolor fg/bg) fallback** chosen by the backend from terminal capability answers;
`ImageFit.Contain|Stretch`; "share the `RgbaImage` between frames, the terminal caches each picture's encoding by value".
JPEG decode on the JVM: `ImageIoLoader.fromBytes(bytes): Either[String, RgbaImage]` (`ImageIoLoader.scala:29`, uses `javax.imageio`,
needs the `java.desktop` module; `ImageLoader.decodePng` is the AWT-free path but PNG only). No sixel encoder was found in Glyphora (grep).
→ Camera pane = decode each frame once off the render thread, swap an `AtomicReference[RgbaImage]`, render `PixelImage`.

Protocol reference, in case the CLI (outside the TUI, e.g. `camera snapshot --show`) prints images itself:

| Method | Wire format | Detection | Notes |
|---|---|---|---|
| **kitty graphics** (kitty, Ghostty, WezTerm, Konsole partial) | `ESC _G a=T,f=100,t=d,m=1;<base64 chunk ≤4096> ESC \` … last chunk `m=0`. `f=100` = PNG, `f=24`/`f=32` = raw RGB/RGBA with `s=<w>,v=<h>`; `c=<cols>,r=<rows>` scales to cells; `q=2` suppresses replies; `a=d` deletes | query `ESC _G i=31,s=1,v=1,a=q,t=d,f=24;AAAA ESC \` + `ESC [c` and see which answer arrives first; or env `KITTY_WINDOW_ID`, `TERM=xterm-kitty`, `TERM_PROGRAM=ghostty|WezTerm` | No JPEG format: transcode to PNG or send raw RGB (faster: skip deflate, optionally `o=z`). For ~1 fps re-send with a fixed image id `i=1` and placement `p=1` to replace in place without flicker. Under tmux needs passthrough (`ESC Ptmux; … ESC \` with doubled ESCs, `set -g allow-passthrough on`) |
| **iTerm2 inline images** (iTerm2, WezTerm, VS Code terminal, mintty) | `ESC ]1337;File=inline=1;size=<bytes>;width=<N cells or Npx or N%>;height=…;preserveAspectRatio=1:<base64 of the original file> BEL` | `TERM_PROGRAM=iTerm.app|WezTerm|vscode`, `LC_TERMINAL=iTerm2` | **Accepts the JPEG bytes as-is** — zero decode cost |
| **sixel** (foot, xterm -ti vt340, mlterm, Windows Terminal ≥1.22, WezTerm, Konsole) | `ESC P q "1;1;<w>;<h> #<n>;2;<r%>;<g%>;<b%> … <sixel data> ESC \`; six pixel rows per band, `$` = CR, `-` = next band, `!<n><ch>` = RLE | DA1 `ESC [c` reply contains attribute `4`; pixel size via `ESC [14t` / `ESC [16t` | Needs colour quantisation (≤256 colours: median-cut or fixed 6x6x6 cube + dithering). Slowest and largest; implement last, only if a target terminal lacks kitty/iTerm2 |
| **Unicode half blocks** | `▀` with fg = upper pixel, bg = lower pixel (24-bit SGR `38;2;r;g;b` / `48;2;r;g;b`) | always works with truecolor (`COLORTERM=truecolor|24bit`); degrade to 256-colour | 2 vertical pixels per cell: 80x40 cells = 80x80 px; fine for "is the print still on the bed" |
| Quadrants / sextants / octants (`▖▗▘▙…`, U+1FB00.., U+1CD00..) | 2x2, 2x3, 2x4 sub-pixels but only 2 colours per cell | font support varies | sharper edges, colour bleeding |
| **Braille** (U+2800 + 8 dot bits: 0x01,0x08 / 0x02,0x10 / 0x04,0x20 / 0x40,0x80 for rows 1-4, left/right) | 2x4 dots per cell, 1 fg colour per cell | any UTF-8 terminal | best for a monochrome/edge "sketch" mode (threshold or Floyd–Steinberg on luma); a nice stylistic option for the dashboard thumbnail |

JVM approaches: (1) Glyphora `PixelImage` (preferred, already handles capability detection and fallback); (2) pure-Java
encoders are small (kitty ≈ 40 lines, iTerm2 ≈ 10, half-block ≈ 40, sixel ≈ 150 with quantiser); (3) shelling out to
`chafa`/`kitten icat`/`img2sixel` if present (`chafa -f symbols|kitty|sixel|iterm -s <cols>x<rows> -`) — acceptable as an optional
`--renderer external` path, not as a dependency. Scale with `java.awt.image.AffineTransformOp`/`Graphics2D` bilinear or a simple box filter
before half-block/braille conversion; keep cell aspect ≈ 1:2 (Glyphora `cellAspect = 2.0`).
GraalVM native-image note: `javax.imageio`/AWT on Linux native-image is heavy and fragile — if a native binary is a goal, plan a
pure-Java baseline JPEG decoder or keep the camera feature JVM-only. (UNVERIFIED for the current GraalVM release; decide in the build doc.)

---

## 3. Discovery (SSDP-like broadcast)

### 3.1 Facts

- Every printer periodically broadcasts a UDP datagram that looks like an SSDP `NOTIFY` but is **not** standard SSDP: it is sent to the **broadcast** address on non-standard destination ports. Bambu Studio's network plugin listens on **UDP 2021** **[H]** (`ha-bambulab printer_address.py:1-19`; community spoofers send to 2021; Bambu wiki: "port 1990 (SSDP) or 255.255.255.255 port 2021"). Other observed destination ports: **1990** (wiki, firewall guides), 1910 (nuxx.net pcap, P1S fw 01.07) **[M]**. Source port 1900 **[L]**. → **Listen on 2021 and 1990; treat 1990 as best-effort.**
- Interval: "every few seconds" (`printer_address.py`) **[M]**; the exact period (≈5 s is commonly quoted **[L]**) is UNVERIFIED. Use a 6–10 s discovery window by default.
- The closed-source plugin turns each datagram into JSON for Bambu Studio: keys `dev_name, dev_id, dev_ip, dev_type, dev_signal, connect_type, bind_state` and optional `sec_link, ssdp_version, connection_name` (`BambuStudio/src/slic3r/GUI/DeviceCore/DevManager.cpp:120-150`) — this gives the authoritative meaning of the headers below.
- Active search: an `M-SEARCH * HTTP/1.1` with `ST: urn:bambulab-com:device:3dprinter:1` is answered with `HTTP/1.1 200 OK` + `ST:` instead of `NT:` (the gist tools emulate that reply towards port 2021) **[M]**. Whether the A1 mini answers M-SEARCH is UNVERIFIED and this project must stay passive anyway unless the user asks (`discover --active`).
- Broadcast does not cross subnets/VLANs; then the user must give `--host` manually. The IP in `Location` is the printer's own view.

### 3.2 Payload

Example captured from a P1S (nuxx.net, fw 01.07.00.00); A1 mini sends the same header set **[M]** (header names confirmed by several tools; A1-mini-specific values inferred):

```
NOTIFY * HTTP/1.1\r\n
HOST: 239.255.255.250:1900\r\n
Server: UPnP/1.0\r\n
Location: <PRINTER_IP>\r\n
NT: urn:bambulab-com:device:3dprinter:1\r\n
USN: <SERIAL>\r\n
Cache-Control: max-age=1800\r\n
DevModel.bambu.com: N1\r\n
DevName.bambu.com: <printer name>\r\n
DevSignal.bambu.com: -45\r\n
DevConnect.bambu.com: lan\r\n
DevBind.bambu.com: free\r\n
Devseclink.bambu.com: secure\r\n
DevVersion.bambu.com: 01.05.00.00\r\n
DevCap.bambu.com: 1\r\n
\r\n
```

| Header (match case-insensitively) | Studio JSON key | Meaning / values |
|---|---|---|
| `NT` (or `ST` in M-SEARCH replies) | — | must equal `urn:bambulab-com:device:3dprinter:1`, otherwise ignore the datagram |
| `USN` | `dev_id` | serial number = MQTT topic id `device/<SERIAL>/report` and TLS cert CN |
| `Location` | `dev_ip` | bare IPv4 address (not a URL). Validate as IPv4 |
| `DevModel.bambu.com` | `dev_type` | model code: `N1` = A1 mini, `N2S` = A1, `C11` = P1P, `C12` = P1S, `C13` = X1E, `BL-P001` = X1C, `BL-P002` = X1, `O1D` = H2D … (file names in `BambuStudio/resources/printers/`) |
| `DevName.bambu.com` | `dev_name` | user-assigned printer name (UTF-8) |
| `DevSignal.bambu.com` | `dev_signal` | Wi-Fi RSSI in dBm, e.g. `-45` |
| `DevConnect.bambu.com` | `connect_type` | `lan` (LAN-only mode) or `cloud`; `farm` is treated as `lan` by Studio |
| `DevBind.bambu.com` | `bind_state` | `free` (not bound to a cloud account) or `occupied` |
| `Devseclink.bambu.com` | `sec_link` | `secure` on current firmware |
| `DevVersion.bambu.com` | `ssdp_version`? | firmware version string on the P1S capture. Mapping to Studio's `ssdp_version` is UNVERIFIED |
| `DevCap.bambu.com` | — | capability flag, `1`; meaning UNVERIFIED |
| `Cache-Control: max-age=1800` | — | ignore |

Unknown headers must be preserved in `--json` output (`extra: {…}`) so new firmware fields are visible.

### 3.3 Listening from the JVM

```java
record Announcement(String serial, InetAddress ip, String model, String name, Integer rssi,
                    String connect, String bind, String secLink, String version,
                    Map<String, String> headers, InetAddress sender, Instant seenAt) {}

try (DatagramChannel ch = DatagramChannel.open(StandardProtocolFamily.INET)) {
    ch.setOption(StandardSocketOptions.SO_REUSEADDR, true);
    try { ch.setOption(StandardSocketOptions.SO_REUSEPORT, true); } catch (UnsupportedOperationException ignored) {}
    ch.bind(new InetSocketAddress(2021));                 // wildcard 0.0.0.0, NOT a specific interface address
    ByteBuffer buf = ByteBuffer.allocate(2048);
    …
    SocketAddress from = ch.receive(buf);                 // or a Selector with a deadline over the 2021 and 1990 channels
}
```

Pitfalls:
- **Bind to the wildcard address.** On Linux a socket bound to a specific unicast address does not receive `255.255.255.255` broadcasts.
- **Port sharing.** Bambu Studio / OrcaSlicer / Home Assistant may already hold 2021. Set `SO_REUSEADDR` *and* `SO_REUSEPORT` before `bind` (ha-bambulab does both, `printer_address.py:77-88`). On Linux, UDP *broadcast* datagrams are delivered to every socket bound with reuse to that port (unicast would be load-balanced to one), but only if **all** holders set the option and run as the same UID. If `bind` throws `BindException: Address already in use`, report "another program owns UDP 2021; close the slicer or pass --host" and continue with the other port.
- `SO_REUSEPORT` via NIO `DatagramChannel` is supported on Linux; guard with try/catch for other OSes.
- No multicast group join is needed for the broadcast form. Optional extra listener: join `239.255.255.250` on 1900 (`ch.join(group, nif)` per interface) — some firmware/models reportedly use real multicast **[L]**; low priority.
- Firewall: firewalld/ufw/nftables must allow inbound UDP 2021 (and 1990). A silent empty result should print that hint.
- Parse defensively: decode as UTF-8 with replacement, split on `\r\n`, first line must start with `NOTIFY ` or `HTTP/1.1 200`, `partition(":")` each header, trim, lower-case names (`printer_address.py:40-58`). Cap datagram size, never trust `Location` blindly — the datagram's source address should equal `Location` (warn if not: a spoofed announcement could redirect the access code to another host; ha-bambulab refuses to follow a new address when cert verification is disabled, `printer_address.py:22-37`).
- De-duplicate by `USN`; keep last-seen time and RSSI history (nice TUI sparkline for Wi-Fi signal without MQTT).
- Virtual thread + blocking `receive` with `ch.socket().setSoTimeout` is the simplest implementation; close the channel to stop.

Uses in this project: `discover` command (table/JSON), first-run wizard ("found A1 mini <name> at <ip>, serial <…>"), and
**IP-change follow** for a saved profile: when MQTT fails, listen for the saved serial and update the host only after a TLS
connection to the new IP presents the pinned certificate / expected CN.

---

## 4. 3MF / `.gcode.3mf` — what is needed to "print this file"

### 4.1 What the printer accepts

- A **sliced** Bambu 3MF: a ZIP (OPC) containing G-code per plate. Naming convention `name.gcode.3mf` (Bambu Studio/Orca: *File → Export → Export plate sliced file* / *Export all sliced file*); a plain `name.3mf` that contains `Metadata/plate_N.gcode` is the same thing. **[H]** (bambu-farm README note 1; ha-bambulab filename handling `models.py:3184-3197`)
- An unsliced project `.3mf` (geometry only, no `Metadata/plate_*.gcode`) **cannot be printed**; the printer has no slicer. The CLI must detect this locally and say "slice it first".
- The G-code must have been sliced for the right machine: check `printer_model_id` in `slice_info.config` (`N1` = A1 mini) and nozzle diameter; warn/refuse on mismatch (A1 mini bed is 180x180x180 mm; G-code for another model can crash the toolhead).
- **Plain `.gcode`**: MQTT `print.gcode_file` with `param` = path on the printer filesystem (`OpenBambuAPI/mqtt.md:723-741`; `bambu-mcp/src/mqtt-client.ts:394-415` sends `param: <file>` for an uploaded file). Path form for an SD-card file on A1 mini (`/sdcard/x.gcode` vs `x.gcode`) and whether it works at all on current firmware are **UNVERIFIED** (bambu-farm marks ".gcode from SD card" as "?" for every model). No plate/AMS mapping/thumbnail/metadata. → Support `.gcode.3mf` as the first-class path; `print --raw-gcode` experimental behind a flag.

### 4.2 Archive layout (Bambu Studio writer, `BambuStudio/src/libslic3r/Format/bbs_3mf.cpp:159-193`, thumbnails `:6994-7039`, md5 `:7233-7256`)

```
[Content_Types].xml
_rels/.rels
3D/3dmodel.model                      geometry (may be stripped/empty in exported sliced files)
Metadata/plate_N.gcode                G-code for plate N, N is 1-based
Metadata/plate_N.gcode.md5            32 upper-case hex chars = MD5 of plate_N.gcode
Metadata/plate_N.png                  plate thumbnail (PNG)
Metadata/plate_N_small.png            small thumbnail
Metadata/plate_no_light_N.png         unlit render
Metadata/top_N.png                    top-down view
Metadata/pick_N.png                   object-id colour map (used for "skip object")
Metadata/plate_N.json                 bbox / object layout info
Metadata/slice_info.config            XML: per-plate print time, weight, filaments, objects, warnings   ← main metadata source
Metadata/model_settings.config        XML: plates, plater_name, gcode_file, thumbnail_file, object→plate assignment
Metadata/project_settings.config      JSON: full slicer settings (printer_model, nozzle_diameter, filament_type, curr_bed_type, …)
Metadata/filament_sequence.json, cut_information.xml, custom_gcode_per_layer.xml …   optional
Auxiliaries/.thumbnails/thumbnail_3mf.png | thumbnail_small.png | thumbnail_middle.png   optional cover images
```

Plate numbering: **1-based**, `Metadata/plate_<N>.gcode`; `slice_info.config` `<metadata key="index" value="N"/>`. A file exported with
"Export plate sliced file" contains only the sliced plate(s) — the plate number is preserved, so a single-plate export can be `plate_3.gcode`.
**Enumerate plates from the ZIP entries (`^Metadata/plate_(\d+)\.gcode$`), do not assume plate 1.**

### 4.3 `Metadata/slice_info.config` (writer: `bbs_3mf.cpp:9122-9345`)

```xml
<?xml version="1.0" encoding="UTF-8"?>
<config>
  <header>
    <header_item key="X-BBL-Client-Type" value="slicer"/>
    <header_item key="X-BBL-Client-Version" value="02.02.00.85"/>
  </header>
  <plate>
    <metadata key="index" value="1"/>
    <metadata key="extruder_type" value="0"/>
    <metadata key="nozzle_volume_type" value="0"/>
    <metadata key="printer_model_id" value="N1"/>
    <metadata key="nozzle_diameters" value="0.4"/>
    <metadata key="timelapse_type" value="0"/>
    <metadata key="prediction" value="5430"/>          <!-- estimated print time, SECONDS -->
    <metadata key="weight" value="23.45"/>             <!-- total filament, GRAMS -->
    <metadata key="pause_count" value="0"/>
    <metadata key="first_layer_time" value="312.5"/>   <!-- seconds -->
    <metadata key="outside" value="false"/>
    <metadata key="support_used" value="false"/>
    <metadata key="label_object_enabled" value="true"/>   <!-- skip-object possible only if true -->
    <metadata key="filament_maps" value="1 1"/>
    <object identify_id="123" name="benchy.stl" skipped="false" />
    <filament id="1" tray_info_idx="GFA00" type="PLA" color="#FFFFFF" used_m="7.86" used_g="23.45"
              group_id="" nozzle_diameter="0.40" volume_type="" used_for_object="true" used_for_support="false"
              directly_used="…" total_load_time="…" total_unload_time="…"/>
    <warning msg="bed_temperature_too_high_than_filament" level="1" error_code ="1000C001"  />
    <layer_filament_lists> <layer_filament_list filament_list="0" layer_ranges="0 149"/> </layer_filament_lists>
  </plate>
</config>
```

(Values are illustrative; element/attribute names are exact from the writer. Older slicer versions emit fewer keys/attributes —
treat everything except `index` as optional.) Units confirmed by bambu-farm: `Duration.ofSeconds(prediction)`, `weight` and `used_g` in grams
(`bambu-farm/.../batchprint/ProjectFile.java:74-83`). `filament@id` is the 1-based slicer filament slot = the index for the MQTT `ams_mapping`
array (position `id-1`). `tray_info_idx` is the Bambu filament code (`GFA00` = Bambu PLA Basic, `GFL99` = generic PLA …).
`<warning … error_code ="…"` has a space before `=`; a conforming XML parser accepts it.

Parsing on the JVM: `java.util.zip.ZipFile` + StAX or DOM from the JDK (no dependency). Hardening (files come from the internet):
disable DTD/external entities (`XMLConstants.FEATURE_SECURE_PROCESSING`, `disallow-doctype-decl`), cap entry sizes read into memory
(config ≤ 4 MiB, thumbnail ≤ 8 MiB), never extract to disk by entry name.

Job-info model for the CLI/TUI preview:

```java
record PlateInfo(int index, Duration prediction, double weightGrams, String printerModelId, String nozzleDiameters,
                 boolean supportUsed, boolean labelObjects, List<FilamentUse> filaments, List<ObjectInfo> objects,
                 List<String> warnings, boolean hasGcode, String gcodeMd5, long gcodeBytes, byte[] thumbnailPng) {}
record FilamentUse(int id, String trayInfoIdx, String type, String colorHex, double usedMeters, double usedGrams) {}
```

Extra data if `slice_info.config` is missing: G-code header between `; HEADER_BLOCK_START` and `; HEADER_BLOCK_END`
(`BambuStudio/src/libslic3r/GCode.cpp:2595`, `GCode/GCodeProcessor.cpp:718-769`): `; model printing time: …; total estimated time: …`,
`; total layer number: N`, `; total filament weight [g] : …`, `; total filament length [mm] : …`, `; max_z_height: …`,
`; filament_density: …`, `; filament_diameter: …`. Read only the first ~200 lines of the entry.

Thumbnails: `Metadata/plate_N.png` → Glyphora `ImageLoader.decodePng(bytes)` (AWT-free) → `PixelImage`. Great for a `print` confirmation
screen (thumbnail + time + grams + filament swatches from `color`).

### 4.4 Print flow

1. Open the local file, list plates, show `PlateInfo`; pick plate (default: the only one / lowest index).
2. Validate: has `plate_N.gcode`; `printer_model_id` matches the connected printer (`N1`); printer idle (MQTT `gcode_state`); SD card present (MQTT `sdcard` status — A1 mini cannot print without it).
3. FTPS upload to `/` (or `/cache/`), sanitised remote name ending in `.gcode.3mf` or `.3mf`; verify with `SIZE`.
4. MQTT publish to `device/<SERIAL>/request` (full field semantics in the MQTT doc):

```json
{"print": {"sequence_id": "1", "command": "project_file",
  "param": "Metadata/plate_1.gcode",
  "url": "file:///sdcard/job.gcode.3mf",
  "file": "job.gcode.3mf", "subtask_name": "job",
  "project_id": "0", "profile_id": "0", "task_id": "0", "subtask_id": "0", "md5": "",
  "bed_type": "auto", "timelapse": false, "bed_leveling": true, "flow_cali": false, "vibration_cali": false,
  "layer_inspect": false, "use_ams": false, "ams_mapping": [0]}}
```

   A1 mini uses `file:///sdcard/<path>` (ha-bambulab `LEGACY_SDCARD_PRINTERS` includes `A1MINI`, `const.py:46-56`; newer models use `ftp:///<path>`).
   Note the key is spelled `bed_leveling` in ha-bambulab/bambu-mcp and `bed_levelling` in OpenBambuAPI/OctoPrint payloads — resolve in the MQTT doc. `md5` may be left empty for local prints **[M]**; if supplied its exact expected value (file MD5 vs `plate_N.gcode.md5`) is UNVERIFIED.
5. Watch `push_status` (`gcode_state`, `gcode_file`, `subtask_name`, `gcode_file_prepare_percent`, `mc_percent`) for acceptance. With the 2025 authorization firmware and Developer Mode off, the command is rejected (§6.4).

For a job that is *already* on the printer (`print --remote /cache/x.3mf`): download just enough to preview — the ZIP central directory
needs random access, which FTP lacks (`REST` unverified), so either download the whole file to a cache dir keyed by `size-name`
(ha-bambulab does this, `models.py:3062-3075`) or use the unpacked `/data/Metadata` files of the active job (§1.3 #5).

---

## 5. Timelapse and log retrieval

### 5.1 Timelapse

- Location `/timelapse/` on FTP **[H]**; thumbnails `/timelapse/thumbnail/<stem>.jpg` **[M]** (may not exist on A1 — treat as optional).
- File names: `video_YYYY-MM-DD_HH-MM-SS.mp4` (ha-bambulab sample listing) ; `.avi` on P1/A1 with older firmware (OctoPrint plugin selects `.mp4` only for X1, `.avi` otherwise; forum: A1 files are AVI/MJPEG). Accept `.mp4`, `.avi`, `.mov`.
- A timelapse is recorded only if enabled (`project_file.timelapse: true` or printer setting / `camera.ipcam_timelapse`). On the A1 mini the camera is low-fps; the file is finalised some seconds after the print ends. **Stability check before download:** list, wait 2 s, list again, download only if the size is unchanged (`models.py:3553-3562` `_remote_file_is_stable`); also skip the newest file while `gcode_state` is `RUNNING`.
- Listing order is not guaranteed; sort by the timestamp embedded in the name, fall back to LIST mtime.
- Download with size verification; cache as `<size>-<name>`; resumable download not available (no verified `REST`) — on failure restart the file.
- The A1 mini has no eMMC user storage; a full SD card silently stops timelapses. `timelapse prune --keep N | --older-than 30d` (DELE) is a valuable command; show free space only if a reliable source exists (MQTT has SD status but not free bytes — UNVERIFIED; FTP has no `AVBL`/`SITE DF` verified).
- AVI (MJPEG) plays poorly in browsers/phones: offer `--convert` that shells out to `ffmpeg -i in.avi -c:v libx264 -pix_fmt yuv420p out.mp4` when ffmpeg is on PATH.
- Newer models expose timelapse through the port-6000 file tunnel with separate "internal/external" storages (`ha-bambulab media_sources.py:438-823`); **not applicable to A1 mini** (port 6000 is the camera there).

### 5.2 Logs

- There is no log stream over the LAN. Logs must first be **exported on the printer screen** (A1 mini: Settings → export log to the microSD card; Bambu wiki "how to upload log"), which writes folders `logger/`, `recorder/`, `corelogger/` at the SD root **[M]**. After that they are ordinary files reachable over FTPS: `logs ls`, `logs get --all -o ./printer-logs/`, optionally packed into a `.zip`/`.tar.gz` for a support ticket.
- Log contents are partly encrypted/binary and meant for Bambu support **[L]**; do not promise parsing. UNVERIFIED: exact file names and whether an MQTT command can trigger the export (none found in OpenBambuAPI `mqtt.md`).
- What the tool *can* log itself, and should: MQTT `push_status` deltas, HMS error codes, FTP command trace (`addProtocolCommandListener(new PrintCommandListener(writer, true))` — the `true` suppresses the password), camera reconnects — into `$XDG_STATE_HOME/bambu-a1-mini-ctl/` with redaction of access code and serial.
- `/image/` holds job preview images (bambulabs_api `last_image_print` reads the last entry) — handy for a "history" view without downloading 3MFs **[M]**.

---

## 6. Security notes

### 6.1 Printer TLS certificates

- Each printer presents a device certificate with `CN = <SERIAL>`, **no IP SAN**, issued by Bambu's private CA (`OpenBambuAPI/tls.md`). Chain for current devices: device cert → (model-specific intermediate, e.g. `BBL Device CA N7-V2` for P2S) → `BBL CA2 RSA`/`BBL CA2 ECC` → `BBL CA`. Older firmware: device cert → `BBL CA` directly **[M]**.
- Trust bundle shipped by ha-bambulab (`pybambu/certs/bambu.cert`, same file as `OpenBambuAPI/examples/ca_cert.pem`, 5 certs):

| Subject | Issuer | Not after | SHA-256 fingerprint |
|---|---|---|---|
| `C=CN, O=BBL Technologies Co. Ltd, CN=BBL CA2 RSA` | self | 2050-06-17 | `E9:8F:19:57:8B:3F:12:4A:CE:6B:8A:24:7F:FE:DA:52:DC:99:C8:9F:D4:E7:D2:0C:82:82:99:77:B7:F3:35:02` |
| `… CN=BBL CA2 ECC` | self | 2050-06-17 | `1F:99:D8:46:71:8C:8D:33:3A:C3:19:CB:8E:70:91:9A:B6:32:36:09:0F:BA:DD:E9:09:BA:4A:6F:08:67:A6:83` |
| `… CN=BBL CA2 RSA` | `BBL CA` (cross) | 2035-06-15 | `3D:13:01:9B:45:A4:FA:8A:6C:B8:DC:0F:D7:BE:CB:B1:9B:B2:BF:0C:2F:CB:94:34:A9:34:5F:A5:86:80:DA:0B` |
| `… CN=BBL CA2 ECC` | `BBL CA` (cross) | 2035-06-15 | `E8:98:48:32:24:F9:09:2F:57:5D:62:74:33:BB:21:ED:9D:12:5A:77:E3:63:5B:0D:A6:FC:18:FE:85:0A:02:D7` |
| `C=CN, O=BBL Technologies Co., Ltd, CN=BBL CA` | self | 2032-04-01 | `03:0B:CA:81:CE:CE:18:B7:EF:F3:CF:D2:B7:5D:09:D3:EF:CA:89:3B:C0:69:60:9E:37:FA:04:25:7F:E4:D8:40` |

  ha-bambulab additionally ships per-model intermediates (`bambu_p2s_250626.cert` etc.) — evidence that new models/firmware add CAs over time. Which chain an A1 mini on current firmware presents is UNVERIFIED (`openssl s_client -connect <PRINTER_IP>:8883 -showcerts` on first hardware contact; record result in this doc).
- Known validation quirks: the CA certs lack a key-usage extension (Python 3.13 strict mode rejects them, `bambu_client.py:1213-1215`); hostname/IP never matches (`check_hostname = False` everywhere). Java's PKIX validator is not known to reject a CA without keyUsage (basicConstraints CA=true suffices) — UNVERIFIED against the real chain.

### 6.2 Trust model: recommendation = CA validation **and** serial binding, with TOFU pin as fallback

Implement one `X509ExtendedTrustManager` used by MQTT, FTPS and camera (`SSLContext` per printer profile). It must be the *Extended*
variant: (a) JSSE then delegates endpoint identification to it, (b) that is what allows `setEndpointIdentificationAlgorithm("HTTPS")`,
which the FTPS session reuse needs on no-EMS servers (§1.6).

`checkServerTrusted(chain, authType, socket|engine)` logic:

1. **Pinned mode** (profile has `tls.pin = sha256:<hex of leaf SubjectPublicKeyInfo>`): accept iff the leaf SPKI hash matches. Nothing else is checked. Survives CA changes and firmware updates that keep the device key; a key change is a loud, explicit error with a `trust --reset` hint.
2. **CA mode** (no pin yet): build a `PKIXParameters` from the bundled BBL CA PEMs (resource file, copy of `ca_cert.pem` + intermediates; revocation off — no CRL/OCSP is reachable on a LAN), validate the chain, then require `leaf CN == profile.serial` (constant-time compare not needed; exact, case-sensitive). On success, **store the SPKI pin** (so later connections use mode 1).
3. **TOFU fallback** (chain does not validate against the bundle — new CA generation, or a modded/X1Plus firmware with a self-signed cert): interactive prompt showing subject, issuer, validity, SHA-256 fingerprint and whether `CN == serial`; on "yes" store the pin. Non-interactive runs fail unless `--tls-pin <sha256>` or `--insecure` is given.
4. `--insecure` / `tls.verify=false`: accept anything, print a warning on every run, and never auto-follow SSDP IP changes in this mode.

Why not pure TOFU: the first connection would send the access code to whoever answers on that IP. Why not CA-only: every Bambu printer
ever made validates against the same CA, so without the `CN == serial` binding any other Bambu device (or anyone with a device key extracted
from one) on the network could impersonate the target; and the bundle will age. Bundle + serial + pin covers both.

Pitfalls: never call `HttpsURLConnection.setDefaultSSLSocketFactory`/`SSLContext.setDefault` with this manager; do not set the JVM-wide
`jdk.internal.httpclient.disableHostnameVerification`; the Paho/HiveMQ MQTT client must be given the same `SSLContext` and have its own
hostname verification disabled *because* our trust manager does the serial check (see MQTT doc). Limit protocols to TLS 1.2 on all three
channels unless hardware testing shows 1.3 works.

### 6.3 Storing the access code on Linux

The access code is an 8-character LAN password, shown on the printer screen, regenerable there, and gives full local control. Treat it as a secret but keep the UX simple.

Resolution order (first hit wins), all three supported:

1. `--access-code-file <path>` / `--access-code-stdin` (never a plain `--access-code VALUE` flag: it leaks via `ps` and shell history; if provided for convenience, mark it hidden and warn). With picocli: `@Option(names = "--access-code", interactive = true, arity = "0..1")` prompts without echo via `System.console()`.
2. Environment `BAMBU_ACCESS_CODE` (also `BAMBU_HOST`, `BAMBU_SERIAL`) — for CI/containers/systemd `EnvironmentFile=`/`LoadCredential=`. Visible in `/proc/<pid>/environ` to the same user; document that.
3. **Secret Service** (GNOME Keyring / KWallet / KeePassXC via D-Bus `org.freedesktop.secrets`) when a session bus is available:
   - Simplest, dependency-free: exec `secret-tool` (libsecret-tools). Store: `secret-tool store --label="bambu-a1-mini-ctl <SERIAL>" service bambu-a1-mini-ctl serial <SERIAL>` with the secret written to the process **stdin**; read: `secret-tool lookup service bambu-a1-mini-ctl serial <SERIAL>` (stdout, no trailing newline guaranteed — trim). Use `ProcessBuilder`, never a shell string. Detect availability with `secret-tool --version`/exit codes and `DBUS_SESSION_BUS_ADDRESS`.
   - Pure-JVM alternative: `de.swiesend:secret-service` (latest on Central is `3.0.0-alpha`; pre-release) on `com.github.hypfvieh:dbus-java-core:5.2.2` (+ a transport artifact). More code, alpha quality, problematic for native-image → only if `secret-tool` proves insufficient.
   - Headless/SSH sessions usually have no unlocked keyring → must degrade gracefully to (4), not hang on an unlock prompt (apply a timeout to the subprocess).
4. **Config file** `${XDG_CONFIG_HOME:-~/.config}/bambu-a1-mini-ctl/config.toml` (profiles: name, host, serial, model, tls pin) with the secret in a **separate** file `credentials.toml` in the same dir, so the main config can be shared/committed to dotfiles.
   - Create with `Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))` (atomic 0600 at creation, no chmod race); directory `rwx------`. Write via temp file in the same dir + `Files.move(ATOMIC_MOVE)`.
   - On load: `Files.getPosixFilePermissions`; if group/other bits are set or the owner is not the current user, refuse (ssh-style) with a fix-it message; `--allow-insecure-permissions` to override.
   - Do not invent encryption with a hard-coded key (obfuscation only). If "encrypted at rest without a keyring" is wanted later, integrate `systemd-creds` or `age`/`pass` as external helpers.

Hygiene: hold the code in `char[]`/byte[] where the APIs allow (Commons Net `login` and MQTT clients take `String`/`byte[]`, so this is
best-effort); redact it and the serial in logs, `--debug` FTP traces (`PrintCommandListener(…, suppressLogin = true)`), crash reports and
`--json` output; never echo it in the TUI (masked field with reveal toggle); never put it in a URL (`ftps://bblp:code@…`) that might be logged;
the port-6000 auth packet and MQTT CONNECT carry it in clear inside TLS — hence §6.2 before any credential is sent.
State/cache dirs: `$XDG_STATE_HOME` (logs, known pins could also live in config), `$XDG_CACHE_HOME/bambu-a1-mini-ctl/` (downloaded 3MFs, thumbnails, timelapses default target = current dir).

### 6.4 2025 "Authorization Control" firmware — impact on these interfaces

- Rolled out January 2025 on X1 (firmware number not re-checked here) and in mid-2025 on P1/A1; for the **A1 series the first such firmware is 01.05.00.00** (All3DP, SimplyPrint). It adds per-command authorization for "critical operations" sent by third-party clients, and a **Developer Mode** switch (only available together with LAN-only mode) that turns the checks off: "enabling it will open the MQTT channel, live stream, and FTP" and "the printer will accept all control commands without verifying their source" (Bambu wiki *third-party integration* / *enable developer mode*, quoted via search results; wiki pages could not be fetched directly — HTTP 402). Developer Mode disables cloud connection and Bambu Handy.
- Practical matrix for a local tool on fw ≥ 01.05.00.00 (**[M]**; rows marked ? are UNVERIFIED and must be probed on the device):

| Printer mode | MQTT read (status) | MQTT control (print/pause/gcode…) | FTPS 990 | Camera 6000 |
|---|---|---|---|---|
| Cloud mode (not LAN-only) | yes, with access code | **rejected** without Bambu signature | reachable with access code (ha-bambulab reads files in this mode) ? writes | yes ? |
| LAN-only, Developer Mode **off** | yes | **rejected** | ? | ? |
| LAN-only + **Developer Mode on** | yes | yes (as before 2025) | yes | yes |

  → **The project requires LAN-only + Developer Mode for control features.** A `doctor` command should detect the situation: SSDP `DevConnect: lan`,
  MQTT command replies carrying an authorization error (commonly reported as `err_code 84033543` / "MQTT Command verification failed" — exact value to be confirmed in the MQTT doc), FTP `530`/`550` on STOR, camera EOF after auth; and print the on-printer path to enable Developer Mode.
- `bambu-mcp` README claims that without Developer Mode `project_file` is blocked while `gcode_file` and other commands still work **[L]** — do not rely on it.
- The access code changes when LAN-only mode is toggled or on user refresh; a factory reset changes code and possibly IP (`printer_address.py:112-124`). Map `530` (FTP), MQTT CONNACK 4/5 (bad credentials / not authorized) and camera-EOF to one clear "access code rejected — re-read it from the printer screen" error.
- Signed-command / X.509 client-cert schemes (`OpenBambuAPI/cloud-x509-auth.md`, Bambu Connect) are out of scope: local-only, Developer Mode.

---

## 7. Implementation checklist (derived)

1. `net.tls`: `PrinterTrustManager` (bundle + serial + SPKI pin + TOFU), `SSLContext` factory, TLS 1.2 only. Bundle the 5-cert PEM (+ model intermediates) as a resource; record its source commit.
2. `net.ftp`: `PrinterFtpsClient` exactly as §1.6; operations `list`, `stat(SIZE)`, `get`, `put(+verify, 426 tolerance, delete-before)`, `rm`, `mkdir`; single-connection executor (one virtual thread + queue) shared by CLI commands and TUI file browser; cleartext-`421` diagnosis.
3. `net.camera`: `Jpeg6000Source` (§2.1) → `AtomicReference<Frame>`; `camera snapshot -o file.jpg` (writes the JPEG bytes untouched), `camera watch` (TUI pane, Glyphora `PixelImage`).
4. `net.discovery`: passive listener on 2021 + 1990, parser, `discover [--timeout 8s] [--json]`, profile IP follow with cert check.
5. `model.threemf`: ZIP/XML reader → `PlateInfo`; validation (`N1`, has gcode); thumbnail extraction.
6. `secrets`: resolver chain flag/file → env → secret-tool → 0600 file.
7. Tests without hardware: keep a loopback FTPS fixture (the experiment used pyftpdlib with a `TLS_DTPHandler` subclass rejecting non-resumed sessions and an implicit-TLS `TLS_FTPHandler` subclass); a pure-Java alternative is Apache MINA FtpServer (`org.apache.ftpserver:ftpserver-core`, implicit SSL listener) — not evaluated. Camera and SSDP are trivial to fake with a local TLS server / UDP sender replaying §2.1 / §3.2 bytes. Golden 3MF fixtures: export a tiny sliced plate from Bambu Studio/Orca for `N1`.
8. First hardware session — resolve the UNVERIFIED items in this order: cert chain + TLS version/EMS on 8883/990/6000; `ls /` tree; does the data channel require reuse (run once with `installReuse()` skipped); `FEAT`; timelapse extension and thumbnail dir; camera resolution/fps/second-viewer behaviour; SSDP ports actually used and interval; `gcode_file` with plain `.gcode`; behaviour with Developer Mode off.

## 8. Open questions / UNVERIFIED list

- A1 mini FTP: reuse enforced? EMS? TLS 1.3? `FEAT` output, `REST`/`MDTM`/`RNFR` support, max concurrent sessions, NOOP during transfer, free-space query.
- Exact SD layout on current A1 mini firmware (`/image`, `/ipcam` or `cam`, `/timelapse/thumbnail`, `/data/Metadata` vs `/Metadata`).
- Timelapse container/codec on current firmware (`.avi` MJPEG vs `.mp4`).
- Camera: delivered resolution (720p vs 1080p), real frame interval, viewer limit count, availability when idle/sleeping, effect of Developer Mode off.
- SSDP: destination ports on A1 mini (2021 only, or also 1990/1900 multicast), interval, meaning of `DevCap`, mapping of `DevVersion`, reply to M-SEARCH.
- Which CA chain the A1 mini presents today; whether Java PKIX accepts it with the bundled roots.
- `project_file.md5` semantics; `bed_leveling` vs `bed_levelling` spelling; plain `.gcode` printing path form.
- Authorization firmware: precise behaviour of FTPS writes and camera with Developer Mode off; exact MQTT error code.

## 9. Sources

- OpenBambuAPI: https://github.com/Doridian/OpenBambuAPI (`ftp.md`, `video.md`, `tls.md`, `lan-file-tunnel.md`, `mqtt.md`, `examples/ca_cert.pem`)
- ha-bambulab: https://github.com/greghesp/ha-bambulab (`custom_components/bambu_lab/pybambu/bambu_client.py`, `media_sources.py`, `models.py`, `utils.py`, `const.py`, `certs/`; `printer_address.py`)
- bambu-farm (Java): https://github.com/TFyre/bambu-farm (`bambu/src/main/java/com/tfyre/ftp/BambuFtp.java`, `FTPSClientProvider.java`, `view/batchprint/ProjectFile.java`, README "Bouncy Castle")
- bambulabs_api: https://github.com/BambuTools/bambulabs_api (`ftp_client.py`, `camera_client.py`)
- OctoPrint-BambuPrinter: https://github.com/jneilliii/OctoPrint-BambuPrinter (`printer/file_system/ftps_client.py`, `bambu_print_plugin.py`)
- bambu-connect: https://github.com/mattcar15/bambu-connect ; bambu-mcp: https://github.com/schwarztim/bambu-mcp
- Bambu Studio: https://github.com/bambulab/BambuStudio (`src/libslic3r/Format/bbs_3mf.cpp`, `resources/printers/N1.json`, `src/slic3r/GUI/DeviceCore/DevManager.cpp`)
- SSDP packet capture + VLAN analysis: https://nuxx.net/blog/?p=19855 ; spoofing gists: https://gist.github.com/Alex-Schaefer/72a9e2491a42da2ef99fb87601955cc3 ; notes: https://contentnation.net/de/grumpydevelop/bl-knowledge ; forum: https://forum.bambulab.com/t/use-ssdp-standards/7173
- FTP forum thread (P1/A1): https://forum.bambulab.com/t/we-can-now-connect-to-ftp-on-the-p1-and-a1-series/6464
- Commons Net: https://commons.apache.org/proper/commons-net/ ; session-reuse issue NET-408: https://issues.apache.org/jira/browse/NET-408 ; classic reflection workaround: https://eng.wealthfront.com/?p=2009 ; BC approach: https://stackoverflow.com/a/77587106
- Authorization firmware: https://blog.bambulab.com/updates-and-third-party-integration-with-bambu-connect ; https://wiki.bambulab.com/en/software/third-party-integration ; https://wiki.bambulab.com/en/knowledge-sharing/enable-developer-mode ; https://all3dp.com/4/bambu-labs-controversial-authorization-control-hits-budget-3d-printers/ ; https://help.simplyprint.io/en/article/bambu-lab-lan-only-mode-and-developer-mode-how-to-enable-xa0hch/
- A1 mini logs: https://wiki.bambulab.com/en/a1-mini/troubleshooting/how-to-upload-log ; firmware history: https://wiki.bambulab.com/en/a1-mini/manual/a1-mini-firmware-release-history (both not directly fetchable, HTTP 402; content via search snippets)
- Terminal graphics: https://sw.kovidgoyal.net/kitty/graphics-protocol/ ; https://iterm2.com/documentation-images.html ; https://vt100.net/docs/vt3xx-gp/chapter14.html (sixel) ; https://hpjansson.org/chafa/
- Local experiments (JDK Temurin 25.0.5.1, loopback only): TLS session-reuse matrix and Commons Net 3.13.0 end-to-end run described in §1.6.
