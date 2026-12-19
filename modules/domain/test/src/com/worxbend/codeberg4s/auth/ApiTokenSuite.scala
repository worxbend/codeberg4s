package com.worxbend.codeberg4s.auth

import com.worxbend.codeberg4s.ValidationError

import munit.FunSuite

final class ApiTokenSuite extends FunSuite:

  private val Secret: String = "cb-0123456789abcdef-secret"

  test("accepts a plausible token"):
    assertEquals(ApiToken.from(Secret).toOption.map(_.reveal), Some(Secret))

  test("trims the trailing newline an environment variable or file usually carries"):
    assertEquals(ApiToken.from(s"  $Secret\n").toOption.map(_.reveal), Some(Secret))

  test("rejects an empty value"):
    assertEquals(field(ApiToken.from("")), Some("apiToken"))

  test("rejects a blank value"):
    assertEquals(field(ApiToken.from("   ")), Some("apiToken"))

  test("rejects a header-splitting control character"):
    assertEquals(field(ApiToken.from("token\r\nX-Injected: 1")), Some("apiToken"))

  test("a leading hard control is rejected rather than trimmed off the token"):
    assertEquals(field(ApiToken.from("\u0001" + Secret)), Some("apiToken"))

  test("rejects a Unicode-blank or space-separator-only value as blank"):
    Vector("\u2003", "\u3000", "\u00a0", "\u2007", "\u202f", " \u00a0\u2007\u202f\n ").foreach: blank =>
      assertEquals(ApiToken.from(blank), Left(ValidationError("apiToken", "must not be blank")))

  test("rejects non-Latin-1 characters without echoing the rejected token"):
    val rejected = ApiToken.from(s"$Secret☃")
    assertEquals(rejected, Left(ValidationError("apiToken", "must contain only Latin-1 characters")))
    assert(!rejected.swap.toOption.exists(_.message.contains(Secret)))

  test("the rejection message never echoes the rejected input"):
    ApiToken.from(s"$Secret\r\nX-Injected: 1") match
      case Left(error) => assert(!error.message.contains(Secret), error.message)
      case Right(_)    => fail("expected header-splitting token to be rejected")

  test("toString renders the mask, never the material"):
    assertEquals(token(Secret).toString, ApiToken.Redacted)

  test("string interpolation renders the mask, never the material"):
    val interpolated = s"${token(Secret)}"

    assert(!interpolated.contains(Secret), "interpolation leaked the token")
    assertEquals(interpolated, ApiToken.Redacted)

  test("redacted renders the mask"):
    assertEquals(token(Secret).redacted, ApiToken.Redacted)

  test("reveal is the only way to see the material"):
    assertEquals(token(Secret).reveal, Secret)

  test("tokens with the same material are equal"):
    assertEquals(token(Secret), token(Secret))
    assertEquals(token(Secret).hashCode(), token(Secret).hashCode())

  test("a token's hash is not String.hashCode of the material, so a hash-keyed collection does not expose it"):
    assertNotEquals(token(Secret).hashCode(), Secret.hashCode)

  test("tokens with different material are not equal"):
    assertNotEquals(token(Secret), token("cb-other-secret"))

  test("a token is not equal to values of other types"):
    val parsed   = token(Secret)
    val password = Password.from(Secret).fold(e => fail(e.message), identity)
    assert(!parsed.equals(Secret))
    assert(!parsed.equals(password))

  private def token(value: String): ApiToken =
    ApiToken.from(value) match
      case Right(parsed) => parsed
      case Left(error)   => fail(s"invalid token in test setup: ${error.message}")

  private def field(result: Either[ValidationError, ?]): Option[String] =
    result.swap.toOption.map(_.field)
