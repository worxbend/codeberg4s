package com.worxbend.codeberg4s.repositories.admin.wire

import com.worxbend.codeberg4s.codec.ValidatedFixtures
import com.worxbend.codeberg4s.repositories.gitdata.RefName

import munit.FunSuite

import java.time.LocalDate

/** Query parameter rendering for [[AdminQueries]]. */
final class AdminQueriesSuite extends FunSuite with ValidatedFixtures:

  test("contents omits ref when absent and preserves slashed refs unencoded when present"):
    assertEquals(AdminQueries.contents(None), Nil)
    assertEquals(AdminQueries.contents(Some(orFail(RefName.from("refs/heads/main")))), List("ref" -> "refs/heads/main"))

  test("activities omits date when absent and renders ISO-8601 calendar days when present"):
    assertEquals(AdminQueries.activities(None), Nil)
    assertEquals(AdminQueries.activities(Some(LocalDate.of(2026, 9, 1))), List("date" -> "2026-09-01"))

  test("topicSearch renders the required q parameter"):
    assertEquals(AdminQueries.topicSearch("scala"), List("q" -> "scala"))
