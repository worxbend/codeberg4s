package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.{JsonPath, ValidationError}

import scala.annotation.tailrec

/** Applies a conversion that can fail to every element of an array, stopping at the first element that fails.
  *
  * Four places in this module wanted exactly this and each had grown its own copy: [[JsonDecoder.arrayOf]] and
  * [[JsonDecoder.all]] for `JSON → DTO`, and a `wire` helper per endpoint group for `DTO → domain`. The copies agreed
  * on the contract, which is the only reason they were survivable; they are here once so they cannot start disagreeing.
  *
  * '''One bad element fails the whole array.''' A listing that silently dropped a malformed element would under-report,
  * and a caller cannot tell an under-report from a short page.
  *
  * Two shapes are offered, because callers arrive from two directions. [[JsonDecoder.arrayOf]] thinks in positions
  * ([[JsonDecoder.all]] discards the position); every `DTO → domain` conversion instead has to name a
  * [[com.worxbend.codeberg4s.JsonPath]], so that rule 5 of [[WireConventions]] can report `$[7].sha` rather than `$`.
  * The path-shaped overload turns the position into that path segment, which is the whole of what the per-group helpers
  * used to do.
  */
private[codeberg4s] object ArrayElements:

  private[codeberg4s] val EmptyResult: Either[DecodeFailure, Vector[Nothing]] = Right(Vector.empty)

  /** Converts every element in order, answering the '''first''' failure or all of the converted values.
    *
    * Written as a loop over a `Vector.newBuilder` rather than as a fold over `Either`, because the fold cost one tuple,
    * one `Either` and one whole-vector copy per element and kept walking the rest of the array after it already knew
    * the answer. The builder is local and never escapes, so the mutation is not observable.
    *
    * @param values
    *   the elements, in the order the server sent them
    * @param one
    *   converts a single element, given the element and its zero-based position
    */
  def convert[D, A](values: Vector[D])(one: (D, Int) => Either[DecodeFailure, A]): Either[DecodeFailure, Vector[A]] =
    collectLoop(values)((value, index) => one(value, index))((failure, _) => failure)

  /** Converts every element in order, giving each one its own path inside the response document.
    *
    * The same first-failure-wins contract as the overload above; the only addition is the index segment, so a failure
    * inside the third element of a `labels` array reads `$.labels[2].name`.
    *
    * @param at
    *   the path of the '''array''' itself — [[com.worxbend.codeberg4s.JsonPath.Root]] for a response body that is an
    *   array, the field's path for an array nested in an object
    * @param values
    *   the decoded elements, in the order the server sent them
    * @param one
    *   converts a single element; invoked with [[com.worxbend.codeberg4s.JsonPath.Root]] on the happy path, and any
    *   `Left` failure path is rebased onto `at.index(position)`
    */
  def convert[D, A](at: JsonPath, values: Vector[D])(
      one: (D, JsonPath) => Either[DecodeFailure, A]
  ): Either[DecodeFailure, Vector[A]] =
    collectLoop(values)((value, _) => one(value, JsonPath.Root))((failure, position) =>
      failure.copy(path = at.index(position).rebase(failure.path))
    )

  /** Validates every element through a domain smart constructor, reporting any rejection at that element's path. */
  def validate[D, A](at: JsonPath, values: Vector[D])(
      construct: D => Either[ValidationError, A]
  ): Either[DecodeFailure, Vector[A]] =
    collectLoop(values)((value, _) => construct(value))((error, position) =>
      DecodeFailure(at.index(position), error.message)
    )

  private inline def collectLoop[D, A, E](values: Vector[D])(
      inline step: (D, Int) => Either[E, A]
  )(inline onFailure: (E, Int) => DecodeFailure): Either[DecodeFailure, Vector[A]] =
    if values.isEmpty then EmptyResult
    else
      val converted = Vector.newBuilder[A]
      converted.sizeHint(values.size)

      @tailrec
      def loop(index: Int): Either[DecodeFailure, Vector[A]] =
        if index < values.size then
          step(values(index), index) match
            case Left(error)    => Left(onFailure(error, index))
            case Right(element) =>
              converted.addOne(element)
              loop(index + 1)
        else Right(converted.result())

      loop(0)
