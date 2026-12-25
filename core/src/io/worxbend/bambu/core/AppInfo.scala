package io.worxbend.bambu.core

/** Names of the tool itself. Each is defined once here, so a rename is one edit. */
object AppInfo:

  /** The executable, as typed in a shell and printed in help and hints. */
  val Binary: String = "bambu"

  /** The directory under each `$XDG_*_HOME`. Not `bambu`: another tool already owns `~/.config/bambu/`. */
  val DirName: String = "bambu-a1-mini-ctl"

  val Description: String = "local control for the Bambu Lab A1 mini"

  val Repository: String = "https://github.com/worxbend/bambu-a1-mini-ctl"
