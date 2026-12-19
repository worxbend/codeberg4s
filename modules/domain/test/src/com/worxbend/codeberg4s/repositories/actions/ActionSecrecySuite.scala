package com.worxbend.codeberg4s.repositories.actions

import com.worxbend.codeberg4s.ValidationError

import munit.FunSuite

import java.time.Instant

/** The redaction guarantee of the two credential-bearing types in this group.
  *
  * This suite is the reason both are final classes rather than opaque aliases. An `opaque type` over `String` has `Any`
  * as its visible upper bound, so `toString` and interpolation would dispatch to `String` outside the defining scope
  * and print the material — the assertions below are what makes "a secret cannot reach a log" a property rather than a
  * comment. It mirrors `ApiTokenSuite`, deliberately.
  */
final class ActionSecrecySuite extends FunSuite:

  private val Material: String = "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBg\n-----END PRIVATE KEY-----"

  test("a secret value keeps its material verbatim, newlines included"):
    assertEquals(secret(Material).reveal, Material)

  test("a secret value is not trimmed, because whitespace in a secret can be significant"):
    assertEquals(secret("  padded  ").reveal, "  padded  ")

  test("a secret value accepts a control character, because a PEM block is full of them"):
    assert(SecretValue.from("line\r\nline").isRight, "a multi-line secret must be accepted")

  test("a secret value rejects an empty value"):
    assertEquals(SecretValue.from("").swap.toOption.map(_.field), Some("secretValue"))

  test("the rejection message is fixed and never echoes input"):
    assertEquals(SecretValue.from(""), Left(ValidationError("secretValue", "must not be empty")))

  test("toString renders the mask, never the material"):
    assertEquals(secret(Material).toString, SecretValue.Redacted)

  test("string interpolation renders the mask, never the material"):
    val interpolated = s"${secret(Material)}"

    assert(!interpolated.contains("PRIVATE"), "interpolation leaked the secret")
    assertEquals(interpolated, SecretValue.Redacted)

  test("a case class holding a secret value cannot print it either"):
    val holder = SecretHolder(secret(Material))

    assert(!holder.toString.contains("PRIVATE"), s"the generated toString leaked the secret: $holder")

  test("redacted renders the mask"):
    assertEquals(secret(Material).redacted, SecretValue.Redacted)

  test("secret values with the same material are equal"):
    assertEquals(secret(Material), secret(Material))
    assertEquals(secret(Material).hashCode(), secret(Material).hashCode())

  test("a secret value's hash is not String.hashCode of the material"):
    assertNotEquals(secret(Material).hashCode(), Material.hashCode)

  test("secret values with different material are not equal"):
    assertNotEquals(secret(Material), secret("something else"))

  test("a secret value is not equal to the bare string it wraps, so comparing one cannot unwrap it"):
    assert(!secret(Material).equals(Material), "a secret value compared equal to its own material")
    assert(!secret(Material).equals(SecretValue.Redacted), "a secret value compared equal to its mask")

  test("a registration token is trimmed, because it is copied into a shell command"):
    assertEquals(token("  QWERTY123  ").reveal, "QWERTY123")
    assertEquals(token("\t QWERTY123\r\n").reveal, "QWERTY123")

  test("a registration token rejects a blank value"):
    assertEquals(
      RunnerRegistrationToken.from("   ").swap.toOption.map(_.field),
      Some("runnerRegistrationToken"),
    )

  test("a registration token rejects Unicode whitespace and space separators without echoing input"):
    Vector("\u2003", "\u3000", "\u00a0", "\u2007", "\u202f", " \u2003\u3000\u00a0\u2007\u202f\n ").foreach: blank =>
      assertEquals(
        RunnerRegistrationToken.from(blank),
        Left(ValidationError("runnerRegistrationToken", "must not be blank")),
      )

  test("a registration token with an edge control character is rejected, not trimmed into a credential"):
    val rejected = Left(ValidationError("runnerRegistrationToken", "must not contain a control character"))

    assertEquals(RunnerRegistrationToken.from("\u0001QWERTY123"), rejected)
    assertEquals(RunnerRegistrationToken.from("QWERTY123\u0000"), rejected)

  test("a registration token rejects internal CR, LF, and tab control characters without echoing input"):
    val rejected = Left(ValidationError("runnerRegistrationToken", "must not contain a control character"))

    Vector("QWERTY\r123", "QWERTY\n123", "QWERTY\t123", "QWERTY\r\n123").foreach: candidate =>
      val result = RunnerRegistrationToken.from(candidate)
      assertEquals(result, rejected)
      assert(!result.swap.toOption.exists(_.message.contains("QWERTY")))

  test("a registration token renders the mask in every rendering path"):
    assertEquals(token("QWERTY123").toString, RunnerRegistrationToken.Redacted)
    assertEquals(s"${token("QWERTY123")}", RunnerRegistrationToken.Redacted)
    assertEquals(token("QWERTY123").redacted, RunnerRegistrationToken.Redacted)

  test("a registered runner's generated toString cannot print the token it carries"):
    val runner = RegisteredRunner(id = Some(RunnerId("9")), uuid = Some("abc"), token = token("QWERTY123"))

    assert(!runner.toString.contains("QWERTY123"), s"the generated toString leaked the token: $runner")

  test("registration tokens with the same material are equal"):
    assertEquals(token("QWERTY123"), token("QWERTY123"))
    assertEquals(token("QWERTY123").hashCode(), token("QWERTY123").hashCode())

  test("a registration token's hash is not String.hashCode of the material"):
    assertNotEquals(token("QWERTY123").hashCode(), "QWERTY123".hashCode)

  test("registration tokens with different material are not equal"):
    assertNotEquals(token("QWERTY123"), token("ASDFGH456"))

  test("a registration token is not equal to the bare string it wraps"):
    assert(!token("QWERTY123").equals("QWERTY123"), "a registration token compared equal to its own material")
    assert(
      !token("QWERTY123").equals(RunnerRegistrationToken.Redacted),
      "a registration token compared equal to its mask",
    )

  test("a registration token is not equal to a secret value carrying the same material, since neither unwraps"):
    assert(!token("QWERTY123").equals(secret("QWERTY123")), "two different credential types compared equal")

  test("the read model of a secret has a name and a timestamp, and nowhere to put a value"):
    val name   = orFail(SecretName.from("DEPLOY_KEY"))
    val stored = ActionSecret(name = name, createdAt = Some(Instant.EPOCH.plusSeconds(1L)))

    assertEquals(stored.name.value, "DEPLOY_KEY")
    assert(!stored.toString.contains("PRIVATE"), stored.toString)

  private def secret(value: String): SecretValue =
    orFail(SecretValue.from(value))

  private def token(value: String): RunnerRegistrationToken =
    orFail(RunnerRegistrationToken.from(value))

  private def orFail[A](result: Either[ValidationError, A]): A =
    result match
      case Right(value) => value
      case Left(error)  => fail(s"invalid fixture: ${error.field} ${error.message}")

/** A holder whose generated `toString` would print its field, if the field let it. */
private final case class SecretHolder(value: SecretValue)
