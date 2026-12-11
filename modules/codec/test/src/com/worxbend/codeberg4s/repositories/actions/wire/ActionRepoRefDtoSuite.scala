package com.worxbend.codeberg4s.repositories.actions.wire

import munit.FunSuite

/** Projecting the embedded repository object of an `ActionRun` to a slug. */
final class ActionRepoRefDtoSuite extends FunSuite:

  test("a full_name of exactly owner/name becomes a slug"):
    assertEquals(fromFullName("o/r"), Some("o/r"))

  test("a full_name with a trailing slash is rejected rather than trimmed"):
    assertEquals(fromFullName("o/r/"), None)
    assertEquals(fromFullName("o/r//"), None)

  test("a full_name with a leading slash is rejected"):
    assertEquals(fromFullName("/o/r"), None)

  test("owner.login and name win over full_name when they form a valid slug"):
    val dto = ActionRepoRefDto(name = Some("real"), ownerLogin = Some("owner"), fullName = Some("other/thing"))

    assertEquals(dto.toSlug.map(_.value), Some("owner/real"))

  test("full_name is the fallback when a smart constructor rejects owner.login or name"):
    val dto = ActionRepoRefDto(name = Some("a/b"), ownerLogin = Some("alice"), fullName = Some("alice/x"))

    assertEquals(dto.toSlug.map(_.value), Some("alice/x"))

  private def fromFullName(fullName: String): Option[String] =
    ActionRepoRefDto(name = None, ownerLogin = None, fullName = Some(fullName)).toSlug.map(_.value)
