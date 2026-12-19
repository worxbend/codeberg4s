package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.core.DecodeFailure

import scala.annotation.tailrec

/** Decoder-boundary checks for selected DTO fields, not a global JSON schema or a stricter JsonFields view. Whole
  * missing/null/wrong-kind containers remain lenient; actual array members cannot silently disappear.
  */
private[codeberg4s] object NestedMembers:

  type Check = (JsonFields, JsonPath) => Either[DecodeFailure, Unit]

  private val RightUnit: Either[DecodeFailure, Unit] = Right(())

  /** Checks two object-array fields in order without varargs allocation. */
  def objectArrays(fields: JsonFields, at: JsonPath, first: String, second: String): Either[DecodeFailure, Unit] =
    kindArray2(fields, at, first, second, "an object", isObject)

  /** Checks three object-array fields in order without varargs allocation. */
  def objectArrays(
      fields: JsonFields,
      at: JsonPath,
      first: String,
      second: String,
      third: String,
  ): Either[DecodeFailure, Unit] =
    kindArray3(fields, at, first, second, third, "an object", isObject)

  /** Checks object-array fields in declaration order and stops at the first malformed member. */
  def objectArrays(fields: JsonFields, at: JsonPath, names: String*): Either[DecodeFailure, Unit] =
    kindArrays(fields, at, names, "an object", isObject)

  /** Checks two string-array fields in order without varargs allocation. */
  def stringArrays(fields: JsonFields, at: JsonPath, first: String, second: String): Either[DecodeFailure, Unit] =
    kindArray2(fields, at, first, second, "a string", isString)

  /** Checks three string-array fields in order without varargs allocation. */
  def stringArrays(
      fields: JsonFields,
      at: JsonPath,
      first: String,
      second: String,
      third: String,
  ): Either[DecodeFailure, Unit] =
    kindArray3(fields, at, first, second, third, "a string", isString)

  /** Checks string-array fields in declaration order and stops at the first malformed member. */
  def stringArrays(fields: JsonFields, at: JsonPath, names: String*): Either[DecodeFailure, Unit] =
    kindArrays(fields, at, names, "a string", isString)

  private def kindArray2(
      fields: JsonFields,
      at: JsonPath,
      first: String,
      second: String,
      expected: String,
      accepts: JsonValue => Boolean,
  ): Either[DecodeFailure, Unit] =
    kindArray(fields, at, first, expected, accepts) match
      case Right(_) => kindArray(fields, at, second, expected, accepts)
      case left     => left

  private def kindArray3(
      fields: JsonFields,
      at: JsonPath,
      first: String,
      second: String,
      third: String,
      expected: String,
      accepts: JsonValue => Boolean,
  ): Either[DecodeFailure, Unit] =
    kindArray2(fields, at, first, second, expected, accepts) match
      case Right(_) => kindArray(fields, at, third, expected, accepts)
      case left     => left

  private def kindArrays(
      fields: JsonFields,
      at: JsonPath,
      names: Seq[String],
      expected: String,
      accepts: JsonValue => Boolean,
  ): Either[DecodeFailure, Unit] =
    @tailrec def loop(index: Int): Either[DecodeFailure, Unit] =
      if index >= names.size then RightUnit
      else
        kindArray(fields, at, names(index), expected, accepts) match
          case Left(failure) => Left(failure)
          case Right(_)      => loop(index + 1)
    loop(0)

  private val isObject: JsonValue => Boolean =
    case _: JsonValue.Obj => true
    case _                => false

  private val isObjectOrNull: JsonValue => Boolean =
    case JsonValue.Null | _: JsonValue.Obj => true
    case _ => false

  private val isString: JsonValue => Boolean =
    case _: JsonValue.Str => true
    case _                => false

  def objectArray(fields: JsonFields, at: JsonPath, name: String): Either[DecodeFailure, Unit] =
    kindArray(fields, at, name, "an object", isObject)

  /** For arrays where the server writes `null` for an entry that does not exist. */
  def nullableObjectArray(fields: JsonFields, at: JsonPath, name: String): Either[DecodeFailure, Unit] =
    kindArray(fields, at, name, "an object or null", isObjectOrNull)

  def objects(fields: JsonFields, at: JsonPath, name: String)(child: Check): Either[DecodeFailure, Unit] =
    checkObjects(fields.values(name), at, name, child, 0)

  @tailrec
  private def checkObjects(
      values: Vector[JsonValue],
      at: JsonPath,
      name: String,
      child: Check,
      index: Int,
  ): Either[DecodeFailure, Unit] =
    if index >= values.size then RightUnit
    else
      values(index) match
        case obj: JsonValue.Obj =>
          child(obj.cachedFields, JsonPath.Root) match
            case Right(_)      => checkObjects(values, at, name, child, index + 1)
            case Left(failure) => Left(failure.copy(path = at.field(name).index(index).rebase(failure.path)))
        case other              =>
          mismatch(at, name, index, "an object", other)

  def nested(fields: JsonFields, at: JsonPath, name: String)(child: Check): Either[DecodeFailure, Unit] =
    fields.nested(name) match
      case Some(nestedFields) =>
        child(nestedFields, JsonPath.Root) match
          case Right(_)      => RightUnit
          case Left(failure) => Left(failure.copy(path = at.field(name).rebase(failure.path)))
      case None               => RightUnit

  def strings(fields: JsonFields, at: JsonPath, name: String): Either[DecodeFailure, Unit] =
    kindArray(fields, at, name, "a string", isString)

  /** The same kind rule applies to every actual member, but never to an absent or wrong-kind container. */
  private def kindArray(
      fields: JsonFields,
      at: JsonPath,
      name: String,
      expected: String,
      accepts: JsonValue => Boolean,
  ): Either[DecodeFailure, Unit] =
    checkKind(fields.values(name), at, name, expected, accepts, 0)

  @tailrec
  private def checkKind(
      values: Vector[JsonValue],
      at: JsonPath,
      name: String,
      expected: String,
      accepts: JsonValue => Boolean,
      index: Int,
  ): Either[DecodeFailure, Unit] =
    if index >= values.size then RightUnit
    else
      val value = values(index)
      if accepts(value) then checkKind(values, at, name, expected, accepts, index + 1)
      else mismatch(at, name, index, expected, value)

  private def mismatch(
      at: JsonPath,
      name: String,
      index: Int,
      expected: String,
      found: JsonValue,
  ): Either[DecodeFailure, Unit] =
    Left(DecodeFailure(at.field(name).index(index), s"expected $expected but found ${found.kind}"))
