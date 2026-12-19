package com.worxbend.codeberg4s.issues

import munit.FunSuite

/** [[LabelName]] and [[MilestoneTitle]]: the two types that keep a comma out of a comma-separated query parameter.
  *
  * The comma is the point. Forgejo joins several label names into one `labels` parameter with no escape, so a name
  * carrying a comma would silently become two filters — the query-string equivalent of the path forging
  * [[com.worxbend.codeberg4s.Owner]] rejects.
  */
final class FilterTokenSuite extends FunSuite:

  test("an ordinary label name is accepted"):
    assertEquals(LabelName.from("needs-triage").map(_.value), Right("needs-triage"))

  test("a label name is trimmed, so a copied-and-pasted value still works"):
    assertEquals(LabelName.from("  bug  ").map(_.value), Right("bug"))

  test("a label name containing a comma is rejected, because it would become two filters"):
    assertEquals(LabelName.from("needs,triage").left.map(_.message), Left("must not contain a comma"))

  test("a blank label name is rejected"):
    assertEquals(LabelName.from("   ").left.map(_.message), Left("must not be blank"))

  test("a label name containing a control character is rejected"):
    assertEquals(LabelName.from("bug\nfeature").left.map(_.message), Left("must not contain a control character"))

  test("a leading hard control is rejected rather than trimmed off the label name"):
    assertEquals(LabelName.from("\u0001bug").left.map(_.message), Left("must not contain a control character"))

  test("a label name rejection reports the labelName field"):
    assertEquals(LabelName.from("a,b").left.map(_.field), Left("labelName"))

  test("a slash is allowed in a label name, because Forgejo uses it for label scopes"):
    assertEquals(LabelName.from("bug/confirmed").map(_.value), Right("bug/confirmed"))

  test("a label name of a single dot is rejected, because LabelRef.ByName would send it as a path segment"):
    assertEquals(LabelName.from(".").left.map(_.message), Left("must not be '.' or '..'"))

  test("a label name of two dots is rejected, even padded, because it would walk out of the route"):
    assertEquals(LabelName.from(" .. ").left.map(_.message), Left("must not be '.' or '..'"))

  test("a label name containing a slash-delimited '.' or '..' part is rejected"):
    List("../admin", "bug/../../admin", "./bug", "scope/..", "/..").foreach: candidate =>
      assertEquals(LabelName.from(candidate).left.map(_.message), Left("must not contain a '.' or '..' part"))
      assertEquals(LabelName.from(candidate).left.map(_.field), Left("labelName"))

  test("a label name that merely contains dots is accepted, since only the two traversal segments are dot segments"):
    assertEquals(LabelName.from(".hidden").map(_.value), Right(".hidden"))
    assertEquals(LabelName.from("v1.2.3").map(_.value), Right("v1.2.3"))
    assertEquals(LabelName.from("...").map(_.value), Right("..."))

  test("a milestone title shares the traversal rule, because the token rule is written once"):
    assertEquals(MilestoneTitle.from("..").left.map(_.field), Left("milestoneTitle"))
    assertEquals(
      MilestoneTitle.from("../admin").left.map(_.message),
      Left("must not contain a '.' or '..' part"),
    )
    assertEquals(MilestoneTitle.from("../admin").left.map(_.field), Left("milestoneTitle"))

  test("a milestone title follows the same rule and reports its own field name"):
    assertEquals(MilestoneTitle.from("Forgejo v1.18.0-0").map(_.value), Right("Forgejo v1.18.0-0"))
    assertEquals(MilestoneTitle.from("v1, v2").left.map(_.field), Left("milestoneTitle"))
