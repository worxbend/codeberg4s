package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.syntax.discard

import munit.FunSuite

import scala.collection.mutable.ListBuffer

/** Direct unit tests for [[QueryValues]]. */
final class QueryValuesSuite extends FunSuite:

  test("commaJoined handles empty, single, and multi-element vectors"):
    assertEquals(QueryValues.commaJoined(Vector.empty[String])(identity), "")
    assertEquals(QueryValues.commaJoined(Vector("only"))(identity), "only")
    assertEquals(QueryValues.commaJoined(Vector("a", "bc", "def"))(identity), "a,bc,def")
    assertEquals(QueryValues.commaJoined(Vector("", "", ""))(identity), ",,")

  test("commaJoined invokes extract once per element in order"):
    val emptyCalls = ListBuffer.empty[Int]
    assertEquals(
      QueryValues.commaJoined(Vector.empty[Int]): element =>
        emptyCalls.addOne(element).discard
        element.toString
      ,
      "",
    )
    assertEquals(emptyCalls.toList, Nil)

    val singleCalls = ListBuffer.empty[Int]
    assertEquals(
      QueryValues.commaJoined(Vector(7)): element =>
        singleCalls.addOne(element).discard
        element.toString
      ,
      "7",
    )
    assertEquals(singleCalls.toList, List(7))

    val multiCalls = ListBuffer.empty[Int]
    val joined     = QueryValues.commaJoined(Vector(1, 2, 3, 4)): element =>
      multiCalls.addOne(element).discard
      s"v$element"
    assertEquals(joined, "v1,v2,v3,v4")
    assertEquals(multiCalls.toList, List(1, 2, 3, 4))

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
