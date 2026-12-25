package io.worxbend.bambu.config

/** The environment variables of 10-arch section 14.2. An empty value counts as not set. */
object EnvNames:
  val Config         = "BAMBU_CONFIG"
  val Printer        = "BAMBU_PRINTER"
  val Host           = "BAMBU_HOST"
  val Serial         = "BAMBU_SERIAL"
  val AccessCodeFile = "BAMBU_ACCESS_CODE_FILE"
  val AccessCode     = "BAMBU_ACCESS_CODE"
  val Tls            = "BAMBU_TLS"
  val TlsPin         = "BAMBU_TLS_PIN"
  val Output         = "BAMBU_OUTPUT"
  val Ascii          = "BAMBU_ASCII"
  val Redact         = "BAMBU_REDACT"
  val Verbose        = "BAMBU_VERBOSE"
  val NoInput        = "BAMBU_NO_INPUT"
  val Timeout        = "BAMBU_TIMEOUT"
  val Demo           = "BAMBU_DEMO"
  val LogLevel       = "BAMBU_LOG_LEVEL"
  val Theme          = "BAMBU_THEME"
  val Motion         = "BAMBU_MOTION"

  val XdgConfigHome = "XDG_CONFIG_HOME"
  val XdgStateHome  = "XDG_STATE_HOME"
  val XdgDataHome   = "XDG_DATA_HOME"
  val XdgCacheHome  = "XDG_CACHE_HOME"

  /** `secret-tool` finds the keyring through it. */
  val SessionBus = "DBUS_SESSION_BUS_ADDRESS"
  val Path       = "PATH"

  extension (env: Map[String, String])
    private[config] def nonEmpty(name: String): Option[String] = env.get(name).map(_.trim).filter(_.nonEmpty)
