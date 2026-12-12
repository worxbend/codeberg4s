package com.worxbend.codeberg4s.repositories

import com.worxbend.codeberg4s.repositories.gitdata.RefName

import munit.FunSuite

/** [[CommitQuery]]'s empty baseline and wither methods. */
final class CommitQuerySuite extends FunSuite:

  test("Empty leaves sha, path, and not absent"):
    assertEquals(CommitQuery.Empty, CommitQuery(sha = None, path = None, not = None))

  test("each builder sets its own field alone"):
    val release = RefName("tags/v1.0.0")
    val path    = ContentPath("src/Main.scala")
    val main    = RefName("heads/main")
    val base    = CommitQuery.Empty

    assertEquals(base.startingAt(release), base.copy(sha = Some(release)))
    assertEquals(base.touching(path), base.copy(path = Some(path)))
    assertEquals(base.excluding(main), base.copy(not = Some(main)))

  test("chaining startingAt, touching, and excluding populates all three filters"):
    val release = RefName("tags/v1.0.0")
    val path    = ContentPath("src/Main.scala")
    val main    = RefName("heads/main")

    val query = CommitQuery.Empty.startingAt(release).touching(path).excluding(main)
    assertEquals(query, CommitQuery(sha = Some(release), path = Some(path), not = Some(main)))

  test("replacing a filter keeps the latest value while preserving other fields"):
    val first  = RefName("heads/main")
    val second = RefName("heads/next")
    val path   = ContentPath("README.md")

    val query = CommitQuery.Empty.startingAt(first).touching(path).startingAt(second)
    assertEquals(query, CommitQuery(sha = Some(second), path = Some(path), not = None))
