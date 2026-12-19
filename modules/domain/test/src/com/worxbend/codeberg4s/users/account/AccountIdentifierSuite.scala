package com.worxbend.codeberg4s.users.account

import com.worxbend.codeberg4s.ValidationError

import munit.FunSuite

/** The validated values this group introduces, and what each of them refuses.
  *
  * Every one of them exists to stop a value that would otherwise reach the wire and be rejected there. The assertions
  * are the contract each smart constructor's Scaladoc states.
  */
final class AccountIdentifierSuite extends FunSuite:

  // --- application ids ------------------------------------------------------

  test("an application id accepts a positive row id"):
    assertEquals(OAuth2ApplicationId.from(7L).toOption.map(_.value), Some(7L))

  test("an application id rejects zero, which addresses nothing"):
    assertEquals(OAuth2ApplicationId.from(0L).swap.toOption.map(_.field), Some("oauth2ApplicationId"))

  test("an application id rejects a negative value"):
    assertEquals(OAuth2ApplicationId.from(-1L), Left(ValidationError("oauth2ApplicationId", "must be at least 1")))

  // --- email addresses ------------------------------------------------------

  test("an email address keeps its value verbatim"):
    assertEquals(address("maintainer@example.org").value, "maintainer@example.org")

  test("an email address is trimmed"):
    assertEquals(address("  maintainer@example.org  ").value, "maintainer@example.org")

  test("an email address rejects a blank value"):
    assertEquals(EmailAddress.from("   "), emailError(BlankMessage))

  test("an email address rejects internal whitespace"):
    List("main tainer@example.org", "main\ttainer@example.org").foreach: raw =>
      assertEquals(EmailAddress.from(raw), emailError(WhitespaceOrControlMessage), raw)

  test("an email address rejects Unicode whitespace and space separators"):
    List(
      "\u00a0",
      "\u2007",
      "\u202f",
      "\u00a0@\u00a0",
      "\u2007@\u2007",
      "\u202f@\u202f",
      "main\u00a0tainer@example.org",
      "maintainer@exa\u2007mple.org",
      "maintainer@example.org\u202f",
      "\u00a0maintainer@example.org",
    ).foreach: raw =>
      assertEquals(EmailAddress.from(raw), emailError(WhitespaceOrControlMessage), raw)

  test("an email address rejects a control character"):
    List("maintainer@exa\nmple.org", "\u0000").foreach: raw =>
      assertEquals(EmailAddress.from(raw), emailError(WhitespaceOrControlMessage), raw)

  test("an email address rejects a control character at either edge instead of trimming it away"):
    List("\u0001maintainer@example.org", "maintainer@example.org\u0000", "maintainer@example.org\u0007").foreach: raw =>
      assertEquals(EmailAddress.from(raw), emailError(WhitespaceOrControlMessage), raw)

  test("an email address still trims whitespace padding, a trailing newline included"):
    assertEquals(address("  maintainer@example.org\n").value, "maintainer@example.org")

  test("an email address rejects a value with no separator"):
    assertEquals(EmailAddress.from("maintainer.example.org"), emailError(ShapeMessage))

  test("an email address rejects a value with two separators"):
    assertEquals(EmailAddress.from("a@b@c"), emailError(ShapeMessage))

  test("an email address rejects an empty local part"):
    assertEquals(EmailAddress.from("@example.org"), emailError(ShapeMessage))

  test("an email address rejects an empty domain"):
    assertEquals(EmailAddress.from("maintainer@"), emailError(ShapeMessage))

  test("an email address accepts a plus tag, because Forgejo does"):
    assert(EmailAddress.from("maintainer+forge@example.org").isRight, "a plus tag must be accepted")

  private val BlankMessage               = "must not be blank"
  private val WhitespaceOrControlMessage = "must not contain whitespace or a control character"
  private val ShapeMessage               = "must be of the form local@domain"

  private def emailError(message: String): Either[ValidationError, EmailAddress] =
    Left(ValidationError("emailAddress", message))

  private def address(value: String): EmailAddress =
    orFail(EmailAddress.from(value))

  private def orFail[A](result: Either[ValidationError, A]): A =
    result match
      case Right(value) => value
      case Left(error)  => fail(s"invalid fixture: ${error.field} ${error.message}")
