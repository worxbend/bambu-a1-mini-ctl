package io.worxbend.bambu.config

import io.worxbend.bambu.core.session.ConfirmPolicy
import io.worxbend.bambu.core.session.SafetyConfig

import scala.concurrent.duration.*

import com.typesafe.config.Config

/**
 * The effective settings, one case class per section of `config.example.conf` (10-arch section 14.3); the defaults are
 * in `reference.conf`. Printer profiles are read by `Profiles`.
 */
final case class Settings(
    connection: ConnectionSettings,
    safety: SafetySettings,
    presets: Map[String, Preset],
    ui: UiConfig,
    output: OutputSettings,
    logging: LoggingSettings,
    waiting: WaitSettings,
    status: StatusSettings,
    hooks: Map[String, Hook],
    /** Option defaults by `<command path>.<long option>`, for example `print.bed-leveling`. */
    defaults: Map[String, String],
)

final case class ConnectionSettings(
    connectTimeout: FiniteDuration,
    firstReportTimeout: FiniteDuration,
    commandTimeout: FiniteDuration,
    keepAlive: FiniteDuration,
    refreshMinInterval: FiniteDuration,
    quietAfter: FiniteDuration,
    backoffInitial: FiniteDuration,
    backoffMax: FiniteDuration,
    helpers: HelperTimeouts,
    ftps: FtpsSettings,
    camera: CameraSettings,
    discovery: DiscoverySettings,
)

/** How long an external program may take to hand over an access code. */
final case class HelperTimeouts(keyring: FiniteDuration, command: FiniteDuration)
final case class FtpsSettings(
    dataTimeout: FiniteDuration,
    idleClose: FiniteDuration,
    noopKeepalive: Option[FiniteDuration],
)
final case class CameraSettings(stallTimeout: FiniteDuration, maxFps: Double)
final case class DiscoverySettings(window: FiniteDuration, ports: Vector[Int])

/** `guard` goes to `Limits.merge`, which compares it with the hard limits (10-arch section 8.2). */
final case class SafetySettings(
    guard: SafetyConfig,
    maxStateAge: FiniteDuration,
    allowUploadWhilePrinting: Boolean,
    idleHeaterWarning: FiniteDuration,
)

final case class Preset(nozzle: Int, bed: Int)

/** `theme` is a name that only the theme catalog can judge; the other words are checked here. */
final case class UiConfig(
    theme: String,
    glyphs: String,
    motion: String,
    frameCap: Int,
    mouse: Boolean,
    splash: Boolean,
    experimental: Boolean,
    cameraRenderer: String,
    cameraThumbnail: String,
    cameraCommand: Vector[String],
)

final case class OutputSettings(format: String, color: String)
final case class LoggingSettings(level: String, redactIdentifiers: Boolean, maxSizeBytes: Long, keep: Int)
final case class WaitSettings(reconnectGrace: FiniteDuration, coolNozzle: Int, coolBed: Int)
final case class StatusSettings(lineTemplate: String, waybarIcon: String)

/** `run` is an argument vector; it is never handed to a shell. */
final case class Hook(on: String, run: Vector[String])

