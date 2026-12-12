package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.{JsonPath, ValidationError}

import munit.FunSuite

import scala.concurrent.duration.DurationLong

import java.time.Instant

/** The path-reporting contract of the [[Wire]] helpers.
  *
  * The mistake these tests pin down is the one a hand-written conversion makes silently: converting a nested DTO at the
  * '''enclosing''' path, so a failure inside a repository's owner is reported as `$.login` and a reader goes looking
  * for a top-level field that does not exist.
  */
final class WireSuite extends FunSuite:

  /** A nested DTO stand-in whose conversion always fails, at whatever path it is handed. */
  private final case class FailingDto(field: String):

    def toDomainAt(at: JsonPath): Either[DecodeFailure, Nothing] =
      Wire.required(at, field, None)

  /** A nested DTO stand-in whose conversion always succeeds, recording the path it was handed. */
  private final case class SucceedingDto(value: String):

    def toDomainAt(at: JsonPath): Either[DecodeFailure, (String, JsonPath)] =
      Right((value, at))

  private val at: JsonPath = JsonPath.Root

  private val MaxWireSeconds: Long = Long.MaxValue / 1_000_000_000L

  test("required names every wire shape JsonFields folds into absence, not only a missing key"):
    // From here the three are indistinguishable, and a message that said only
    // "missing" sent a reader looking for a key that was in the payload the
    // whole time, holding a value of the wrong kind.
    val result = Wire.required(at, "id", Option.empty[Long])

    assertEquals(result.left.map(_.path.render), Left("$.id"))
    assertEquals(
      result.left.map(_.message),
      Left("required field 'id' is missing, null, or not of the expected JSON kind")
    )

  test("required hands a present value back untouched"):
    assertEquals(Wire.required(at, "id", Some(7L)), Right(7L))

  test("requiredNested reports an absent field at that field's path"):
    val result = Wire.requiredNested(at, "owner", None)((dto: FailingDto, path) => dto.toDomainAt(path))
    assertEquals(result.left.map(_.path.render), Left("$.owner"))

  test("requiredNested reports a nested failure at the nested path, not the enclosing one"):
    val result = Wire.requiredNested(at, "owner", Some(FailingDto("login")))(_.toDomainAt(_))
    assertEquals(result.left.map(_.path.render), Left("$.owner.login"))

  test("nested reports a nested failure at the nested path too"):
    val result = Wire.nested(at, "owner", Some(FailingDto("login")))(_.toDomainAt(_))
    assertEquals(result.left.map(_.path.render), Left("$.owner.login"))

  test("nested keeps absence rather than failing"):
    val result = Wire.nested(at, "owner", Option.empty[FailingDto])(_.toDomainAt(_))
    assertEquals(result, Right(None))

  test("nested and requiredNested convert present DTOs at the nested field path"):
    val nestedPath = at.field("owner")
    assertEquals(
      Wire.nested(at, "owner", Some(SucceedingDto("alice")))(_.toDomainAt(_)),
      Right(Some(("alice", nestedPath))),
    )
    assertEquals(
      Wire.requiredNested(at, "owner", Some(SucceedingDto("alice")))(_.toDomainAt(_)),
      Right(("alice", nestedPath)),
    )

  test("validated and optional share ValidationError mapping through validateAt"):
    val nonBlank: String => Either[ValidationError, String] = raw =>
      val trimmed = raw.trim
      if trimmed.isEmpty then Left(ValidationError("name", "must not be blank")) else Right(trimmed)

    assertEquals(Wire.validateAt(at.field("name"), " ok ")(nonBlank), Right("ok"))
    assertEquals(
      Wire.validateAt(at.field("name"), "   ")(nonBlank),
      Left(DecodeFailure(at.field("name"), "must not be blank")),
    )
    assertEquals(Wire.validated(at, "name", Some(" ok "))(nonBlank), Right("ok"))
    assertEquals(
      Wire.validated(at, "name", Some("   "))(nonBlank),
      Left(DecodeFailure(at.field("name"), "must not be blank")),
    )
    assertEquals(
      Wire.validated(at, "name", Option.empty[String])(nonBlank),
      Left(DecodeFailure(at.field("name"), "required field 'name' is missing, null, or not of the expected JSON kind")),
    )
    assertEquals(Wire.optional(at, "name", Option.empty[String])(nonBlank), Right(None))
    assertEquals(Wire.optional(at, "name", Some(" ok "))(nonBlank), Right(Some("ok")))
    assertEquals(
      Wire.optional(at, "name", Some("   "))(nonBlank),
      Left(DecodeFailure(at.field("name"), "must not be blank")),
    )
    val nestedAt = at.field("owner")
    assertEquals(
      Wire.validated(nestedAt, "login", Some("   "))(nonBlank).left.map(_.path.render),
      Left("$.owner.login"),
    )
    assertEquals(
      Wire.optional(nestedAt, "login", Some("   "))(nonBlank).left.map(_.path.render),
      Left("$.owner.login"),
    )

  test("seconds accepts representable FiniteDuration bounds and rejects overflow without echoing raw values"):
    assertEquals(Wire.seconds(at, "ttl", 0L), Right(0.seconds))
    assertEquals(Wire.seconds(at, "ttl", MaxWireSeconds), Right(MaxWireSeconds.seconds))
    assertEquals(Wire.seconds(at, "ttl", -MaxWireSeconds), Right((-MaxWireSeconds).seconds))

    Vector(MaxWireSeconds + 1L, -MaxWireSeconds - 1L, Long.MinValue, Long.MaxValue).foreach: invalid =>
      Wire.seconds(at, "ttl", invalid) match
        case Left(failure) =>
          assertEquals(failure.path, at.field("ttl"))
          assertEquals(failure.message, "ttl is outside the representable duration range")
          assert(!failure.message.contains(invalid.toString), failure.message)
        case Right(value)  => fail(s"expected overflow failure for $invalid, got $value")

  test("epochSecond accepts Instant bounds and rejects out-of-range values without echoing raw values"):
    val minEpoch = Instant.MIN.getEpochSecond
    val maxEpoch = Instant.MAX.getEpochSecond

    assertEquals(Wire.epochSecond(at, "at", 0L), Right(Instant.EPOCH))
    assertEquals(Wire.epochSecond(at, "at", minEpoch), Right(Instant.ofEpochSecond(minEpoch)))
    assertEquals(Wire.epochSecond(at, "at", maxEpoch), Right(Instant.ofEpochSecond(maxEpoch)))

    Vector(minEpoch - 1L, maxEpoch + 1L, Long.MinValue, Long.MaxValue).foreach: invalid =>
      Wire.epochSecond(at, "at", invalid) match
        case Left(failure) =>
          assertEquals(failure.path, at.field("at"))
          assertEquals(failure.message, "at is outside the representable instant range")
          assert(!failure.message.contains(invalid.toString), failure.message)
        case Right(value)  => fail(s"expected range failure for $invalid, got $value")

  test("ArrayElements.validate reports the first invalid element at its indexed path"):
    val nonBlank: String => Either[ValidationError, String] = raw =>
      val trimmed = raw.trim
      if trimmed.isEmpty then Left(ValidationError("item", "must not be blank")) else Right(trimmed)

    assertEquals(
      ArrayElements.validate(at.field("items"), Vector(" one ", " two "))(nonBlank),
      Right(Vector("one", "two")),
    )
    assertEquals(
      ArrayElements.validate(at.field("items"), Vector("one", "   ", "three"))(nonBlank),
      Left(DecodeFailure(at.field("items").index(1), "must not be blank")),
    )
