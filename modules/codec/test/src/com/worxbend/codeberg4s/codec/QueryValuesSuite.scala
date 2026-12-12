package com.worxbend.codeberg4s.codec

import munit.FunSuite

/** Direct unit tests for [[QueryValues]]. */
final class QueryValuesSuite extends FunSuite:

  test("commaJoined handles empty, single, and multi-element vectors"):
    assertEquals(QueryValues.commaJoined(Vector.empty[String])(identity), "")
    assertEquals(QueryValues.commaJoined(Vector("only"))(identity), "only")
    assertEquals(QueryValues.commaJoined(Vector("a", "bc", "def"))(identity), "a,bc,def")
    assertEquals(QueryValues.commaJoined(Vector("", "", ""))(identity), ",,")

  test("appendCommaJoined omits empty vectors and emits joined values otherwise"):
    val builder = List.newBuilder[(String, String)]
    QueryValues.appendCommaJoined(builder, "empty", Vector.empty[Int])(_.toString)
    QueryValues.appendCommaJoined(builder, "one", Vector(1))(_.toString)
    QueryValues.appendCommaJoined(builder, "many", Vector(10, 20, 30))(_.toString)
    assertEquals(builder.result(), List("one" -> "1", "many" -> "10,20,30"))

  test("appendRepeated emits one pair per element in caller order"):
    val builder = List.newBuilder[(String, String)]
    QueryValues.appendRepeated(builder, "empty", Vector.empty[String])(identity)
    QueryValues.appendRepeated(builder, "labels", Vector(1L, 2L, 3L))(_.toString)
    assertEquals(builder.result(), List("labels" -> "1", "labels" -> "2", "labels" -> "3"))