object Settings:

  /** Throws `ConfigException`; `ConfigLoader` turns it into an error with file and line. */
  private[config] def decode(config: Config): Settings =
    val root = Section(config, None)
    checkVersion(root)
    Settings(
      connection = connection(root.section("connection")),
      safety = safety(root.section("safety")),
      presets = root.named("presets"): preset =>
        preset.onlyKeys("nozzle", "bed")
        Preset(preset.atLeast("nozzle", 0), preset.atLeast("bed", 0))
      ,
      ui = ui(root.section("ui")),
      output = OutputSettings(
        root.oneOf("output.format", "human", "wide", "plain", "json", "ndjson", "raw"),
        root.oneOf("output.color", "auto", "always", "never"),
      ),
      logging = LoggingSettings(
        level = root.oneOf("logging.level", "trace", "debug", "info", "warn", "error"),
        redactIdentifiers = root.boolean("logging.redact-identifiers"),
        maxSizeBytes = root.bytes("logging.max-size"),
        keep = root.atLeast("logging.keep", 0),
      ),
      waiting = WaitSettings(
        reconnectGrace = root.duration("wait.reconnect-grace"),
        coolNozzle = root.atLeast("wait.cool-nozzle", 0),
        coolBed = root.atLeast("wait.cool-bed", 0),
      ),
      status = StatusSettings(root.string("status.line-template"), root.string("status.waybar-icon")),
      hooks = root.named("hooks"): hook =>
        hook.onlyKeys("on", "run")
        Hook(hook.string("on"), hook.strings("run"))
      ,
      defaults = defaults(root.section("defaults")),
    )

  private def checkVersion(root: Section): Unit = if root.int("schema-version") != 1 then
    root.bad("schema-version", "this version of bambu reads schema-version 1 only")

  private def connection(c: Section) = ConnectionSettings(
    connectTimeout = c.duration("connect-timeout"),
    firstReportTimeout = c.duration("first-report-timeout"),
    commandTimeout = c.duration("command-timeout"),
    keepAlive = c.duration("keep-alive"),
    refreshMinInterval = c.duration("refresh-min-interval"),
    quietAfter = c.duration("quiet-after"),
    backoffInitial = c.duration("backoff.initial"),
    backoffMax = c.duration("backoff.max"),
    helpers = HelperTimeouts(c.duration("helper-timeout.keyring"), c.duration("helper-timeout.command")),
    ftps = FtpsSettings(
      dataTimeout = c.duration("ftps.data-timeout"),
      idleClose = c.duration("ftps.idle-close"),
      noopKeepalive = Option.when(c.string("ftps.noop-keepalive") != "off")(c.duration("ftps.noop-keepalive")),
    ),
    camera = CameraSettings(c.duration("camera.stall-timeout"), c.positive("camera.max-fps")),
    discovery = DiscoverySettings(
      window = c.duration("discovery.window"),
      ports = c.ints("discovery.ports"),
    ),
  )

  /** Later than this the guard would judge the printer by what it did before it went silent (`connection.quiet-after`). */
  private val OldestState = 60.seconds

  private def safety(c: Section) = SafetySettings(
    guard = SafetyConfig(
      confirm = if c.oneOf("confirm", "auto", "always") == "always" then ConfirmPolicy.Always else ConfirmPolicy.Auto,
      nozzleSoftMax = c.atLeast("nozzle-soft-max", 0),
      bedSoftMax = c.atLeast("bed-soft-max", 0),
      jogMaxStepMm = c.positive("jog-max-step-mm"),
      extrudeMinNozzleC = c.atLeast("extrude-min-nozzle-c", 0),
      extrudeMaxLengthMm = c.positive("extrude-max-length-mm"),
      gcodeBlocklistExtra = c.strings("gcode-blocklist-extra"),
    ),
    maxStateAge = c.durationUpTo("max-state-age", OldestState),
    allowUploadWhilePrinting = c.boolean("allow-upload-while-printing"),
    idleHeaterWarning = c.duration("idle-heater-warning"),
  )

  private def ui(c: Section) = UiConfig(
    theme = c.string("theme"),
    glyphs = c.oneOf("glyphs", "unicode", "nerd", "ascii"),
    motion = c.oneOf("motion", "full", "reduced", "off"),
    frameCap = c.atLeast("frame-cap", 1),
    mouse = c.boolean("mouse"),
    splash = c.boolean("splash"),
    experimental = c.boolean("experimental"),
    cameraRenderer = c.oneOf("camera.renderer", "auto", "pixel", "blocks", "braille", "external", "off"),
    cameraThumbnail = c.oneOf("camera.thumbnail", "live", "onscreen", "off"),
    cameraCommand = if c.has("camera.command") then c.strings("camera.command") else Vector.empty,
  )

  private def defaults(c: Section): Map[String, String] = c.leaves
    .map: (path, value) =>
      value.unwrapped match
        case _: java.util.List[?] => c.bad(path, "an option default is a single value, not a list")
        case scalar               => ConfigLoader.dotted(path) -> scalar.toString
    .toMap
