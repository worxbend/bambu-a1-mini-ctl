package io.worxbend.bambu.core.report

import java.nio.charset.StandardCharsets.UTF_8

import scala.util.Using

/** Data files shipped inside this module. */
private[report] object Resources:

  /** A missing file means a broken build, so it is not an expected error. */
  def text(name: String): String =
    val path   = s"/io/worxbend/bambu/core/$name"
    val stream = Option(getClass.getResourceAsStream(path))
      .getOrElse(throw IllegalStateException(s"missing resource $path"))
    Using.resource(stream)(in => String(in.readAllBytes(), UTF_8))
