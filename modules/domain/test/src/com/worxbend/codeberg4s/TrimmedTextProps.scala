package com.worxbend.codeberg4s

import org.scalacheck.Gen
import org.scalacheck.Prop.AnyOperators
import org.scalacheck.Prop.forAll

/** What `TrimmedText.nonBlankBody` promises: a hard control the trim would delete is rejected, an interior one is kept.
  *
  * The oracle restates the rule independently of the implementation: `String.trim` deletes every leading and trailing
  * character up to `U+0020`; if one of those is a control outside the padding set (tab, LF, VT, FF, CR) the value is a
  * `Left`, as is a value that trims to nothing. Otherwise the result is exactly `value.trim`.
  */
final class TrimmedTextProps extends PropertyBase:

  private val PaddingControls: String = "\t\n\u000b\f\r"

  private def isHardControl(character: Char): Boolean =
    character.isControl && !PaddingControls.contains(character)

  private def trimmedAway(value: String): String =
    value.takeWhile(_ <= ' ') ++ value.reverse.takeWhile(_ <= ' ')

  private val edgeControl: Gen[String] =
    Gen.frequency(2 -> Gen.const(""), 1 -> PropertyBase.hardControl.map(_.toString))

  /** Text that may hold a hard control anywhere inside it, possibly blank. */
  private val core: Gen[String] =
    Gen.listOf(Gen.frequency(8 -> Gen.alphaNumChar, 1 -> Gen.const(' '), 1 -> PropertyBase.hardControl)).map(_.mkString)

  private val body: Gen[String] =
    for
      leftPadding  <- PropertyBase.padding
      leading      <- edgeControl
      text         <- core
      trailing     <- edgeControl
      rightPadding <- PropertyBase.padding
    yield s"$leftPadding$leading$text$trailing$rightPadding"

  property("nonBlankBody rejects a hard control the trim would delete and keeps an interior one".tag(Property)):
    forAll(body) { value =>
      val result = TrimmedText.nonBlankBody("body", value).left.map(error => (error.field, error.message))
      if trimmedAway(value).exists(isHardControl) then
        result ?= Left(("body", "must not contain a control character"))
      else if value.trim.isEmpty then result ?= Left(("body", "must not be blank"))
      else result ?= Right(value.trim)
    }

  property("rejectHardControl rejects exactly the hard controls and returns an accepted value unchanged".tag(Property)):
    forAll(PropertyBase.hostileText) { value =>
      val result = TrimmedText.rejectHardControl("f", value).left.map(error => (error.field, error.message))
      if value.exists(isHardControl) then result ?= Left(("f", "must not contain a control character"))
      else result ?= Right(value)
    }
