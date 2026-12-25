package io.worxbend.bambu.cli

import java.util.Locale

/** The values of `-o` (20-cli section 3.1). Each command lists the ones it can print. */
enum OutputFormat:
  case Human, Wide, Plain, Json, Ndjson, Raw

  def name: String = toString.toLowerCase(Locale.ROOT)
