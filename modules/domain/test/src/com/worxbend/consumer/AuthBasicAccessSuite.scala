package com.worxbend.consumer

import com.worxbend.codeberg4s.auth.{Auth, Password}

import munit.FunSuite

/** Pins, from outside `codeberg4s`, that [[Auth.Basic]] can only be built through [[Auth.basic]].
  *
  * `AuthSuite` lives inside the `private[codeberg4s]` qualifier, so it would keep compiling if the modifier were
  * dropped. This suite sits where a caller does.
  */
final class AuthBasicAccessSuite extends FunSuite:

  private val password: Password = Password.from("pw").toOption.get

  test("a caller cannot build Auth.Basic directly"):
    val errors = compileErrors("""Auth.Basic("a:b", password)""")

    assert(errors.contains("does not take parameters"), errors)

  test("a caller cannot copy Auth.Basic to an unvalidated username"):
    Auth.basic("dependabot", password) match
      case Right(basic: Auth.Basic) =>
        assertEquals(basic.username, "dependabot")
        val errors = compileErrors("""basic.copy(username = "a:b")""")

        assert(errors.contains("cannot be accessed"), errors)
      case other                    => fail(s"Auth.basic did not build basic credentials: $other")
