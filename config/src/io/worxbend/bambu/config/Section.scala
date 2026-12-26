package io.worxbend.bambu.config

import java.util.concurrent.TimeUnit.NANOSECONDS

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

import com.typesafe.config.Config
import com.typesafe.config.ConfigException
import com.typesafe.config.ConfigUtil
import com.typesafe.config.ConfigValue
import com.typesafe.config.ConfigValueType

/**
 * Typed access to one section. Reads go through the root, so that messages name the whole key (`ui.camera.renderer`,
 * not `renderer`). Everything here throws `ConfigException`; `ConfigLoader.decoding` is the edge that catches it.
 */
final private[config] class Section(root: Config, at: Option[String]):
  private def full(path: String): String = at.fold(path)(prefix => s"$prefix.$path")

  def section(path: String): Section = Section(root, Some(full(path)))

  def has(path: String): Boolean             = root.hasPath(full(path))
  def string(path: String): String           = root.getString(full(path))
  def boolean(path: String): Boolean         = root.getBoolean(full(path))
  def int(path: String): Int                 = root.getInt(full(path))
  def bytes(path: String): Long              = root.getBytes(full(path))
  def strings(path: String): Vector[String]  = root.getStringList(full(path)).asScala.toVector
  def ints(path: String): Vector[Int]        = root.getIntList(full(path)).asScala.map(_.toInt).toVector
  def optional(path: String): Option[String] = Option.when(has(path))(string(path))

  def isSection(path: String): Boolean = root.getValue(full(path)).valueType == ConfigValueType.OBJECT

  /** Reads a string with one of the parsers the command line uses, whose `Left` is the message. */
  def parsed[A](path: String)(parse: String => Either[String, A]): A = parse(string(path)).fold(bad(path, _), identity)

  def bad(path: String, message: String): Nothing =
    throw ConfigException.BadValue(root.getValue(full(path)).origin, full(path), message)

  def duration(path: String): FiniteDuration =
    val length = root.getDuration(full(path), NANOSECONDS)
    // the smallest number of all is one that `FiniteDuration` refuses
    if length > 0 then FiniteDuration(length, NANOSECONDS).toCoarsest else bad(path, "must be longer than zero")

  def durationUpTo(path: String, limit: FiniteDuration): FiniteDuration =
    val length = duration(path)
    if length <= limit then length else bad(path, s"must be ${limit.toSeconds}s or less")

  def oneOf(path: String, allowed: String*): String =
    val value = string(path)
    if allowed.contains(value) then value else bad(path, s"must be one of ${allowed.mkString(", ")}")

  def atLeast(path: String, minimum: Int): Int =
    val value = int(path)
    if value >= minimum then value else bad(path, s"must be $minimum or more")

  def positive(path: String): Double =
    val value = root.getDouble(full(path))
    if value > 0 && value.isFinite then value else bad(path, "must be a number greater than zero")

  /** Path below this section and value of everything that is not a section itself. */
  def leaves: Vector[(String, ConfigValue)] = own.entrySet.asScala.toVector.map(entry => entry.getKey -> entry.getValue)

  /** The entries of a section whose keys are names, each decoded as a section of its own. */
  def named[A](path: String)(decode: Section => A): Map[String, A] =
    val parent = section(path)
    parent.own.root.keySet.asScala.toVector.map(name => name -> decode(parent.section(ConfigUtil.joinPath(name)))).toMap

  def onlyKeys(known: String*): Unit = own.root.entrySet.asScala.toVector
    .sortBy(_.getValue.origin.lineNumber)
    .foreach: entry =>
      if !known.contains(entry.getKey) then
        val path = full(ConfigUtil.joinPath(entry.getKey))
        throw ConfigException.BadValue(entry.getValue.origin, path, s"unknown key, expected ${known.mkString(", ")}")

  private def own: Config = at.fold(root)(root.getConfig)
