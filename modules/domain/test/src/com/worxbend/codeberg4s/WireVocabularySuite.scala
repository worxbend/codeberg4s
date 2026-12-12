package com.worxbend.codeberg4s

import com.worxbend.codeberg4s.organizations.TeamPermission
import com.worxbend.codeberg4s.pulls.{MergeStyle, ReviewState}
import com.worxbend.codeberg4s.repositories.access.CollaboratorPermission
import com.worxbend.codeberg4s.repositories.gitdata.CommitStatusState
import com.worxbend.codeberg4s.repositories.gitdata.GitObjectKind
import com.worxbend.codeberg4s.repositories.{CommitFileStatus, ContentKind}
import com.worxbend.codeberg4s.users.UserVisibility

import munit.FunSuite

import java.util.Locale

/** The lookup every round-trippable enum's `parse` now delegates to.
  *
  * Each of those enums keeps its own suite for its own vocabulary; this one pins the behaviour they share, so that
  * normalisation is stated once here rather than re-asserted seven times.
  */
final class WireVocabularySuite extends FunSuite:

  private val vocabularies: List[(String, Array[? <: WireVocabulary])] =
    List(
      "TeamPermission"         -> TeamPermission.values,
      "UserVisibility"         -> UserVisibility.values,
      "ContentKind"            -> ContentKind.values,
      "CommitFileStatus"       -> CommitFileStatus.values,
      "CollaboratorPermission" -> CollaboratorPermission.values,
      "GitObjectKind"          -> GitObjectKind.values,
      "CommitStatusState"      -> CommitStatusState.values,
    )

  test("a wire name maps back to the value that carries it"):
    assertEquals(WireVocabulary.parse(ContentKind.values, "dir"), Some(ContentKind.Directory))

  test("an unknown word answers None rather than failing"):
    assertEquals(WireVocabulary.parse(ContentKind.values, "fifo"), None)

  test("surrounding whitespace is trimmed before the lookup"):
    assertEquals(WireVocabulary.parse(UserVisibility.values, "  private  "), Some(UserVisibility.Private))

  test("matching is case-insensitive, because only observation fixes Forgejo's casing"):
    assertEquals(WireVocabulary.parse(CommitStatusState.values, "FAILURE"), Some(CommitStatusState.Failure))

  test("case folding touches ASCII letters only, so a Kelvin sign cannot pass for a k"):
    assertEquals(ContentKind.parse("symlin\u212A"), None)
    assertEquals(ContentKind.parse("SYMLINK"), Some(ContentKind.Symlink))

  test("every value round-trips through its own wire name"):
    vocabularies.foreach: (name, values) =>
      val lost = values.toList.filterNot(value => WireVocabulary.parse(values, value.wireName).contains(value))
      assertEquals(lost.map(_.wireName), Nil, s"$name lost a value on the way back")

  test("no two values in one vocabulary share a wire name, which would make the lookup ambiguous"):
    vocabularies.foreach: (name, values) =>
      val names = values.toList.map(_.wireName)
      assertEquals(names.distinct, names, s"$name spells two of its values the same way")

  test("wire names are already lowercase, so a parsed value renders back to what arrived"):
    vocabularies.foreach: (_, values) =>
      values.foreach(value => assertEquals(value.wireName, value.wireName.toLowerCase(Locale.ROOT)))

  test("parseBy applies the same rule through a caller-supplied spelling"):
    val parse = (raw: String) => WireVocabulary.parseBy(MergeStyle.values, raw)(_.wireValue)
    assertEquals(parse("  Rebase-MERGE "), Some(MergeStyle.RebaseMerge))
    assertEquals(parse("fast-forward"), None)

  test("parseBy normalizes uppercase member spellings and rejects non-ASCII lookalikes"):
    val parse = (raw: String) => WireVocabulary.parseBy(ReviewState.values, raw)(_.wireValue)
    assertEquals(parse("  approved "), Some(ReviewState.Approved))
    assertEquals(parse("REQUEST_CHANGES"), Some(ReviewState.RequestChanges))
    assertEquals(parse("PEND\u0131NG"), None)

  test("openParser normalizes member spellings, folds ASCII case, and preserves trimmed unknown values"):
    val parse = WireVocabulary.openParser(Vector("Issue", "PullRequest"))(identity)(word => s"other:$word")
    assertEquals(parse("  ISSUE "), "Issue")
    assertEquals(parse("pullrequest"), "PullRequest")
    assertEquals(parse("  Custom_Type "), "other:Custom_Type")
    assertEquals(parse("iss\u0075\u212A"), "other:iss\u0075\u212A")

  test("closedParser caches spellings, trims, folds ASCII case only, and rejects unknown values"):
    val parse = WireVocabulary.closedParser(MergeStyle.values)(_.wireValue)
    assertEquals(parse("  Rebase-MERGE "), Some(MergeStyle.RebaseMerge))
    assertEquals(parse("fast-forward"), None)
    assertEquals(parse("merg\u212A"), None)
    MergeStyle.values.foreach(style => assertEquals(parse(style.wireValue), Some(style)))

  test("closedVocabularyParser round-trips WireVocabulary values without cloning on lookup"):
    val parse = WireVocabulary.closedVocabularyParser(ContentKind.values)
    assertEquals(parse("  DIR "), Some(ContentKind.Directory))
    assertEquals(parse("symlin\u212A"), None)
    assertEquals(parse("fifo"), None)

  test("isAsciiHexDigit accepts ASCII hex digits only"):
    ('0' to '9').foreach(c => assert(WireVocabulary.isAsciiHexDigit(c), s"expected $c to be hex"))
    ('a' to 'f').foreach(c => assert(WireVocabulary.isAsciiHexDigit(c), s"expected $c to be hex"))
    ('A' to 'F').foreach(c => assert(WireVocabulary.isAsciiHexDigit(c), s"expected $c to be hex"))
    Vector('/', ':', '@', 'G', '`', 'g', '\u0663', '\u0969').foreach: c =>
      assert(!WireVocabulary.isAsciiHexDigit(c), s"expected $c not to be hex")
