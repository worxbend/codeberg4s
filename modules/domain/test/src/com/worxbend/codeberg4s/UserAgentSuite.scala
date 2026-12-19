package com.worxbend.codeberg4s

import munit.FunSuite

final class UserAgentSuite extends FunSuite:

  test("accepts a conventional user agent"):
    assertEquals(UserAgent.from("codeberg4s/0.1.0").toOption.map(_.value), Some("codeberg4s/0.1.0"))

  test("trims surrounding whitespace"):
    assertEquals(UserAgent.from("  codeberg4s  ").toOption.map(_.value), Some("codeberg4s"))

  test("rejects a blank value"):
    assertEquals(field(UserAgent.from(" \t ")), Some("userAgent"))

  test("rejects an empty value"):
    assertEquals(field(UserAgent.from("")), Some("userAgent"))

  test("rejects a header-splitting control character"):
    assertEquals(field(UserAgent.from("codeberg4s\r\nX-Injected: 1")), Some("userAgent"))

  test("rejects a leading control character rather than trimming it away"):
    assertEquals(UserAgent.from("\u0000codeberg4s"), Left(ValidationError("userAgent", ControlMessage)))

  test("rejects a trailing control character rather than trimming it away"):
    assertEquals(UserAgent.from("codeberg4s\u0001"), Left(ValidationError("userAgent", ControlMessage)))

  test("still trims a trailing newline as padding"):
    assertEquals(UserAgent.from("codeberg4s\n").toOption.map(_.value), Some("codeberg4s"))

  test("rejects a Unicode-blank or space-separator-only value as blank"):
    Vector("\u2003", "\u3000", "\u00a0", "\u2007", "\u202f", " \u00a0\u2007\u202f\n ").foreach: blank =>
      assertEquals(UserAgent.from(blank), Left(ValidationError("userAgent", "must not be blank")))

  test("rejects non-Latin-1 characters without echoing input"):
    val invalid = "codeberg4s/☃-SECRET"
    val error   = UserAgent.from(invalid)
    assertEquals(error, Left(ValidationError("userAgent", "must contain only Latin-1 characters")))
    assert(!error.swap.toOption.exists(_.message.contains("SECRET")))

  test("accepts Latin-1 characters up to U+00FF"):
    assertEquals(UserAgent.from("codeberg4s/é").toOption.map(_.value), Some("codeberg4s/é"))

  test("the default identifies the library"):
    assertEquals(UserAgent.Default.value, "codeberg4s")

  private val ControlMessage: String = "must not contain a control character"

  private def field(result: Either[ValidationError, ?]): Option[String] =
    result.swap.toOption.map(_.field)
