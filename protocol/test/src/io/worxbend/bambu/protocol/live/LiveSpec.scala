package io.worxbend.bambu.protocol.live

import org.scalatest.Assertion
import org.scalatest.funsuite.AnyFunSuite

/**
 * Tests that talk to the owner's printer (10-arch section 15.3). They are cancelled unless `BAMBU_LIVE=1` is set, which
 * only the owner does, by hand; no build does.
 */
trait LiveSpec extends AnyFunSuite:

  /** Hands over the printer that the environment names. */
  final def withPrinter(test: LivePrinter => Assertion): Assertion = LivePrinter.configured(sys.env) match
    case None                 => cancel("set BAMBU_LIVE=1 to run this against a real printer")
    case Some(Left(problem))  => fail(problem)
    case Some(Right(printer)) => test(printer)
