package io.worxbend.bambu.core.error

import scala.concurrent.duration.*

import org.scalatest.funsuite.AnyFunSuite

final class ErrorKindSpec extends AnyFunSuite:

  /** The table of 10-arch section 9. Scripts rely on these numbers, so a change here is a breaking change. */
  private val published = Map(
    ErrorKind.Internal      -> 1,
    ErrorKind.Usage         -> 2,
    ErrorKind.Config        -> 3,
    ErrorKind.Unreachable   -> 4,
    ErrorKind.Auth          -> 5,
    ErrorKind.Rejected      -> 6,
    ErrorKind.NotConfirmed  -> 7,
    ErrorKind.JobFailed     -> 8,
    ErrorKind.DeveloperMode -> 9,
    ErrorKind.Unsupported   -> 10,
    ErrorKind.TlsTrust      -> 11,
    ErrorKind.Partial       -> 12,
    ErrorKind.Deadline      -> 124,
    ErrorKind.Interrupted   -> 130,
  )

  test("every kind has its published exit code"):
    assert(ErrorKind.values.map(k => k -> k.exitCode).toMap == published)

  test("no two kinds share an exit code, and none is success"):
    val codes = ErrorKind.values.map(_.exitCode).toVector
    assert(codes.distinct == codes)
    assert(!codes.contains(0))

  test("a refusal because Developer Mode is off is told apart from the other refusals"):
    assert(BambuError.Denied(GuardViolation.DeveloperModeOff, "pause").kind == ErrorKind.DeveloperMode)
    assert(BambuError.Denied(GuardViolation.NotHomed("XY"), "jog").kind == ErrorKind.Rejected)

  test("a command the printer never confirmed is a transport failure, not a missing confirmation by the user"):
    assert(BambuError.NotConfirmedByPrinter("stop", 5.seconds).kind == ErrorKind.Unreachable)
    assert(BambuError.ConfirmationRequired("stop").kind == ErrorKind.NotConfirmed)

  test("a phase timeout and a user-set deadline have different exit codes"):
    assert(BambuError.Timeout("connect", 5.seconds).kind == ErrorKind.Unreachable)
    assert(BambuError.DeadlineExceeded("wait", 1.minute).kind == ErrorKind.Deadline)

  test("an untrusted certificate is not reported as a wrong access code"):
    assert(BambuError.TrustRejected("unknown issuer", None).kind == ErrorKind.TlsTrust)
    assert(BambuError.AuthRejected(Channel.Mqtt).kind == ErrorKind.Auth)
