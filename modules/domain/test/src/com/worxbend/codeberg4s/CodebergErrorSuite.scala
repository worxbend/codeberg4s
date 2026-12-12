package com.worxbend.codeberg4s

import com.worxbend.codeberg4s.auth.ApiToken
import com.worxbend.codeberg4s.auth.Auth
import com.worxbend.codeberg4s.paging.PageParams

import munit.FunSuite

import scala.concurrent.duration.DurationInt

final class CodebergErrorSuite extends FunSuite:

  private val Context: CallContext = CallContext(
    operation  = "issues.list",
    method     = HttpMethod.Get,
    uri        = "https://codeberg.org/api/v1/repos/forgejo/forgejo",
    requestId  = Some("req-42"),
    durationMs = 12L,
  )

  /** How `Context` renders, spelled out from the renderer's format rather than produced by it. */
  private val RenderedContext: String =
    "issues.list GET https://codeberg.org/api/v1/repos/forgejo/forgejo [request-id req-42] after 12ms"

  test("describe names the operation, the method and the redacted uri"):
    val error: CodebergError = CodebergError.Transport(Context, TransportCause.Timeout("read timed out"))

    assertEquals(error.describe, s"$RenderedContext transport failure: timed out (read timed out)")

  test("describe reports the status and the server message of an api failure"):
    val body                 = ApiErrorBody(Some("repository does not exist"), None, Nil)
    val error: CodebergError = CodebergError.Api(Context, 404, body, None)

    assertEquals(error.describe, s"$RenderedContext responded 404: repository does not exist")

  test("describe reports the Retry-After the server asked for"):
    val error: CodebergError = CodebergError.Api(Context, 429, ApiErrorBody.Empty, Some(30.seconds))

    assertEquals(error.describe, s"$RenderedContext responded 429: no message from the server; retry after 30s")

  test("describe says nothing about waiting when the server sent no usable Retry-After"):
    val error: CodebergError = CodebergError.Api(Context, 429, ApiErrorBody.Empty, None)

    assert(!error.describe.contains("retry after"), error.describe)

  test("describe copes with an api failure that carried no message"):
    val error: CodebergError = CodebergError.Api(Context, 500, ApiErrorBody.Empty, None)

    assertEquals(error.describe, s"$RenderedContext responded 500: no message from the server")

  test("describe lists the per-field errors of a validation response"):
    val body                 = ApiErrorBody(Some("invalid"), None, List("title is required", "body is too long"))
    val error: CodebergError = CodebergError.Api(Context, 422, body, None)

    assert(error.describe.contains("title is required"), error.describe)
    assert(error.describe.contains("body is too long"), error.describe)

  test("describe shows at most eight per-field errors and counts the rest"):
    val errors               = (1 to 10).toList.map(index => s"field $index is required")
    val error: CodebergError = CodebergError.Api(Context, 422, ApiErrorBody(Some("invalid"), None, errors), None)
    val shown                = errors.take(8).mkString("; ")

    assertEquals(error.describe, s"$RenderedContext responded 422: invalid ($shown; and 2 more)")

  test("describe bounds an oversized body snippet at MaxSnippetLength"):
    val oversized            = "x".repeat(CodebergError.MaxSnippetLength * 3)
    val error: CodebergError =
      CodebergError.DecodingFailed(Context, oversized, JsonPath.of("items"), "expected an array")
    val described            = error.describe

    assert(described.contains("x".repeat(CodebergError.MaxSnippetLength)), "the snippet should survive up to the bound")
    assert(!described.contains("x".repeat(CodebergError.MaxSnippetLength + 1)), "the snippet should be truncated")
    assert(described.contains("..."), described)

  test("describe reports where decoding failed"):
    val error: CodebergError =
      CodebergError.DecodingFailed(Context, "{}", JsonPath.of("owner", "login"), "expected a string")

    assertEquals(error.describe, RenderedContext + " could not decode $.owner.login: expected a string; body was {}")

  test("describe of a validation failure names the field"):
    val error: CodebergError = ValidationError("pageSize", "must be between 1 and 50")

    assertEquals(error.describe, "invalid pageSize: must be between 1 and 50")

  test("a smart constructor and a remote call share one for-comprehension"):
    // The reason Validation is a case of CodebergError at all: without it the
    // two Eithers below have unrelated left types and cannot be sequenced.
    def remoteCall(owner: Owner): Either[CodebergError, String] =
      Right(s"$owner answered")

    val sequenced: Either[CodebergError, String] =
      for
        owner  <- Owner.from("forgejo")
        answer <- remoteCall(owner)
      yield answer

    assertEquals(sequenced, Right("forgejo answered"))

  test("a rejected argument stops that comprehension with the validation failure"):
    def remoteCall(owner: Owner): Either[CodebergError, String] =
      Right(s"$owner answered")

    val sequenced: Either[CodebergError, String] =
      for
        owner  <- Owner.from("forgejo/forgejo")
        answer <- remoteCall(owner)
      yield answer

    assertEquals(sequenced, Left(ValidationError("owner", "must not contain a slash")))

  test("describe of exhausted retries keeps the last failure"):
    val last: CodebergError  = CodebergError.Transport(Context, TransportCause.Dns("no such host"))
    val error: CodebergError = CodebergError.RetriesExhausted(Context, 3, last)

    assertEquals(
      error.describe,
      s"$RenderedContext gave up after 3 attempts; last failure: " +
        s"$RenderedContext transport failure: name resolution failed (no such host)",
    )

  test("describe of a truncated walk says where to resume"):
    val error: CodebergError = CodebergError.WalkTruncated(3, PageParams.First)
    val page                 = PageParams.First.page.value
    val size                 = PageParams.First.size.value

    assertEquals(
      error.describe,
      s"page walk stopped after 3 pages with more pages still offered; resume at page $page with limit $size",
    )

  test("describe never leaks a token that reached the error through the config"):
    val secret               = "cb-0123456789-super-secret"
    val config               = CodebergConfig(Auth.Token(token(secret)))
    val body                 = ApiErrorBody(Some(s"rejected credentials ${config.auth}"), None, Nil)
    val error: CodebergError =
      CodebergError.Api(Context.copy(uri = s"${config.baseUri.value}/repos/forgejo/forgejo"), 401, body, None)
    val described            = error.describe

    assert(!described.contains(secret), "describe leaked the token")
    assert(described.contains(ApiToken.Redacted), described)

  test("describe bounds oversized Validation field and CallContext operation"):
    val oversized = "x" * (CodebergError.MaxSnippetLength + 500)
    val valErr    = CodebergError.Validation(oversized, "bad")
    val apiErr    = CodebergError.Api(Context.copy(operation = oversized), 500, ApiErrorBody.Empty, None)

    assert(!valErr.describe.contains(oversized), valErr.describe)
    assert(valErr.describe.startsWith(s"invalid ${"x" * CodebergError.MaxSnippetLength}...: bad"), valErr.describe)
    assert(!apiErr.describe.contains(oversized), apiErr.describe)
    assert(apiErr.describe.startsWith(s"${"x" * CodebergError.MaxSnippetLength}... GET "), apiErr.describe)

  test("describe does not split a UTF-16 surrogate pair at MaxSnippetLength"):
    val prefix = "x" * (CodebergError.MaxSnippetLength - 1)
    val err    = CodebergError.Validation(prefix + "😀tail", "bad")

    assertEquals(err.describe, s"invalid $prefix...: bad")

  private def token(value: String): ApiToken =
    ApiToken.from(value) match
      case Right(parsed) => parsed
      case Left(error)   => fail(s"invalid token in test setup: ${error.message}")
