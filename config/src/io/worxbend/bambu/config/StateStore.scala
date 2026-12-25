package io.worxbend.bambu.config

import io.worxbend.bambu.core.command.ProjectUrl
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.port.Result

import java.nio.file.Path
import java.time.Instant
import java.time.format.DateTimeParseException

import scala.util.control.NonFatal

/** The certificate key a printer showed when it was first trusted; `spkiSha256` as in `TrustPolicy.Pin`. */
final case class LearnedPin(spkiSha256: String, at: Instant)

/** Which of two possible wire forms this printer turned out to accept (10-arch section 7.4). */
final case class Learned(
    temperaturePath: Option[TemperaturePath] = None,
    projectUrl: Option[ProjectUrl] = None,
)

final case class ProfileState(
    pin: Option[LearnedPin] = None,
    /** An address found by discovery that replaces the one of the profile. */
    host: Option[String] = None,
    lastFirmware: Option[String] = None,
    learned: Learned = Learned(),
)

/** Content of `state.json`: what the tool remembers, as opposed to what the user configured. */
final case class AppState(
    currentProfile: Option[String] = None,
    profiles: Map[String, ProfileState] = Map.empty,
    /** Preferences changed inside the TUI, by the key they have in the file (`theme`, `lastScreen`, …). */
    ui: Map[String, String] = Map.empty,
):
  def profile(name: String): ProfileState = profiles.getOrElse(name, ProfileState())

  def withProfile(name: String)(change: ProfileState => ProfileState): AppState =
    copy(profiles = profiles.updated(name, change(profile(name))))

  /** Forgets a removed profile, including that it was the current one. */
  def without(name: String): AppState =
    copy(currentProfile = currentProfile.filterNot(_ == name), profiles = profiles - name)

  /** The preferences that also have a key in `config.conf`, by that key; `ConfigLoader.load` puts them above it. */
  def uiSettings: Map[String, String] = AppState.UiKeys.flatMap((name, key) => ui.get(name).map(key -> _))

object AppState:
  private val UiKeys = Map(
    "theme"          -> "ui.theme",
    "motion"         -> "ui.motion",
    "glyphs"         -> "ui.glyphs",
    "cameraRenderer" -> "ui.camera.renderer",
  )

/** Reads and updates `state.json`. Members this version does not know are kept as they are. */
final class StateStore(file: Path):

  def load(): Result[AppState] = read().map(_._2)

  /** Read-modify-write; safe against a second `bambu` doing the same. Nothing is written if nothing changes. */
  def update(change: AppState => AppState): Result[AppState] = AtomicFile.exclusively(file):
    read().flatMap: (json, before) =>
      val after = change(before)
      if after == before then Right(after)
      else
        StateStore.encode(json, before, after)
        AtomicFile.write(file, ujson.write(json, indent = 2) + "\n").map(_ => after)

  /** Backs `uikit.UiStateStore`: only strings, because this module does not know the preference types of the TUI. */
  def loadUi(): Result[Map[String, String]] = load().map(_.ui)

  def saveUi(preferences: Map[String, String]): Result[Unit] =
    update(state => state.copy(ui = state.ui ++ preferences)).map(_ => ())

  private def read(): Result[(ujson.Obj, AppState)] = AtomicFile
    .read(file)
    .flatMap:
      case None       => Right((ujson.Obj("schemaVersion" -> StateStore.SchemaVersion), AppState()))
      case Some(text) => StateStore.decode(text).left.map(BambuError.ConfigInvalid(file.toString, _))

