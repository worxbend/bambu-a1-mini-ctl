package io.worxbend.bambu.tui.state

/**
 * The screens, in the order of the tabs.
 *
 * @param key
 *   opens it
 * @param isBuilt
 *   whether there is something to open
 */
enum ScreenId(val key: Char, val title: String, val isBuilt: Boolean = false):
  case Dashboard extends ScreenId('1', "Dash", isBuilt = true)
  case Job       extends ScreenId('2', "Job")
  case Temps     extends ScreenId('3', "Temps")
  case Files     extends ScreenId('5', "Files")
  case Log       extends ScreenId('8', "Log")

object ScreenId:

  /** By the name that the settings remember and `--screen` takes. */
  def named(name: String): Option[ScreenId] = values.find(_.toString.equalsIgnoreCase(name))
