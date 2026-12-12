package com.worxbend.codeberg4s.core

import munit.FunSuite

import scala.collection.immutable.{ListMap, TreeMap}
import scala.concurrent.duration.DurationInt

final class CodebergResponseSuite extends FunSuite:

  test("a header is found case-insensitively, since the constructor lowercases the keys"):
    assertEquals(headers("x-request-id" -> "abc123").header("X-Request-Id"), Some("abc123"))

  test("a header stored under a mixed-case key is found whatever case the lookup uses"):
    // An HttpPort that hands names over as they arrived on HTTP/1.1 must get
    // the same answers as one that lowercased them; the constructor, not the
    // adapter, owns that.
    val response = headers("X-Request-Id" -> "abc123")

    assertEquals(response.header("x-request-id"), Some("abc123"))
    assertEquals(response.header("X-REQUEST-ID"), Some("abc123"))
    assertEquals(response.requestId, Some("abc123"))

  test("the stored keys themselves are lowercased, so a direct map lookup agrees with header"):
    assertEquals(headers("X-Total-Count" -> "42").headers, Map("x-total-count" -> List("42")))

  test("x-total-count and the Link header are read through mixed-case keys too"):
    val response = CodebergResponse(
      200,
      Map("X-Total-Count" -> List("1590"), "Link" -> List("<a?page=2>; rel=\"next\"")),
      ResponseBody.Empty,
    )

    assertEquals(response.totalCount, Some(1590))
    assertEquals(response.nextPage.map(_.value), Some(2))

  test("two keys differing only in case are one header, with every value kept"):
    val response = CodebergResponse(200, Map("Link" -> List("<a>"), "link" -> List("<b>")), ResponseBody.Empty)

    assertEquals(response.headers.get("link").map(_.sorted), Some(List("<a>", "<b>")))

  test("a header the instance did not send is absent"):
    assertEquals(headers().header("x-request-id"), None)

  test("a blank header value counts as absent"):
    assertEquals(headers("x-request-id" -> "   ").requestId, None)

  test("a header value is trimmed"):
    assertEquals(headers("x-request-id" -> " abc123 ").requestId, Some("abc123"))

  test("request-id access normalizes OWS while stored headers retain raw credential-edge input"):
    val raw      = " \t diagnostic-only-header-password \t "
    val response = headers("X-Request-Id" -> raw)
    assertEquals(response.headers.get("x-request-id"), Some(List(raw)))
    assertEquals(response.rawRequestId, Some(raw))
    assertEquals(response.requestId, Some("diagnostic-only-header-password"))
    assertEquals(response.header("X-Request-Id"), response.requestId)

  test("request-id access accepts values whose native adapter already removed OWS"):
    val response = headers("X-Request-Id" -> "diagnostic-only-header-password")
    assertEquals(response.requestId, Some("diagnostic-only-header-password"))

  test("only the first value of a repeated header is used"):
    val response = CodebergResponse(200, Map("x-total-count" -> List("42", "7")), ResponseBody.Empty)

    assertEquals(response.totalCount, Some(42))

  test("diagnostic request-id access retains the first raw value even when normalization would discard it"):
    val response = CodebergResponse(200, Map("X-Request-Id" -> List(" \t ", "second-id")), ResponseBody.Empty)
    assertEquals(response.rawRequestId, Some(" \t "))
    assertEquals(response.requestId, None)
    assertEquals(headers().rawRequestId, None)

  test("x-total-count is parsed when the instance sends it"):
    assertEquals(headers("x-total-count" -> "42").totalCount, Some(42))

  test("a missing x-total-count is unknown, not zero and not an error"):
    assertEquals(headers().totalCount, None)

  test("a malformed x-total-count is absent, not an error"):
    assertEquals(headers("x-total-count" -> "many").totalCount, None)
    assertEquals(headers("x-total-count" -> "4 2").totalCount, None)
    assertEquals(headers("x-total-count" -> "9999999999999").totalCount, None)

  test("a negative x-total-count is rejected"):
    assertEquals(headers("x-total-count" -> "-1").totalCount, None)

  test("Retry-After is read as delta-seconds"):
    assertEquals(headers("retry-after" -> "5").retryAfter, Some(5.seconds))

  test("a Retry-After of zero is honoured as no wait at all"):
    assertEquals(headers("retry-after" -> "0").retryAfter, Some(0.seconds))

  test("a Retry-After too large for an Int saturates at Int.MaxValue seconds, as RFC 9111 requires"):
    assertEquals(headers("retry-after" -> "99999999999").retryAfter, Some(Int.MaxValue.seconds))

  test("a negative Retry-After is rejected"):
    assertEquals(headers("retry-after" -> "-5").retryAfter, None)

  test("a fractional Retry-After is rejected"):
    assertEquals(headers("retry-after" -> "1.5").retryAfter, None)

  test("the HTTP-date form of Retry-After is treated as absent"):
    assertEquals(headers("retry-after" -> "Wed, 21 Oct 2015 07:28:00 GMT").retryAfter, None)

  test("a missing Retry-After is absent"):
    assertEquals(headers().retryAfter, None)

  test("x-total-count and Retry-After take ASCII digits only, without a sign"):
    List("+5", "-0", "٣", "١٢", "５").foreach: value =>
      assertEquals(headers("x-total-count" -> value).totalCount, None, value)
      assertEquals(headers("retry-after" -> value).retryAfter, None, value)
    assertEquals(headers("x-total-count" -> "5").totalCount, Some(5))
    assertEquals(headers("retry-after" -> "5").retryAfter, Some(5.seconds))

  test("x-request-id is exposed as the correlation id"):
    assertEquals(headers("x-request-id" -> "abc123").requestId, Some("abc123"))

  test("already lowercase header maps are reused directly while non-ASCII uppercase keys are still normalized"):
    val rawLower = Map("x-request-id" -> List("abc123"), "x-total-count" -> List("7"))
    val response = CodebergResponse(200, rawLower, ResponseBody.Empty)
    assert(response.headers.eq(rawLower))

    val nonAscii = CodebergResponse(200, Map("X-CafÉ" -> List("espresso")), ResponseBody.Empty)
    assertEquals(nonAscii.headers, Map("x-café" -> List("espresso")))
    assertEquals(nonAscii.header("x-café"), Some("espresso"))
    assertEquals(nonAscii.header("x-cafÉ"), Some("espresso"))
    assertEquals(nonAscii.header("X-CAFÉ"), Some("espresso"))

    val nonAsciiLower = Map("x-café" -> List("espresso"))
    val reused        = CodebergResponse(200, nonAsciiLower, ResponseBody.Empty)
    assert(reused.headers.eq(nonAsciiLower))
    assertEquals(reused.header("x-café"), Some("espresso"))
    assertEquals(reused.header("X-CAFÉ"), Some("espresso"))

    val nonAsciiTailUpper = CodebergResponse(200, Map("x-cafÉ" -> List("espresso")), ResponseBody.Empty)
    assertEquals(nonAsciiTailUpper.headers, Map("x-café" -> List("espresso")))
    assertEquals(nonAsciiTailUpper.header("x-cafÉ"), Some("espresso"))

  test("slow-path lowercasing returns a TreeMap and preserves multi-value order across case variants"):
    val raw      = Map(
      "X-Aa" -> List("1"),
      "x-aa" -> List("2"),
      "X-Bb" -> List("3"),
      "X-Cc" -> List("4"),
      "X-Dd" -> List("5"),
      "X-Ee" -> List("6"),
    )
    val response = CodebergResponse(200, raw, ResponseBody.Empty)
    assert(response.headers.match
      case _: TreeMap[?, ?] => true
      case _                => false)
    assertEquals(response.headers.get("x-aa").map(_.sorted), Some(List("1", "2")))
    assertEquals(response.headers.size, 5)

  test("slow-path lowercasing preserves exact multi-value order across case variants and empty value lists"):
    val raw      = ListMap(
      "X-Link"   -> List("<a>", "<b>"),
      "x-link"   -> List("<c>", "<d>"),
      "X-Single" -> List("only"),
      "X-Empty"  -> Nil,
    )
    val response = CodebergResponse(200, raw, ResponseBody.Empty)
    assertEquals(response.headers.get("x-link"), Some(List("<a>", "<b>", "<c>", "<d>")))
    assertEquals(response.headers.get("x-single"), Some(List("only")))
    assertEquals(response.headers.get("x-empty"), Some(Nil))
    assertEquals(
      CodebergResponse.groupHeaders(Iterator.empty[(String, List[String])])(_._1, (_, existing) => existing),
      TreeMap.empty[String, List[String]],
    )

  test("normalizeHeaderName reuses lowercase ASCII strings and folds ASCII and non-ASCII case"):
    val lowerAscii = "x-request-id"
    assert(CodebergResponse.normalizeHeaderName(lowerAscii).eq(lowerAscii))
    assertEquals(CodebergResponse.normalizeHeaderName("X-Request-Id"), "x-request-id")
    assertEquals(CodebergResponse.normalizeHeaderName("x-café"), "x-café")
    assertEquals(CodebergResponse.normalizeHeaderName("X-CafÉ"), "x-café")

  test("links short-circuits on absent or empty Link header values and joins multiple Link values"):
    val absent = CodebergResponse(200, Map.empty, ResponseBody.Empty)
    val empty  = CodebergResponse(200, Map("link" -> Nil), ResponseBody.Empty)
    val multi  = CodebergResponse(
      200,
      Map("link" -> List("<a?page=2>; rel=\"next\"", "<a?page=9>; rel=\"last\"")),
      ResponseBody.Empty,
    )

    assertEquals(absent.links, Map.empty[String, String])
    assertEquals(empty.links, Map.empty[String, String])
    assertEquals(multi.links, Map("next" -> "a?page=2", "last" -> "a?page=9"))

  test("toString masks sensitive headers across apply and direct construction while preserving status and body"):
    val sensitiveEntries = Map(
      "Set-Cookie"          -> List("s1=secret-cookie-1", "s2=secret-cookie-2"),
      "Authorization"       -> List("token secret-auth"),
      "Proxy-Authorization" -> List("Basic secret-proxy"),
      "Cookie"              -> List("session=secret-session"),
      "Sudo"                -> List("secret-sudo-user"),
      "X-Forgejo-OTP"       -> List("secret-forgejo-otp"),
      "X-Gitea-OTP"         -> List("secret-gitea-otp"),
      "X-Request-Id"        -> List("req-99"),
    )
    val secrets          = List(
      "secret-cookie-1",
      "secret-cookie-2",
      "secret-auth",
      "secret-proxy",
      "secret-session",
      "secret-sudo-user",
      "secret-forgejo-otp",
      "secret-gitea-otp",
      "secret-body-payload",
    )
    val body             = ResponseBody.utf8("secret-body-payload")
    val normalized       = CodebergResponse(200, sensitiveEntries, body)
    val unnormalized     = new CodebergResponse(200, sensitiveEntries, body)

    List(normalized.toString, unnormalized.toString).foreach: rendered =>
      assert(rendered.startsWith("CodebergResponse(200,"), rendered)
      assert(rendered.contains("req-99"), rendered)
      assert(rendered.contains(body.toString), rendered)
      assert(rendered.contains(Redaction.Mask), rendered)
      secrets.foreach(secret => assert(!rendered.contains(secret), s"secret leaked in: $rendered"))

    assert(normalized.toString.contains(s"set-cookie -> List(${Redaction.Mask}, ${Redaction.Mask})"))
    assert(unnormalized.toString.contains(s"Set-Cookie -> List(${Redaction.Mask}, ${Redaction.Mask})"))

  private def headers(entries: (String, String)*): CodebergResponse =
    CodebergResponse(200, entries.map((name, value) => (name, List(value))).toMap, ResponseBody.Empty)
