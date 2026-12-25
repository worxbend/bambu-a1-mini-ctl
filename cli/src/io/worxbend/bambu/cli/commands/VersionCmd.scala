package io.worxbend.bambu.cli.commands

import io.worxbend.bambu.cli.BuildInfo
import io.worxbend.bambu.cli.ExitCodes
import io.worxbend.bambu.cli.dsl.Invocation
import io.worxbend.bambu.cli.dsl.PlainCommand
import io.worxbend.bambu.core.AppInfo

import java.util.Locale

import picocli.CommandLine

/** `bambu version`: what this build is made of. Its first line is also what `--version` prints. */
object VersionCmd extends PlainCommand:
  val name: String    = "version"
  val summary: String = "Version and build details"

  override val usesConfig: Boolean = false

  val run: Invocation = Invocation.exiting: ctx =>
    ctx.out.println(shortLine)
    ctx.out.println(s"glyphora ${BuildInfo.glyphora} · picocli ${CommandLine.VERSION} · $jdk")
    ctx.out.println("supports: A1 mini (N1)")
    ExitCodes.Ok

  def shortLine: String =
    val build = Seq(BuildInfo.commit, BuildInfo.buildDate).filterNot(_ == "unknown")
    val from  = if build.isEmpty then "" else build.mkString(" (", ", ", ")")
    s"${AppInfo.Binary} ${BuildInfo.version}$from · $runtime $platform"

  private def runtime: String =
    // set by GraalVM inside a native image, absent on a JVM
    if sys.props.contains("org.graalvm.nativeimage.imagecode") then "native" else "jvm"

  private def platform: String =
    val os   = sys.props.getOrElse("os.name", "unknown").toLowerCase(Locale.ROOT)
    val arch = sys.props.getOrElse("os.arch", "unknown") match
      case "x86_64"  => "amd64"
      case "aarch64" => "arm64"
      case other     => other
    s"$os-$arch"

  private def jdk: String =
    val vendor = sys.props.get("java.vendor.version").orElse(sys.props.get("java.vendor")).fold("")(v => s" ($v)")
    s"JDK ${Runtime.version().feature()}$vendor"