object StateStore:
  private val SchemaVersion = 1

  private type Decoded[A] = Either[String, A]

  private def decode(text: String): Decoded[(ujson.Obj, AppState)] =
    for
      json     <-
        try Right(ujson.read(text))
        catch case NonFatal(_) => Left("not valid JSON; repair or delete the file")
      root     <- json match
                    case o: ujson.Obj => Right(o)
                    case _            => Left("not a JSON object")
      _        <- root.value.get("schemaVersion") match
                    case None | Some(ujson.Num(SchemaVersion)) => Right(())
                    case Some(_)                               => Left("written by another version of bambu")
      current  <- string(root, "currentProfile")
      sections <- section(root, "profiles")
      profiles <- each(sections.value.toVector): (name, value) =>
                    value match
                      case o: ujson.Obj => profile(o).left.map(why => s"profiles.$name.$why").map(name -> _)
                      case _            => Left(s"profiles.$name is not an object")
      ui       <- section(root, "ui")
    yield (root, AppState(current, profiles.toMap, ui.value.collect { case (k, ujson.Str(v)) => k -> v }.toMap))

  private def profile(json: ujson.Obj): Decoded[ProfileState] =
    for
      pinText  <- string(json, "pin")
      pinnedAt <- string(json, "pinnedAt")
      pin      <- (pinText, pinnedAt) match
                    case (None, _)               => Right(None)
                    case (Some(_), None)         => Left("pinnedAt is missing")
                    case (Some(hex), Some(when)) =>
                      for
                        key <- Profile.parsePin(hex).left.map(why => s"pin $why")
                        at  <-
                          try Right(Instant.parse(when))
                          catch case _: DateTimeParseException => Left("pinnedAt is not a time")
                      yield Some(LearnedPin(key, at))
      host     <- string(json, "host")
      _        <- host.map(Profile.parseHost(_).left.map(why => s"host $why")).getOrElse(Right(""))
      firmware <- string(json, "lastFirmware")
      learned  <- section(json, "learned")
      path     <- choice(learned, "tempPath", TemperaturePaths)
      url      <- choice(learned, "projectUrl", ProjectUrls)
    yield ProfileState(pin, host, firmware, Learned(path, url))

  private val TemperaturePaths = Map("command" -> TemperaturePath.Command, "gcode" -> TemperaturePath.Gcode)
  private val ProjectUrls      = Map("sdcard" -> ProjectUrl.SdCard, "ftp" -> ProjectUrl.Ftp)

  private def string(json: ujson.Obj, key: String): Decoded[Option[String]] = json.value.get(key) match
    case None | Some(ujson.Null) => Right(None)
    case Some(ujson.Str(text))   => Right(Some(text))
    case Some(_)                 => Left(s"$key is not a string")

  private def section(json: ujson.Obj, key: String): Decoded[ujson.Obj] = json.value.get(key) match
    case None | Some(ujson.Null) => Right(ujson.Obj())
    case Some(o: ujson.Obj)      => Right(o)
    case Some(_)                 => Left(s"$key is not an object")

  private def choice[A](json: ujson.Obj, key: String, values: Map[String, A]): Decoded[Option[A]] =
    string(json, key).flatMap:
      case None       => Right(None)
      case Some(text) =>
        values.get(text).map(Some(_)).toRight(s"learned.$key must be one of ${values.keys.mkString(", ")}")

  private def each[A, B](items: Vector[A])(decode: A => Decoded[B]): Decoded[Vector[B]] =
    items.foldLeft[Decoded[Vector[B]]](Right(Vector.empty))((done, item) => done.flatMap(d => decode(item).map(d :+ _)))

  /** Changes `json` in place, and only where the typed view changed. */
  private def encode(json: ujson.Obj, before: AppState, after: AppState): Unit =
    json("schemaVersion") = SchemaVersion
    set(json, "currentProfile", after.currentProfile)
    val profiles = child(json, "profiles")
    (before.profiles.keySet -- after.profiles.keySet).foreach(profiles.value.remove(_))
    for (name, state) <- after.profiles if !before.profiles.get(name).contains(state) do
      val entry   = child(profiles, name)
      set(entry, "pin", state.pin.map(p => s"sha256:${p.spkiSha256}"))
      set(entry, "pinnedAt", state.pin.map(_.at.toString))
      set(entry, "host", state.host)
      set(entry, "lastFirmware", state.lastFirmware)
      val learned = child(entry, "learned")
      set(learned, "tempPath", state.learned.temperaturePath.flatMap(nameIn(TemperaturePaths)))
      set(learned, "projectUrl", state.learned.projectUrl.flatMap(nameIn(ProjectUrls)))
    val ui       = child(json, "ui")
    (before.ui.keySet -- after.ui.keySet).foreach(ui.value.remove(_))
    after.ui.foreach((key, value) => ui(key) = value)

  private def nameIn[A](names: Map[String, A])(value: A): Option[String] = names.collectFirst { case (name, `value`) =>
    name
  }

  private def set(json: ujson.Obj, key: String, value: Option[String]): Unit = value match
    case Some(text) => json(key) = text
    case None       => json.value.remove(key): Unit

  private def child(json: ujson.Obj, key: String): ujson.Obj = json.value.get(key) match
    case Some(o: ujson.Obj) => o
    case _                  =>
      val created = ujson.Obj()
      json(key) = created
      created
