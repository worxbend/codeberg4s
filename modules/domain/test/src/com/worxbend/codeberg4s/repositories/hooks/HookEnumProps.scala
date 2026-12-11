package com.worxbend.codeberg4s.repositories.hooks

import com.worxbend.codeberg4s.PropertyBase

import org.scalacheck.Arbitrary.arbitrary
import org.scalacheck.Gen
import org.scalacheck.Prop
import org.scalacheck.Prop.forAll
import org.scalacheck.Prop.propBoolean

/** What every open hook vocabulary's `parse` promises, whatever arrives: parsing what `wireValue` renders gives back
  * the same case, and an unrecognised value is kept as the trimmed original. Inputs mix known spellings in random case
  * and padding with arbitrary text. The known spellings are a sample (first, last, and an underscored or mixed one);
  * `HookEnumSuite` pins every spelling in both directions.
  */
final class HookEnumProps extends PropertyBase:

  private val padding: Gen[String] = Gen.listOf(Gen.oneOf(' ', '\t')).map(_.mkString)

  private def randomCase(word: String): Gen[String] =
    Gen
      .listOfN(word.length, arbitrary[Boolean])
      .map(upper => word.zip(upper).map((char, flip) => if flip then char.toUpper else char).mkString)

  private def input(spellings: Seq[String]): Gen[String] =
    Gen.oneOf(
      for
        word   <- Gen.oneOf(spellings)
        cased  <- randomCase(word)
        before <- padding
        after  <- padding
      yield before + cased + after,
      arbitrary[String],
    )

  private def idempotent[A](parsed: A, reparsed: A): Prop =
    reparsed.equals(parsed) :| s"parse(parse(s).wireValue) was $reparsed, expected $parsed"

  private def keepsTrimmed(raw: String, other: Option[String]): Prop =
    other.forall(_.equals(raw.trim)) :| s"Other carried ${other.getOrElse("")}, expected the trimmed input"

  property("HookEvent.parse is idempotent through wireValue and keeps the trimmed original in Other"):
    val spellings = Vector(HookEvent.Create, HookEvent.PullRequestReviewApproved, HookEvent.Status).map(_.wireValue)
    forAll(input(spellings)) { raw =>
      val parsed = HookEvent.parse(raw)
      val other  = parsed match
        case HookEvent.Other(name) => Some(name)
        case _                     => None
      idempotent(parsed, HookEvent.parse(parsed.wireValue)) && keepsTrimmed(raw, other)
    }

  property("HookType.parse is idempotent through wireValue and keeps the trimmed original in Other"):
    val spellings = Vector(HookType.Forgejo, HookType.MsTeams, HookType.Packagist).map(_.wireValue)
    forAll(input(spellings)) { raw =>
      val parsed = HookType.parse(raw)
      val other  = parsed match
        case HookType.Other(name) => Some(name)
        case _                    => None
      idempotent(parsed, HookType.parse(parsed.wireValue)) && keepsTrimmed(raw, other)
    }

  property("HookContentType.parse is idempotent through wireValue and keeps the trimmed original in Other"):
    val spellings = Vector(HookContentType.Json, HookContentType.Form).map(_.wireValue)
    forAll(input(spellings)) { raw =>
      val parsed = HookContentType.parse(raw)
      val other  = parsed match
        case HookContentType.Other(name) => Some(name)
        case _                           => None
      idempotent(parsed, HookContentType.parse(parsed.wireValue)) && keepsTrimmed(raw, other)
    }

  property("IssueFormFieldType.parse is idempotent through wireValue and keeps the trimmed original in Other"):
    val spellings = Vector(IssueFormFieldType.Markdown, IssueFormFieldType.Dropdown, IssueFormFieldType.Checkboxes)
      .map(_.wireValue)
    forAll(input(spellings)) { raw =>
      val parsed = IssueFormFieldType.parse(raw)
      val other  = parsed match
        case IssueFormFieldType.Other(name) => Some(name)
        case _                              => None
      idempotent(parsed, IssueFormFieldType.parse(parsed.wireValue)) && keepsTrimmed(raw, other)
    }
