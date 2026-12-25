package io.worxbend.bambu.core.session

import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicInteger

/**
 * Source of `sequence_id` values: 40000 up to 65535, then 40000 again. The range stays clear of Bambu Studio's
 * 20000..29999, so a Studio running beside us does not show error dialogs for our failures.
 */
final class Sequencer(start: Int = Sequencer.First):
  require(start >= Sequencer.First && start <= Sequencer.Last, s"sequence start $start out of range")

  private val upcoming = AtomicInteger(start)

  /** The wire form is a decimal string. */
  def next(): String = upcoming.getAndUpdate(n => if n == Sequencer.Last then Sequencer.First else n + 1).toString

object Sequencer:
  val First = 40000
  val Last  = 65535

  /**
   * Where to start with a real printer. It tells every client what it answers to anybody, so two processes that both
   * start at the beginning would take each other's answers for their own.
   */
  def anywhere(): Int = ThreadLocalRandom.current.nextInt(First, Last + 1)

  /** Whether the number is one of this range: from this process, or from another one of this tool. */
  def isOurs(sequenceId: String): Boolean = sequenceId.toIntOption.exists(n => n >= First && n <= Last)
