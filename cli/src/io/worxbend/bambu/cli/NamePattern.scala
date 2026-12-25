package io.worxbend.bambu.cli

import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

import scala.annotation.tailrec

/**
 * A pattern for file names on the printer: `*`, `?`, `[abc]`, `[a-z]` and `[!abc]`. As in a shell, a hidden file is meant
 * only by a pattern that begins with its dot. Letter case counts.
 */
final class NamePattern private (raw: String, pattern: Pattern):
  def matches(name: String): Boolean = (raw.startsWith(".") || !name.startsWith(".")) && pattern.matcher(name).matches

object NamePattern:
  def parse(raw: String): Either[String, NamePattern] =
    if raw.isEmpty || raw.contains('/') then Left(s"'$raw' is not a pattern for a file name")
    else
      try Right(new NamePattern(raw, Pattern.compile(translated(raw.toList, ""), Pattern.DOTALL)))
      catch case _: PatternSyntaxException => Left(s"'$raw' is not a pattern: check the range in [ ]")

  @tailrec private def translated(rest: List[Char], done: String): String = rest match
    case Nil           => done
    case '*' :: more   => translated(more, s"$done.*")
    case '?' :: more   => translated(more, s"$done.")
    case '[' :: more   =>
      val negated        = more.headOption.contains('!')
      val from           = if negated then more.drop(1) else more
      // a bracket that comes first is meant itself
      val (first, inner) = from.splitAt(1)
      val (set, after)   = inner.span(_ != ']')
      if first.isEmpty || after.isEmpty then translated(more, s"$done\\[")
      else
        val quoted = (first ++ set).flatMap(c => if c == '-' then "-" else Pattern.quote(c.toString)).mkString
        translated(after.drop(1), s"$done[${if negated then "^" else ""}$quoted]")
    case other :: more => translated(more, done + Pattern.quote(other.toString))
