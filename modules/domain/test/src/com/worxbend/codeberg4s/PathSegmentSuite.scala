package com.worxbend.codeberg4s

import com.worxbend.codeberg4s.miscellaneous.TemplateName

import munit.FunSuite

/** Unit tests for [[PathSegment]] helpers and trailing-slash handling in [[TemplateName]]. */
final class PathSegmentSuite extends FunSuite:

  test("hasTraversalSegment handles trailing slashes cleanly and still catches dot parts"):
    assert(!PathSegment.hasTraversalSegment("Global/"))
    assert(!PathSegment.hasTraversalSegment("/"))
    assert(!PathSegment.hasTraversalSegment("a/b/"))
    assert(PathSegment.hasTraversalSegment("a/./"))
    assert(PathSegment.hasTraversalSegment("a/../"))
    assert(PathSegment.hasTraversalSegment("a/."))
    assert(PathSegment.hasTraversalSegment("a/.."))

  test("TemplateName preserves a trailing slash while rejecting traversal segments before it"):
    assertEquals(TemplateName.from("Global/").map(_.value), Right("Global/"))
    assertEquals(TemplateName.from("/").map(_.value), Right("/"))
    assert(TemplateName.from("Global/./").isLeft)
    assert(TemplateName.from("Global/../").isLeft)

  test("split fast-paths slashless values and splits multi-segment values without dropping empty edges"):
    assertEquals(PathSegment.split("main"), List("main"))
    assertEquals(PathSegment.split("refs/heads/main"), List("refs", "heads", "main"))
    assertEquals(PathSegment.split("Global/"), List("Global", ""))

  test("segmentedExact preserves leading or trailing spaces while enforcing segment rules"):
    assertEquals(PathSegment.segmentedExact("filepath", " docs/a.md "), Right(" docs/a.md "))
    assert(PathSegment.segmentedExact("filepath", "").isLeft)
    assert(PathSegment.segmentedExact("filepath", "a/").isLeft)
    assert(PathSegment.segmentedExact("filepath", "/a").isLeft)
    assert(PathSegment.segmentedExact("filepath", "a//b").isLeft)
    assert(PathSegment.segmentedExact("filepath", "a/../b").isLeft)

  test("isTraversal and rejectTraversal refuse '.' and '..' only"):
    assert(PathSegment.isTraversal("."))
    assert(PathSegment.isTraversal(".."))
    assert(!PathSegment.isTraversal("..."))
    assert(PathSegment.rejectTraversal("field", ".").isLeft)
    assert(PathSegment.rejectTraversal("field", "..").isLeft)
    assertEquals(PathSegment.rejectTraversal("field", "main"), Right("main"))
