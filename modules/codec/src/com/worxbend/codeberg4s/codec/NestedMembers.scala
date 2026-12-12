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

  /** Checks object-array fields in declaration order and stops at the first malformed member. */
  def objectArrays(fields: JsonFields, at: JsonPath, names: String*): Either[DecodeFailure, Unit] =
    forEachField(names)(objectArray(fields, at, _))

  /** Checks string-array fields in declaration order and stops at the first malformed member. */
  def stringArrays(fields: JsonFields, at: JsonPath, names: String*): Either[DecodeFailure, Unit] =
    forEachField(names)(strings(fields, at, _))

  private def forEachField(
      names: Seq[String]
  )(check: String => Either[DecodeFailure, Unit]): Either[DecodeFailure, Unit] =
    @tailrec def loop(index: Int): Either[DecodeFailure, Unit] =
      if index >= names.size then RightUnit
      else
        check(names(index)) match
          case Left(failure) => Left(failure)
          case Right(_)      => loop(index + 1)
    loop(0)

  private val isObject: JsonValue => Boolean =
    case _: JsonValue.Obj => true
    case _                => false

  private val isObjectOrNull: JsonValue => Boolean =
    case JsonValue.Null | JsonValue.Obj(_) => true
    case _ => false

  private val isString: JsonValue => Boolean =
    case _: JsonValue.Str => true
    case _                => false

  def objectArray(fields: JsonFields, at: JsonPath, name: String): Either[DecodeFailure, Unit] =
    kindArray(fields, at, name, "an object")(isObject)

  /** For arrays where the server writes `null` for an entry that does not exist. */
  def nullableObjectArray(fields: JsonFields, at: JsonPath, name: String): Either[DecodeFailure, Unit] =
    kindArray(fields, at, name, "an object or null")(isObjectOrNull)

  def objects(fields: JsonFields, at: JsonPath, name: String)(child: Check): Either[DecodeFailure, Unit] =
    forEachElement(fields, at, name):
      case obj: JsonValue.Obj => child(obj.cachedFields, JsonPath.Root)
      case other              => Left(DecodeFailure(JsonPath.Root, s"expected an object but found ${other.kind}"))

  def nested(fields: JsonFields, at: JsonPath, name: String)(child: Check): Either[DecodeFailure, Unit] =
    fields.nested(name) match
      case Some(nestedFields) =>
        child(nestedFields, JsonPath.Root) match
          case Right(_)      => RightUnit
          case Left(failure) => Left(failure.copy(path = at.field(name).rebase(failure.path)))
      case None               => RightUnit

  def strings(fields: JsonFields, at: JsonPath, name: String): Either[DecodeFailure, Unit] =
    kindArray(fields, at, name, "a string")(isString)

  /** The same kind rule applies to every actual member, but never to an absent or wrong-kind container. */
  private def kindArray(
      fields: JsonFields,
      at: JsonPath,
      name: String,
      expected: String,
  )(accepts: JsonValue => Boolean): Either[DecodeFailure, Unit] =
    forEachElement(fields, at, name): value =>
      if accepts(value) then RightUnit
      else Left(DecodeFailure(JsonPath.Root, s"expected $expected but found ${value.kind}"))

  private def forEachElement(
      fields: JsonFields,
      at: JsonPath,
      name: String,
  )(checkElement: JsonValue => Either[DecodeFailure, Unit]): Either[DecodeFailure, Unit] =
    val values = fields.values(name)
    if values.isEmpty then RightUnit
    else
      @tailrec def loop(index: Int): Either[DecodeFailure, Unit] =
        if index >= values.size then RightUnit
        else
          checkElement(values(index)) match
            case Right(_)      => loop(index + 1)
            case Left(failure) => Left(failure.copy(path = at.field(name).index(index).rebase(failure.path)))
      loop(0)
