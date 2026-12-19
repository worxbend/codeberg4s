package com.worxbend.codeberg4s.auth

import com.worxbend.codeberg4s.ValidationError

import munit.FunSuite

final class AuthSuite extends FunSuite:

  private val Secret: String = "cb-0123456789abcdef-secret"

  test("a token credential renders the mask instead of the token"):
    val rendered = Auth.Token(token(Secret)).toString

    assert(!rendered.contains(Secret), "Auth.Token leaked the token")
    assert(rendered.contains(ApiToken.Redacted), rendered)

  test("basic credentials render the username but mask the password"):
    val rendered = basic("dependabot", password(Secret)).toString

    assert(!rendered.contains(Secret), "Auth.Basic leaked the password")
    assert(rendered.contains("dependabot"), rendered)
    assert(rendered.contains(Password.Redacted), rendered)

  test("basic credentials keep the username they were given"):
    assertEquals(basic("dependabot", password(Secret)), Auth.Basic("dependabot", password(Secret)))

  test("a basic username is trimmed, because it is usually read from an environment variable"):
    assertEquals(basic("  dependabot\n", password(Secret)), Auth.Basic("dependabot", password(Secret)))

  test("a basic username must not be empty"):
    assertEquals(field(Auth.basic("", password(Secret))), Some("username"))

  test("a basic username must not be blank"):
    assertEquals(field(Auth.basic("   ", password(Secret))), Some("username"))

  test("a basic username rejects Unicode whitespace and space separators as blank"):
    val blank = Left(ValidationError("username", "must not be blank"))
    Vector("\u2003", "\u3000", "\u00a0", "\u2007", "\u202f", " \u2003\u3000\u00a0\u2007\u202f\n").foreach: candidate =>
      assertEquals(Auth.basic(candidate, password(Secret)), blank)

  test("a basic username accepts non-ASCII UTF-8 characters per RFC 7617"):
    assertEquals(basic("jörg", password(Secret)), Auth.Basic("jörg", password(Secret)))
    assertEquals(basic("  jörg\n", password(Secret)), Auth.Basic("jörg", password(Secret)))

  test("a basic username must not contain a colon, which would make the instance read a different user"):
    assertEquals(field(Auth.basic("a:b", password(Secret))), Some("username"))
    assertEquals(
      Auth.basic("a:b", password(Secret)).swap.toOption.map(_.message),
      Some("must not contain a colon"),
    )

  test("a basic username must not contain a header-splitting control character"):
    // No colon in either input, so the control rule is the one that rejects.
    val rejected = Left(ValidationError("username", "must not contain a control character"))

    assertEquals(Auth.basic("depend\nabot", password(Secret)), rejected)
    assertEquals(Auth.basic("depend\tabot", password(Secret)), rejected)

  test("a leading hard control is rejected rather than trimmed off the username"):
    assertEquals(
      Auth.basic("\u0001dependabot", password(Secret)),
      Left(ValidationError("username", "must not contain a control character")),
    )

  test("a basic username rejection never echoes the rejected input"):
    Auth.basic("dependabot:leaked", password(Secret)) match
      case Left(error) => assert(!error.message.contains("dependabot"), error.message)
      case Right(_)    => fail("expected colon-bearing username to be rejected")

  test("anonymous carries no credential at all"):
    assertEquals(Auth.Anonymous.toString, "Anonymous")

  private def token(value: String): ApiToken =
    ApiToken.from(value) match
      case Right(parsed) => parsed
      case Left(error)   => fail(s"invalid token in test setup: ${error.message}")

  private def password(value: String): Password =
    Password.from(value) match
      case Right(parsed) => parsed
      case Left(error)   => fail(s"invalid password in test setup: ${error.message}")

  private def basic(username: String, secret: Password): Auth =
    Auth.basic(username, secret) match
      case Right(auth) => auth
      case Left(error) => fail(s"invalid basic credentials in test setup: ${error.field} ${error.message}")

  private def field(result: Either[ValidationError, ?]): Option[String] =
    result.swap.toOption.map(_.field)
