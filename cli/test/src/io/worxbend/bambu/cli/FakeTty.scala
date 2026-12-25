package io.worxbend.bambu.cli

import io.worxbend.bambu.core.model.Secret

import java.util.concurrent.atomic.AtomicReference

/** Types `answers`, one line each, and remembers the screen. */
final class FakeTty(answers: String*) extends Tty:
  private val left   = AtomicReference(answers.toVector)
  private val shown  = AtomicReference("")
  val closed         = AtomicReference(false)
  def screen: String = shown.get
  def unread: Int    = left.get.size

  def write(text: String): Unit              =
    val _ = shown.updateAndGet(_ + text)
  def readLine(): Option[String]             =
    val line = left.getAndUpdate(_.drop(1)).headOption
    line.foreach(text => write(s"$text\n"))
    line
  def secret(prompt: String): Option[Secret] =
    write(s"$prompt\n")
    left.getAndUpdate(_.drop(1)).headOption.map(Secret.of)
  def close(): Unit                          = closed.set(true)
