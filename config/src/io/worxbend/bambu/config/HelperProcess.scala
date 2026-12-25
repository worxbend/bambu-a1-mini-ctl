package io.worxbend.bambu.config

import io.worxbend.bambu.config.EnvNames.nonEmpty
import io.worxbend.bambu.core.model.Secret

import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.lang.ProcessBuilder.Redirect
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit.NANOSECONDS
import java.util.concurrent.TimeoutException

import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

/**
 * Runs the programs that hand over an access code. What they print on stdout is a `Secret` from the start and never
 * part of a message; what they are given goes through stdin, because arguments are visible to every user of the machine.
 */
private[config] object HelperProcess:

  /** `line` is the first line of stdout, `complaint` the first one of stderr if it was asked for. */
  final case class Finished(status: Int, line: Secret, complaint: String)

  private val LongestLine = 4096

  /** `Left` says in words why there is no exit status. */
  def run(
      argv: Vector[String],
      env: Map[String, String],
      timeout: FiniteDuration,
      stdin: Option[Secret] = None,
      keepStderr: Boolean = false,
  ): Either[String, Finished] =
    val program = argv.head
    locate(program, env)
      .toRight(s"$program is not installed or not on PATH")
      .flatMap: path =>
        // `ProcessBuilder` would search the PATH of this process, not the one in `env`.
        val builder = ProcessBuilder((path.toString +: argv.tail).asJava)
        builder.environment.clear()
        builder.environment.putAll((env - EnvNames.AccessCode).asJava)
        if stdin.isEmpty then builder.redirectInput(Redirect.from(File("/dev/null"))): Unit
        if !keepStderr then builder.redirectError(Redirect.DISCARD): Unit
        try finish(program, builder.start(), timeout, stdin)
        catch case _: IOException => Left(s"$program cannot be started")

  private def finish(
      program: String,
      process: Process,
      timeout: FiniteDuration,
      stdin: Option[Secret],
  ): Either[String, Finished] =
    val deadline  = System.nanoTime() + timeout.toNanos
    def remaining = math.max(0L, deadline - System.nanoTime())
    def timedOut  = Left(s"$program timed out after ${timeout.toCoarsest}")
    try
      val line      = firstLine(process.getInputStream)
      val complaint = firstLine(process.getErrorStream)
      stdin.foreach(send(process.getOutputStream, _))
      if !process.waitFor(remaining, NANOSECONDS) then timedOut
      else
        // A background child of the helper may keep the pipe open after the helper itself is gone.
        try
          val text = line.get(remaining, NANOSECONDS)
          Right(Finished(process.exitValue, Secret.of(text), complaint.get(remaining, NANOSECONDS)))
        catch case _: TimeoutException => timedOut
    finally
      if process.isAlive then
        process.descendants.forEach(child => child.destroyForcibly(): Unit)
        process.destroyForcibly(): Unit

  private def send(to: OutputStream, secret: Secret): Unit =
    // A helper that fails before it reads closes the pipe; its exit status tells more than this exception.
    try
      try to.write(secret.reveal.getBytes(UTF_8))
      finally to.close()
    catch case _: IOException => ()

  private def firstLine(from: InputStream): CompletableFuture[String] =
    val result         = CompletableFuture[String]()
    val read: Runnable = () =>
      val in = BufferedInputStream(from)
      try
        val bytes = Iterator.continually(in.read()).takeWhile(b => b != -1 && b != '\n').take(LongestLine)
        result.complete(String(bytes.map(_.toByte).toArray, UTF_8)): Unit
        // Keeps a talkative helper from blocking on a full pipe.
        in.transferTo(OutputStream.nullOutputStream()): Unit
      catch case _: IOException => result.complete(""): Unit
    Thread.ofVirtual().start(read): Unit
    result

  private def locate(program: String, env: Map[String, String]): Option[Path] =
    val candidates =
      if program.contains('/') then Vector(Path.of(program))
      else
        env
          .nonEmpty(EnvNames.Path)
          .toVector
          .flatMap(_.split(File.pathSeparatorChar))
          .filter(_.nonEmpty)
          .map(Path.of(_, program))
    candidates.find(file => Files.isRegularFile(file) && Files.isExecutable(file)).map(_.toAbsolutePath)
