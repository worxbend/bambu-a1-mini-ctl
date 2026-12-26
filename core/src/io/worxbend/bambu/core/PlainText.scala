package io.worxbend.bambu.core

/** Names come from files and from the printer: nothing in them may control the terminal or mislead who reads them. */
object PlainText:

  /** `text` without what cannot be seen or changes how the rest is read. `kept` may stay all the same. */
  def of(text: String, kept: String = ""): String =
    val plain = java.lang.StringBuilder(text.length)
    // by code points: some invisible characters are pairs, and half of a pair is no character
    text.codePoints.filter(c => isPlain(c) || kept.indexOf(c) >= 0).forEach(plain.appendCodePoint(_): Unit)
    plain.toString

  /**
   * `value` as a JSON document that can be shown on a terminal: what [[of]] would take out is written as `\u202e`, which
   * means the same to every reader. JSON itself asks that only of the first 32 characters.
   */
  def json(value: ujson.Value, indent: Int = -1): String =
    val text  = ujson.write(value, indent)
    val shown = java.lang.StringBuilder(text.length)
    text.codePoints.forEach: c =>
      if isPlain(c) || c == '\n' then shown.appendCodePoint(c): Unit
      else Character.toChars(c).foreach(half => shown.append(f"\\u${half.toInt}%04x"): Unit)
    shown.toString

  private def isPlain(codePoint: Int): Boolean = Character.getType(codePoint).toByte match
    case Character.CONTROL | Character.FORMAT | Character.SURROGATE => false
    case Character.LINE_SEPARATOR | Character.PARAGRAPH_SEPARATOR   => false
    case _                                                          => true
