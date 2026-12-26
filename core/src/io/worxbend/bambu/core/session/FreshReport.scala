package io.worxbend.bambu.core.session

import io.worxbend.bambu.core.error.BambuError
import io.worxbend.bambu.core.event.PrinterEvent.StateUpdated
import io.worxbend.bambu.core.port.Result

import scala.annotation.tailrec
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration
import scala.util.Using

object FreshReport:

  /** Asks the printer for a complete report and waits until something `isEnough`. Blocking. */
  def await(session: PrinterSession, patience: FiniteDuration)(isEnough: StateUpdated => Boolean): Result[Unit] =
    // the subscription comes first: the report may be there at once
    Using.resource(session.events.subscribe()): events =>
      val until = System.nanoTime() + patience.toNanos

      @tailrec
      def heard(): Result[Unit] = events.take((until - System.nanoTime()).max(0).nanos) match
        case Some(update: StateUpdated) if isEnough(update) => Right(())
        case Some(_)                                        => heard()
        case None                                           => Left(BambuError.Timeout("the complete report", patience))

      // what a new subscriber gets is the state as it was
      val _ = events.drain(Int.MaxValue)
      session.refresh().flatMap(_ => heard())
