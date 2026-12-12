package com.worxbend.codeberg4s.repositories.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.repositories.RepositoryContent

import munit.FunSuite

/** What the contents endpoint says when the body is a shape it does not have.
  *
  * `RepositoryContentDto` is the one reader in this module that decides by JSON kind rather than by a discriminator
  * field, so "neither an object nor an array" is a real outcome and not a defensive branch. Its message is the only
  * thing a bug report will carry — the pipeline adds a bounded body excerpt, but the excerpt of a body that is `false`
  * says nothing — so each shape has to be named as what it actually is. A shape name that collapsed the shapes into one
  * wording would still pass a test that only checked the failure path, which is why these assert the message verbatim.
  */
final class RepositoryContentShapesSuite extends FunSuite:

  /** The invariant half of the message; only the shape after it varies. */
  private val Preamble: String = "expected a contents object or an array of them, got "

  test("a body that is the JSON literal null is named as null"):
    assertEquals(message("null"), s"${Preamble}null")

  test("a body that is a JSON string is named as a string"):
    assertEquals(message(""""README.md""""), s"${Preamble}a string")

  test("a body that is a JSON number is named as a number"):
    assertEquals(message("42"), s"${Preamble}a number")

  test("a body that is JSON true is named as a boolean"):
    assertEquals(message("true"), s"${Preamble}a boolean")

  test("a body that is JSON false is named as a boolean, not confused with absence"):
    assertEquals(message("false"), s"${Preamble}a boolean")

  test("the JSON reader blames the first non-object member, not the whole array"):
    assertEquals(failure("[1, 2, 3]").path.render, "$[0]")

  test("the JSON reader keeps a non-object member's index after valid entries"):
    val body = """[{"name": "a", "path": "a", "sha": "abcdef12", "type": "file"}, "not an entry"]"""

    assertEquals(failure(body).path.render, "$[1]")

  test("non-container whole-body shapes remain root failures"):
    List("null", "42", "true", """"README.md"""").foreach: body =>
      assertEquals(failure(body).path.render, "$", s"wrong path for $body")

  test("public fromJson remains an infallible Unexpected projection for malformed arrays"):
    val value                           = Json.parse("[{}, null, 7]").fold(problem => fail(problem.message), identity)
    val projected: RepositoryContentDto = RepositoryContentDto.fromJson(value)

    assertEquals(projected, RepositoryContentDto.Unexpected("an array holding a value that is not an object"))
    assertEquals(projected.toDomain.swap.toOption.map(_.path.render), Some("$"))
    assertEquals(
      projected.toDomain.swap.toOption.map(_.message),
      Some(s"${Preamble}an array holding a value that is not an object"),
    )

  test("public fromJson still projects null as Unexpected with a root conversion failure"):
    val projected: RepositoryContentDto = RepositoryContentDto.fromJson(JsonValue.Null)
    assertEquals(projected, RepositoryContentDto.Unexpected("null"))
    assertEquals(projected.toDomain.swap.toOption.map(_.path.render), Some("$"))

  test("the first unconvertible entry of a directory is the one reported, and a later one does not replace it"):
    val body =
      """[
        |  {"name": "a", "sha": "abcdef12", "type": "file"},
        |  {"name": "b", "path": "b", "sha": "abcdef12", "type": "dir"},
        |  {"name": "c", "path": "c", "type": "file"}
        |]""".stripMargin

    assertEquals(failure(body).path.render, "$[0].path")
    assertEquals(failure(body).message, "required field 'path' is missing, null, or not of the expected JSON kind")

  test("a directory whose entries all convert is not a failure at all"):
    val body = """[{"name": "a", "path": "a", "sha": "abcdef12", "type": "file"}]"""

    convert(body) match
      case Right(RepositoryContent.Directory(entries)) =>
        assertEquals(entries.map(_.meta.name), Vector("a"))
        assertEquals(entries.map(_.meta.path.value), Vector("a"))
        assertEquals(entries.map(_.meta.sha.value), Vector("abcdef12"))
      case other                                       => fail(s"expected a decoded directory listing, got $other")

  test("public fromJson projects empty and valid JsonValue.Arr into Listing"):
    val emptyProjected = RepositoryContentDto.fromJson(JsonValue.Arr(Vector.empty))
    assertEquals(emptyProjected, RepositoryContentDto.Listing(Vector.empty))
    assertEquals(emptyProjected.toDomain, Right(RepositoryContent.Directory(Vector.empty)))

    val validValue     = Json
      .parse("""[{"name": "a", "path": "a", "sha": "abcdef12", "type": "file"}]""")
      .fold(problem => fail(problem.message), identity)
    val validProjected = RepositoryContentDto.fromJson(validValue)
    validProjected.toDomain match
      case Right(RepositoryContent.Directory(entries)) =>
        assertEquals(entries.map(_.meta.name), Vector("a"))
        assertEquals(entries.map(_.meta.path.value), Vector("a"))
        assertEquals(entries.map(_.meta.sha.value), Vector("abcdef12"))
      case other => fail(s"expected a decoded directory listing from fromJson, got $other")

  private def convert(body: String): Either[DecodeFailure, RepositoryContent] =
    Json.decode[RepositoryContentDto](body).flatMap(_.toDomain)

  private def failure(body: String): DecodeFailure =
    convert(body) match
      case Left(problem) => problem
      case Right(value)  => fail(s"expected a failure, decoded $value")

  private def message(body: String): String =
    failure(body).message
