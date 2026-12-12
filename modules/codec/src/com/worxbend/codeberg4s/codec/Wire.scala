package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.{JsonPath, ValidationError}

import scala.concurrent.duration.{DurationLong, FiniteDuration}

import java.time.Instant

/** The `wire → domain` half of a DTO conversion.
  *
  * Rule 2 of [[WireConventions]] makes every DTO field optional, so every `toDomain` has the same shape: name the
  * handful of fields the domain genuinely cannot do without, and report the first one that is missing. These helpers
  * are that report, so the wording and the path construction are identical across models instead of being re-invented
  * per DTO.
  *
  * A path passed here is the path of the '''enclosing model''' inside the response document — `JsonPath.Root` for a
  * top-level object, `JsonPath.Root.index(2).field("owner")` for the owner of the third element of a list. Every DTO
  * whose conversion can fail (every [[WireModel]]) exposes a `toDomainAt` taking that path precisely so a nested
  * failure points at the right place.
  */
object Wire:

  private val RightNone: Either[DecodeFailure, Option[Nothing]] = Right(None)

  private def missing(at: JsonPath, field: String): Left[DecodeFailure, Nothing] =
    Left(DecodeFailure(at.field(field), s"required field '$field' is missing, null, or not of the expected JSON kind"))

  private def invalid(at: JsonPath, field: String, error: ValidationError): Left[DecodeFailure, Nothing] =
    Left(DecodeFailure(at.field(field), error.message))

  /** Demands a field the domain cannot represent without.
    *
    * The message names all three wire shapes [[JsonFields]] folds into one `None` — absent, `null`, and present with a
    * value of the wrong JSON kind — because from here they are indistinguishable, and an earlier wording that said only
    * "missing" sent a reader of the log looking for a key that was in the payload the whole time, holding a string
    * where a number was wanted.
    *
    * @param at
    *   the path of the model being converted
    * @param field
    *   the '''wire''' (snake_case) field name, so the message matches what a reader sees in the payload
    * @return
    *   the value, or a failure at `at.field(field)`
    */
  def required[A](at: JsonPath, field: String, value: Option[A]): Either[DecodeFailure, A] =
    value match
      case Some(present) => Right(present)
      case None          => missing(at, field)

  /** Validates `present` at `path`, mapping any [[ValidationError]] to a [[DecodeFailure]] at that path. */
  private[codeberg4s] def validateAt[A, B](path: JsonPath, present: A)(
      construct: A => Either[ValidationError, B]
  ): Either[DecodeFailure, B] =
    construct(present) match
      case Right(built) => Right(built)
      case Left(error)  => Left(DecodeFailure(path, error.message))

  /** Demands a field and puts it through a domain smart constructor in one step.
    *
    * A value the constructor rejects is reported at the same path as a missing one, because a caller reacts to both the
    * same way: the payload cannot be turned into the model. The [[com.worxbend.codeberg4s.ValidationError]]'s own
    * message is preserved so the reason survives.
    */
  def validated[A, B](at: JsonPath, field: String, value: Option[A])(
      construct: A => Either[ValidationError, B]
  ): Either[DecodeFailure, B] =
    value match
      case None          => missing(at, field)
      case Some(present) =>
        construct(present) match
          case Right(built) => Right(built)
          case Left(error)  => invalid(at, field, error)

  /** Runs an optional field through a smart constructor, keeping absence and rejecting a bad value.
    *
    * The third combination [[required]] and [[validated]] leave open, and the one a field that is '''legitimately
    * absent''' needs: a pull request's `merge_commit_sha` is missing after a fast-forward merge, and a review's
    * `commit_id` pins no commit until the review is submitted. Absence there is information. A value that is present
    * but that the constructor rejects is not — it means the payload is not what it claims to be — so it fails rather
    * than quietly becoming `None`.
    *
    * @param at
    *   the path of the model being converted
    * @param field
    *   the '''wire''' (snake_case) field name, so the message matches what a reader sees in the payload
    * @return
    *   `None` when the field was absent, the constructed value when it was present and valid, and a failure at
    *   `at.field(field)` when it was present and rejected
    */
  def optional[A, B](at: JsonPath, field: String, value: Option[A])(
      construct: A => Either[ValidationError, B]
  ): Either[DecodeFailure, Option[B]] =
    value match
      case None          => RightNone
      case Some(present) =>
        construct(present) match
          case Right(built) => Right(Some(built))
          case Left(error)  => invalid(at, field, error)

  private def convertField[A, B](
      at: JsonPath,
      field: String,
      value: A,
      convert: (A, JsonPath) => Either[DecodeFailure, B],
  ): Either[DecodeFailure, B] =
    convert(value, at.field(field))

  private def wrapSome[A](result: Either[DecodeFailure, A]): Either[DecodeFailure, Option[A]] =
    result match
      case Right(built)  => Right(Some(built))
      case Left(failure) => Left(failure)

  /** Converts an optional nested DTO, rooting its own failures at the field it was read from.
    *
    * Rule 2 makes a nested model optional too, so `owner`, `milestone` and `repository` all arrive as an `Option[…Dto]`
    * whose conversion is itself fallible. Absence stays absence; a DTO that is present is converted at
    * `at.field(field)` so a failure inside it reads `$.milestone.title` rather than `$.title`.
    *
    * `convert` is the nested DTO's own `toDomainAt`, normally `_.toDomainAt(_)` from [[WireModel]]; taking a function
    * also accepts a DTO that does not extend [[WireModel]].
    *
    * @param at
    *   the path of the '''enclosing''' model being converted
    * @param field
    *   the '''wire''' (snake_case) field name the nested model was read from
    * @return
    *   `None` when the field was absent, otherwise the converted model or the nested failure
    */
  def nested[A, B](at: JsonPath, field: String, dto: Option[A])(
      convert: (A, JsonPath) => Either[DecodeFailure, B]
  ): Either[DecodeFailure, Option[B]] =
    dto match
      case None        => RightNone
      case Some(value) => wrapSome(convertField(at, field, value, convert))

  /** Converts a nested DTO the domain cannot do without, rooting its own failures at the field it was read from.
    *
    * The non-optional counterpart of [[nested]]: the field must be present, and the DTO it holds is converted at
    * `at.field(field)`, so a failure inside a repository's owner reads `$.owner.login` rather than `$.login`. Written
    * out longhand — `required` followed by `toDomainAt(at.field(field))` — the field name has to be repeated, and
    * passing `at` instead of `at.field(field)` misreports the path with nothing to catch it.
    *
    * @param at
    *   the path of the '''enclosing''' model being converted
    * @param field
    *   the '''wire''' (snake_case) field name the nested model was read from
    * @return
    *   the converted model, a failure at `at.field(field)` when the field is absent, or the nested failure
    */
  def requiredNested[A, B](at: JsonPath, field: String, dto: Option[A])(
      convert: (A, JsonPath) => Either[DecodeFailure, B]
  ): Either[DecodeFailure, B] =
    dto match
      case None        => missing(at, field)
      case Some(value) => convertField(at, field, value, convert)

  /** Converts an optional nested [[WireModel]], deferring `at.field(field)` concatenation to failure paths. */
  private[codeberg4s] def nestedModel[A](
      at: JsonPath,
      field: String,
      dto: Option[WireModel[A]],
  ): Either[DecodeFailure, Option[A]] =
    dto match
      case None        => RightNone
      case Some(value) => wrapSome(rebaseField(at, field)(value.toDomainAt(JsonPath.Root)))

  /** Rebases a failure path onto `at.field(field)` without allocating on `Right`. */
  private[codeberg4s] def rebaseField[A](
      at: JsonPath,
      field: String,
  )(result: Either[DecodeFailure, A]): Either[DecodeFailure, A] =
    result match
      case right @ Right(_) => right
      case Left(failure)    => Left(failure.copy(path = at.field(field).rebase(failure.path)))

  /** Converts a required nested [[WireModel]], deferring `at.field(field)` concatenation to failure paths. */
  private[codeberg4s] def requiredNestedModel[A](
      at: JsonPath,
      field: String,
      dto: Option[WireModel[A]],
  ): Either[DecodeFailure, A] =
    dto match
      case None        => missing(at, field)
      case Some(value) => rebaseField(at, field)(value.toDomainAt(JsonPath.Root))

  /** The largest whole-second count a [[scala.concurrent.duration.FiniteDuration]] can hold, since it stores nanos. */
  private val MaxSeconds: Long = Long.MaxValue / 1_000_000_000L

  /** Turns a wire count of seconds into a duration, failing instead of throwing when it cannot be represented.
    *
    * `FiniteDuration` stores nanoseconds in a `Long` and throws past roughly 292 years either way. Rule 5 of
    * [[WireConventions]] says `toDomain` never throws, so the range is checked here and an unrepresentable count is a
    * failure at `at.field(field)`. Both bounds are compared explicitly: `math.abs(Long.MinValue)` is still negative.
    *
    * @param at
    *   the path of the model being converted
    * @param field
    *   the '''wire''' (snake_case) field name the count was read from
    * @return
    *   the duration, or a failure at `at.field(field)` that does not echo the raw value
    */
  private[codeberg4s] def seconds(at: JsonPath, field: String, value: Long): Either[DecodeFailure, FiniteDuration] =
    if value >= -MaxSeconds && value <= MaxSeconds then Right(value.seconds)
    else Left(DecodeFailure(at.field(field), s"$field is outside the representable duration range"))

  /** Turns a wire count of epoch seconds into an instant, failing instead of throwing when it cannot be represented.
    *
    * `Instant.ofEpochSecond` throws outside `[Instant.MIN, Instant.MAX]`; rule 5 of [[WireConventions]] says `toDomain`
    * never throws, so the range is checked here.
    *
    * @param at
    *   the path of the model being converted
    * @param field
    *   the '''wire''' (snake_case) field name the count was read from
    * @return
    *   the instant, or a failure at `at.field(field)` that does not echo the raw value
    */
  private[codeberg4s] def epochSecond(at: JsonPath, field: String, value: Long): Either[DecodeFailure, Instant] =
    if value >= Instant.MIN.getEpochSecond && value <= Instant.MAX.getEpochSecond then Right(Instant.ofEpochSecond(value))
    else Left(DecodeFailure(at.field(field), s"$field is outside the representable instant range"))
