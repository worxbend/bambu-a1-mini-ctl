package io.worxbend.bambu.cli

import io.worxbend.bambu.core.model.Secret

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.lang.ProcessBuilder.Redirect
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

import scala.annotation.tailrec
import scala.util.Try

/**
 * The person at the terminal, whatever standard input and output are connected to: questions go here and answers come
 * from here, so that a pipe holds data and nothing else (20-cli section 3.3). [[AppContext.withTty]] opens it.
 */
trait Tty extends AutoCloseable:
  def write(text: String): Unit

  /** The next line, without its end. `None` when there is none: Ctrl+D, or the terminal is gone. */
  def readLine(): Option[String]

  /** Asks for something that must not show on the screen. `None` also when the terminal cannot hide it. */
  def secret(prompt: String): Option[Secret]

object Tty:

  /** The terminal that controls the process, if there is one. */
  def open(): Option[Tty] =
    try
      val input = FileInputStream(Device)
      try Some(Terminal(input, FileOutputStream(Device)))
      catch
        case error: IOException =>
          input.close()
          throw error
    catch case _: IOException => None

  /** Whether standard error is a terminal. Neither the JDK nor Glyphora tells; `test` is part of every Unix. */
  def isStandardError: Boolean = Try:
    val process = ProcessBuilder("test", "-t", "2")
      .redirectError(Redirect.INHERIT)
      .start()
    process.waitFor(2, TimeUnit.SECONDS) && process.exitValue == 0
  .getOrElse(false)

  private val Device = File("/dev/tty")

  final private class Terminal(input: FileInputStream, output: FileOutputStream) extends Tty:

    /** The settings to go back to, while the echo is off. */
    private val saved  = AtomicReference(Option.empty[String])
    private val echo   = Object()
    private val closed = CompletableFuture[Option[String]]()

    def write(text: String): Unit =
      output.write(text.getBytes(UTF_8))
      output.flush()

    /** A read from a terminal cannot be interrupted, so it has a thread of its own, which `close` leaves behind. */
    def readLine(): Option[String] =
      val line = CompletableFuture[Option[String]]()
      val _    = Thread
        .ofPlatform()
        .daemon()
        .name("bambu-tty")
        .start: () =>
          val _ = line.complete(Try(nextLine(ByteArrayOutputStream())).toOption.flatten)
      line.applyToEither(closed, identity).join()

    @tailrec private def nextLine(bytes: ByteArrayOutputStream): Option[String] = input.read() match
      case -1 if bytes.size == 0 => None
      case -1 | '\n'             => Some(bytes.toString(UTF_8))
      case byte                  =>
        bytes.write(byte)
        nextLine(bytes)

    def secret(prompt: String): Option[Secret] =
      try
        if !isSilenced() then None
        else
          write(prompt)
          val answer = readLine()
          // the Enter key was not echoed, either
          write("\n")
          answer.map(Secret.of)
      finally restore()

    /** `close` may come from another thread at any moment, and must not restore what is about to be switched off. */
    private def isSilenced(): Boolean = echo.synchronized:
      !closed.isDone && stty("-g").exists: settings =>
        saved.set(Some(settings))
        stty("-echo").isDefined

    private def restore(): Unit = echo.synchronized(saved.getAndSet(None).foreach(stty(_)))

    /** What `stty` prints, `None` when it fails. It works on its standard input. */
    private def stty(argument: String): Option[String] = Try:
      val process = ProcessBuilder("stty", argument)
        .redirectInput(Device)
        .redirectError(Redirect.DISCARD)
        .start()
      val printed = String(process.getInputStream.readAllBytes(), UTF_8).trim
      Option.when(process.waitFor(2, TimeUnit.SECONDS) && process.exitValue == 0)(printed)
    .toOption.flatten

    def close(): Unit =
      val isFirst = closed.complete(None)
      restore()
      if isFirst then output.close()
