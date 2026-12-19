package com.worxbend.codeberg4s.users

import com.worxbend.codeberg4s.CodebergError

import munit.FunSuite

/** [[UserSearchQuery]]'s smart constructor and its wither methods.
  *
  * The wire spellings are pinned in `modules/codec` by `UserQueriesSuite`; what this suite pins is what a caller can
  * build.
  */
final class UserSearchQuerySuite extends FunSuite:

  test("Empty carries neither a keyword, an id nor an ordering"):
    assertEquals(UserSearchQuery.Empty, UserSearchQuery(text = None, userId = None, sort = None))

  test("of trims the keyword"):
    assertEquals(UserSearchQuery.of(" earl ").map(_.text), Right(Some("earl")))

  test("a blank keyword is no keyword"):
    assertEquals(UserSearchQuery.of("  ").map(_.text), Right(None))

  test("Unicode whitespace and space separators only fold to no keyword"):
    Vector("\u2003", "\u3000", "\u00a0", "\u2007", "\u202f", " \u2003\u3000\u00a0\u2007\u202f\n ").foreach: blank =>
      assertEquals(UserSearchQuery.of(blank).map(_.text), Right(None))

  test("a control character in the keyword is rejected on the text field"):
    UserSearchQuery.of("ea\trl") match
      case Left(CodebergError.Validation(field, _)) => assertEquals(field, "text")
      case other                                    => fail(s"expected a validation failure, got $other")

  test("a keyword that is only a newline is still no keyword"):
    assertEquals(UserSearchQuery.of("\n").map(_.text), Right(None))

  test("a leading hard control is rejected rather than trimmed into the keyword"):
    UserSearchQuery.of("\u0001earl") match
      case Left(CodebergError.Validation(field, message)) =>
        assertEquals((field, message), ("text", "must not contain a control character"))
      case other                                          => fail(s"expected a validation failure, got $other")

  test("a keyword that is only a NUL is rejected, not treated as an unfiltered search"):
    UserSearchQuery.of("\u0000") match
      case Left(CodebergError.Validation(field, message)) =>
        assertEquals((field, message), ("text", "must not contain a control character"))
      case other                                          => fail(s"expected a validation failure, got $other")

  test("an id and an ordering are added to the keyword rather than replacing it"):
    val start = UserSearchQuery.of("earl").fold(error => fail(s"expected a query, got $error"), identity)
    val query = start.forUserId(12L).sortedBy(UserSearchSort.RecentUpdate)

    assertEquals(query, start.copy(userId = Some(12L), sort = Some(UserSearchSort.RecentUpdate)))

  test("every sort value spells itself exactly as the spec enumerates it"):
    assertEquals(
      UserSearchSort.values.map(_.wireValue).toList,
      List("oldest", "newest", "alphabetically", "reversealphabetically", "recentupdate", "leastupdate"),
    )
