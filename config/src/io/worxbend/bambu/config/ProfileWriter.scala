package io.worxbend.bambu.config

import io.worxbend.bambu.core.command.ProjectUrl
import io.worxbend.bambu.core.command.TemperaturePath
import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.port.Result

import java.nio.file.Path

import scala.jdk.CollectionConverters.*

import com.typesafe.config.ConfigFactory
import com.typesafe.config.ConfigRenderOptions
import com.typesafe.config.ConfigValueFactory

/** Writes and removes `profiles.d/<name>.conf`. `config.conf` belongs to the user and is never touched. */
final class ProfileWriter(paths: AppPaths):

  /** Creates or replaces the file. `known` are the profiles loaded before; it says who owns the name. */
  def save(profile: Profile, known: Profiles): Result[Unit] =
    val own  = profile.copy(origin = ProfileOrigin.OwnFile)
    val text = ProfileWriter.render(own)
    for
      _    <- Profile.parseName(own.name).left.map(BambuError.ConfigInvalid("the profile name", _))
      _    <- known.get(own.name).filter(_.origin == ProfileOrigin.ConfigFile).map(_ => userOwned(own.name)).toLeft(())
      file  = fileOf(own.name)
      // Nothing is written that `Profiles.load` would refuse or read differently.
      back <- ConfigLoader.decoding(file):
                Profile.decode(own.name, Section(ConfigFactory.parseString(text), None), ProfileOrigin.OwnFile)
      _    <-
        Either.cond(back == own, (), BambuError.ConfigInvalid(file.toString, "the profile cannot be stored as given"))
      _    <- AtomicFile.write(file, ProfileWriter.Header + text)
    yield ()

  /** The stored access code, the learned pin and `currentProfile` are the caller's to clean up. */
  def remove(name: String, known: Profiles): Result[Unit] =
    own(name, known).flatMap(_ => AtomicFile.delete(fileOf(name))).map(_ => ())

  /** The profile of exactly this name, if it is one that this class may change. */
  def own(name: String, known: Profiles): Result[Profile] = known.get(name) match
    case None                                            => Left(BambuError.ProfileNotFound(name, known.names))
    case Some(p) if p.origin == ProfileOrigin.ConfigFile => Left(userOwned(name))
    case Some(p)                                         => Right(p)

  def fileOf(name: String): Path = paths.profilesDir.resolve(s"$name.conf")

  private def userOwned(name: String): BambuError =
    BambuError.ConfigInvalid(paths.configFile.toString, s"profile '$name' is defined in this file; edit it there")

object ProfileWriter:
  private val Header = "# Written by `bambu profile`, which replaces the whole file. Keys: config.example.conf\n"

  /** The content of a file that defines `p`; the name of the file is that of the profile. */
  def render(p: Profile): String =
    val usual  = Profile(p.name, p.host, p.serial)
    val source = p.accessCode match
      case AccessCodeSource.Env(variable) => Vector("access-code.env" -> variable)
      case AccessCodeSource.Command(argv) => Vector("access-code.command" -> argv.asJava)
      case _                              => Vector.empty
    val trust  = p.trust match
      case TrustPolicy.Ca       => Vector("tls.mode" -> "ca")
      case TrustPolicy.Pin(hex) => Vector("tls.mode" -> "pin", "tls.pin" -> s"sha256:$hex")
      case TrustPolicy.Insecure => Vector("tls.mode" -> "insecure")
    val quirks = Vector(
      p.quirks.projectUrl.map:
        case ProjectUrl.SdCard => "quirks.project-url" -> "sdcard"
        case ProjectUrl.Ftp    => "quirks.project-url" -> "ftp"
      ,
      p.quirks.temperaturePath.map:
        case TemperaturePath.Auto    => "quirks.temp-path" -> "auto"
        case TemperaturePath.Command => "quirks.temp-path" -> "command"
        case TemperaturePath.Gcode   => "quirks.temp-path" -> "gcode"
      ,
      p.quirks.bedLevellingKey.map("quirks.bed-levelling-key" -> _),
      p.quirks.externalLoadTarget.map("quirks.external-load-target" -> _),
      Option.when(p.quirks.sni == SniMode.Serial)("quirks.sni" -> "serial"),
    ).flatten
    val values = Vector[(String, Any)](
      "host"               -> p.host,
      "serial"             -> p.serial.value,
      "model"              -> p.model.code,
      "access-code.source" -> p.accessCode.label,
    ) ++ source ++ trust ++ quirks ++ p.displayName.map("name" -> _) ++
      Option.when(!p.followIp)("follow-ip" -> false) ++
      p.limits.nozzleMax.map("limits.nozzle-max" -> _) ++ p.limits.bedMax.map("limits.bed-max" -> _) ++
      Option.when(p.ports.mqtt != usual.ports.mqtt)("ports.mqtt" -> p.ports.mqtt) ++
      Option.when(p.ports.ftps != usual.ports.ftps)("ports.ftps" -> p.ports.ftps) ++
      Option.when(p.ports.camera != usual.ports.camera)("ports.camera" -> p.ports.camera)
    val config = values.foldLeft(ConfigFactory.empty):
      case (done, (key, value)) => done.withValue(key, ConfigValueFactory.fromAnyRef(value))
    config.root.render(
      ConfigRenderOptions.defaults.setComments(false).setOriginComments(false).setJson(false),
    )
