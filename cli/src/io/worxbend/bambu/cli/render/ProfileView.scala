package io.worxbend.bambu.cli.render

import io.worxbend.bambu.cli.AppContext
import io.worxbend.bambu.cli.Output
import io.worxbend.bambu.config.AccessCodeSource
import io.worxbend.bambu.config.ConfigLoader
import io.worxbend.bambu.config.LearnedPin
import io.worxbend.bambu.config.Profile
import io.worxbend.bambu.config.ProfileOrigin
import io.worxbend.bambu.config.ProfileWriter
import io.worxbend.bambu.core.model.PrinterModel
import io.worxbend.bambu.core.model.TrustPolicy
import io.worxbend.bambu.core.report.Redactor
import io.worxbend.tui.core.Span

/** Stored printers for people and for scripts (20-cli section 8.1). An access code is never part of a [[Profile]]. */
final private[cli] class ProfileView(ctx: AppContext):
  private val redact = ctx.globals.output.redact
  private val theme  = ctx.theme

  def listJson(profiles: Vector[Profile], current: Option[String]): ujson.Obj = ujson.Obj(
    "schemaVersion" -> 1,
    "kind"          -> "ProfileList",
    "current"       -> JsonModel.text(current),
    "items"         -> ujson.Arr.from(profiles.map(profile => ujson.Obj.from(summary(profile)))),
  )

  def showJson(profile: Profile, current: Boolean, learned: Option[LearnedPin]): ujson.Obj = ujson.Obj.from(
    Vector[(String, ujson.Value)]("schemaVersion" -> 1, "kind" -> "Profile", "current" -> current) ++
      summary(profile) ++ Vector[(String, ujson.Value)](
        "displayName" -> JsonModel.text(profile.displayName),
        "learnedPin"  -> JsonModel.text(learned.map(pin => pinned(pin.spkiSha256))),
        "followIp"    -> profile.followIp,
        "limits"      -> ujson.Obj(
          "nozzleMax" -> JsonModel.int(profile.limits.nozzleMax),
          "bedMax"    -> JsonModel.int(profile.limits.bedMax),
        ),
        "ports"       -> ujson.Obj(
          "mqtt"   -> profile.ports.mqtt,
          "ftps"   -> profile.ports.ftps,
          "camera" -> profile.ports.camera,
        ),
        "file"        -> file(profile),
      ),
  )

  private def summary(profile: Profile): Vector[(String, ujson.Value)] = Vector(
    "name"       -> profile.name,
    "model"      -> model(profile.model),
    "modelCode"  -> profile.model.code,
    "host"       -> host(profile),
    "serial"     -> (if redact then profile.serial.redacted else profile.serial.value),
    "tls"        -> ujson.Obj("mode" -> mode(profile.trust), "pin" -> JsonModel.text(pin(profile.trust))),
    "codeSource" -> profile.accessCode.label,
  )

  /** `*` and bold for the one that commands use. */
  def table(profiles: Vector[Profile], current: Option[String]): String =
    if profiles.isEmpty then "no printer is set up"
    else
      val rows   = profiles.map: profile =>
        Vector(
          profile.name,
          model(profile.model),
          host(profile),
          profile.serial.redacted,
          mode(profile.trust),
          profile.accessCode.label,
        ).map(ctx.printable)
      val header = Vector("NAME", "MODEL", "HOST", "SERIAL", "TLS", "CODE")
      val widths = (header +: rows).transpose.map(_.map(_.length).max)
      val lines  = profiles
        .zip(rows)
        .map: (profile, row) =>
          val isCurrent = current.contains(profile.name)
          val style     = if isCurrent then theme.strong(theme.text) else theme.text
          Output.line(
            ctx,
            Vector(Span(if isCurrent then "* " else "  ", theme.accent), Span(cells(row, widths), style)),
          )
      (Output.line(ctx, Vector(Span(s"  ${cells(header, widths)}", theme.muted))) +: lines).mkString("\n")

  private def cells(row: Vector[String], widths: Vector[Int]): String =
    row.zip(widths).map((cell, width) => cell.padTo(width, ' ')).mkString("  ").stripTrailing

  def card(profile: Profile, current: Boolean, learned: Option[LearnedPin], reveal: Boolean): String =
    val serial = if reveal && !redact then profile.serial.value else profile.serial.redacted
    val code   = profile.accessCode match
      case AccessCodeSource.Env(variable) => s"${ConfigLoader.Mask} from the variable $variable"
      case AccessCodeSource.Command(argv) => s"${ConfigLoader.Mask} from the command '${argv.head}'"
      case AccessCodeSource.Nowhere       => "asked for every time"
      case AccessCodeSource.Keyring       => s"${ConfigLoader.Mask} in the keyring"
      case AccessCodeSource.File          => s"${ConfigLoader.Mask} in credentials.conf"
    val limits =
      profile.limits.nozzleMax.map(max => s"nozzle $max °C") ++ profile.limits.bedMax.map(max => s"bed $max °C")
    val rows   = Vector(
      "Profile"     -> (if current then s"${profile.name} (commands use this one)" else profile.name),
      "Name"        -> profile.displayName.getOrElse(""),
      "Model"       -> s"${model(profile.model)} (${profile.model.code})",
      "Host"        -> host(profile),
      "Serial"      -> serial,
      "Access code" -> code,
      "TLS"         -> (mode(profile.trust) +: pin(profile.trust).toVector).mkString(" "),
      "Learned pin" -> learned.fold("")(pin => pinned(pin.spkiSha256)),
      "Limits"      -> limits.mkString(" · "),
      "File"        -> file(profile),
    ).filter(_._2.nonEmpty)
    val width  = rows.map(_._1.length).max + 2
    rows
      .map: (label, text) =>
        Output.line(ctx, Vector(Span(label.padTo(width, ' '), theme.muted), Span(ctx.printable(text), theme.text)))
      .mkString("\n")

  private def model(model: PrinterModel): String = model.label.stripPrefix("Bambu Lab ")

  private def host(profile: Profile): String = if redact then Redactor.HostPlaceholder else profile.host

  private def file(profile: Profile): String = profile.origin match
    case ProfileOrigin.ConfigFile => ctx.user.paths.configFile.toString
    case _                        => new ProfileWriter(ctx.user.paths).fileOf(profile.name).toString

  private def mode(trust: TrustPolicy): String = trust match
    case TrustPolicy.Ca       => "ca"
    case TrustPolicy.Pin(_)   => "pin"
    case TrustPolicy.Insecure => "insecure"

  private def pin(trust: TrustPolicy): Option[String] = trust match
    case TrustPolicy.Pin(hex) => Some(pinned(hex))
    case _                    => None

  private def pinned(hex: String): String = s"sha256:$hex"
