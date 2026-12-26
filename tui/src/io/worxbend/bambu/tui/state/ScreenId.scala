package io.worxbend.bambu.tui.state

/**
 * The screens, in the order of the tabs.
 *
 * @param key
 *   opens it
 * @param letter
 *   opens it after `g`
 * @param isBuilt
 *   whether there is something to open
 */
enum ScreenId(val key: Char, val letter: Char, val title: String, val isBuilt: Boolean = false):
  case Dashboard extends ScreenId('1', 'd', "Dash", isBuilt = true)
  case Job       extends ScreenId('2', 'j', "Job", isBuilt = true)
  case Temps     extends ScreenId('3', 't', "Temps", isBuilt = true)
  case Files     extends ScreenId('5', 'f', "Files", isBuilt = true)
  case Log       extends ScreenId('8', 'e', "Log")

object ScreenId:

  /** By the name that the settings remember and `--screen` takes. */
  def named(name: String): Option[ScreenId] = values.find(_.toString.equalsIgnoreCase(name))
