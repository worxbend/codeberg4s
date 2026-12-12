package com.worxbend.codeberg4s.repositories.actions.wire

import com.worxbend.codeberg4s.codec.Json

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

  test("a full_name without exactly two non-empty segments is rejected"):
    assertEquals(fromFullName("or"), None)
    assertEquals(fromFullName("/"), None)
    assertEquals(fromFullName("o/"), None)
    assertEquals(fromFullName("/r"), None)
    assertEquals(fromFullName("o/r/extra"), None)
    assertEquals(fromFullName(" o / r "), Some("o/r"))

  test("owner.login and name win over full_name when they form a valid slug"):
    val dto = ActionRepoRefDto(name = Some("real"), ownerLogin = Some("owner"), fullName = Some("other/thing"))

    assertEquals(dto.toSlug.map(_.value), Some("owner/real"))

  test("full_name is the fallback when a smart constructor rejects owner.login or name"):
    val dto = ActionRepoRefDto(name = Some("a/b"), ownerLogin = Some("alice"), fullName = Some("alice/x"))

    assertEquals(dto.toSlug.map(_.value), Some("alice/x"))

  test("toSlug returns None when owner.login/name cannot form a slug and full_name is absent"):
    assertEquals(ActionRepoRefDto(name = None, ownerLogin = None, fullName = None).toSlug, None)
    assertEquals(ActionRepoRefDto(name = Some("a/b"), ownerLogin = Some("alice"), fullName = None).toSlug, None)

  test("JsonDecoder[ActionRepoRefDto] reads owner.login, name, and full_name from JSON"):
    val decoded = Json.decode[ActionRepoRefDto]("""{"name":"repo","owner":{"login":"alice"},"full_name":"other/x"}""")
    assertEquals(decoded.map(_.toSlug.map(_.value)), Right(Some("alice/repo")))
    assertEquals(Json.decode[ActionRepoRefDto]("""{}""").map(_.toSlug), Right(None))

  private def fromFullName(fullName: String): Option[String] =
    ActionRepoRefDto(name = None, ownerLogin = None, fullName = Some(fullName)).toSlug.map(_.value)
