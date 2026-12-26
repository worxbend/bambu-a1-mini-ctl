package io.worxbend.bambu.core

object Results:

  /** What `use` makes of every item, or the first failure; nothing is used after it. */
  def each[A, E, B](items: Vector[A])(use: A => Either[E, B]): Either[E, Vector[B]] =
    items.foldLeft[Either[E, Vector[B]]](Right(Vector.empty)): (done, item) =>
      done.flatMap(results => use(item).map(results :+ _))
