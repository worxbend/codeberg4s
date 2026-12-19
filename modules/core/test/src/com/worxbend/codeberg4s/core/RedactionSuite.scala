package com.worxbend.codeberg4s.core

import munit.FunSuite

import java.lang.StringBuilder as JStringBuilder

final class RedactionSuite extends FunSuite:

  private val base: String = "https://codeberg.org/api/v1"

  test("a token query parameter never reaches the rendered uri"):
    val rendered = Redaction.uri(base, List("repos"), List("token" -> "s3cret-token"))

    assertEquals(rendered, s"$base/repos?token=***")
    assert(!rendered.contains("s3cret-token"))

  test("every spelling of a credential query parameter is masked"):
    val query    = List("access_token" -> "a", "private_token" -> "b", "password" -> "c", "sudo" -> "root")
    val rendered = Redaction.uri(base, Nil, query)

    assertEquals(rendered, s"$base?access_token=***&private_token=***&password=***&sudo=***")

  test("a credential parameter is matched case-insensitively"):
    assertEquals(Redaction.uri(base, Nil, List("Token" -> "s3cret")), s"$base?Token=***")

  test("an ordinary query value is percent-encoded"):
    assertEquals(Redaction.uri(base, Nil, List("q" -> "needs triage")), s"$base?q=needs%20triage")

  test("query parameters keep their order and a repeated key survives"):
    val query = List("state" -> "open", "labels" -> "bug", "labels" -> "ux")

    assertEquals(Redaction.uri(base, Nil, query), s"$base?state=open&labels=bug&labels=ux")

  test("a path segment is percent-encoded"):
    assertEquals(Redaction.uri(base, List("repos", "my repo"), Nil), s"$base/repos/my%20repo")

  test("a slash inside a segment is encoded and cannot forge a path"):
    assertEquals(Redaction.uri(base, List("repos", "owner/other"), Nil), s"$base/repos/owner%2Fother")

  test("a non-ascii segment is encoded as its utf-8 octets"):
    assertEquals(Redaction.uri(base, List("ä"), Nil), s"$base/%C3%A4")

  test("unreserved characters survive untouched"):
    assertEquals(Redaction.uri(base, List("a-b_c.d~e9"), Nil), s"$base/a-b_c.d~e9")

  test("no path and no query renders the base uri alone"):
    assertEquals(Redaction.uri(base, Nil, Nil), base)

  test("user information in the base uri never reaches the rendered uri"):
    val rendered = Redaction.uri("https://user:hunter2@forge.example/api/v1", List("repos"), Nil)

    assertEquals(rendered, "https://forge.example/api/v1/repos")
    assert(!rendered.contains("hunter2"), s"the password survived in: $rendered")

  test("user information ends at the last '@' of the authority, so an '@' in the password is stripped too"):
    val rendered = Redaction.uri("https://u:p@ss@forge.example/api/v1", Nil, Nil)

    assertEquals(rendered, "https://forge.example/api/v1")
    assert(!rendered.contains("ss@"), s"part of the password survived in: $rendered")

  test("a '?' or '#' inside the password cannot hide the user information"):
    List("https://u:p?ss@forge.example/api/v1", "https://u:p#ss@forge.example/api/v1").foreach: baseUri =>
      val rendered = Redaction.uri(baseUri, Nil, Nil)

      assertEquals(rendered, "https://forge.example/api/v1")
      List("p?ss", "p#ss", "u:").foreach: secret =>
        assert(!rendered.contains(secret), s"'$secret' survived in: $rendered")

  test("an '@' in a path segment of the base uri is not mistaken for user information"):
    assertEquals(Redaction.uri("https://forge.example/api/v1/@me", Nil, Nil), "https://forge.example/api/v1/@me")

  test("a base uri without a scheme separator has no authority to trim and is kept verbatim"):
    assertEquals(Redaction.uri("forge.example/api", Nil, Nil), "forge.example/api")

  test("a query already on the base uri is dropped rather than rendered"):
    assertEquals(Redaction.uri(s"$base?token=s3cret", List("repos"), Nil), s"$base/repos")

  test("a fragment already on the base uri is dropped rather than rendered"):
    assertEquals(Redaction.uri(s"$base#frag", Nil, Nil), base)

  test("an authorization header is masked"):
    val masked = Redaction.headers(List("authorization" -> "token s3cret", "accept" -> "application/json"))

    assertEquals(masked, List("authorization" -> "***", "accept" -> "application/json"))

  test("a credential header is matched case-insensitively"):
    assertEquals(Redaction.headers(List("Authorization" -> "token s3cret")), List("Authorization" -> "***"))

  test("cookies are masked too"):
    assertEquals(Redaction.headers(List("cookie" -> "i_like_gitea=abc")), List("cookie" -> "***"))

  test("the sensitive name sets are pinned"):
    assertEquals(
      Redaction.SensitiveHeaders,
      Set("authorization", "proxy-authorization", "cookie", "set-cookie", "sudo", "x-forgejo-otp", "x-gitea-otp")
    )
    assertEquals(
      Redaction.SensitiveQueryParameters,
      Set("token", "access_token", "private_token", "password", "sudo")
    )

  test("the proxy-authorization and set-cookie headers are masked"):
    val sent =
      List("Proxy-Authorization" -> "Basic s3cret", "Set-Cookie" -> "i_like_gitea=abc", "Accept" -> "text/plain")

    assertEquals(
      Redaction.headers(sent),
      List("Proxy-Authorization" -> Redaction.Mask, "Set-Cookie" -> Redaction.Mask, "Accept" -> "text/plain")
    )

  test("the sudo and one-time-password headers are masked"):
    val sent   =
      List("Sudo" -> "root", "X-Forgejo-OTP" -> "123456", "X-GITEA-OTP" -> "654321", "Accept" -> "application/json")
    val masked = Redaction.headers(sent)

    assertEquals(
      masked,
      List(
        "Sudo"          -> Redaction.Mask,
        "X-Forgejo-OTP" -> Redaction.Mask,
        "X-GITEA-OTP"   -> Redaction.Mask,
        "Accept"        -> "application/json"
      )
    )

  test("pathless-authority base uris strip userinfo, query, and fragment"):
    assertEquals(Redaction.uri("https://forge.example", List("repos"), Nil), "https://forge.example/repos")
    assertEquals(
      Redaction.uri("https://user:hunter2@forge.example", List("repos"), Nil),
      "https://forge.example/repos",
    )
    assertEquals(
      Redaction.uri("https://user:hunter2@forge.example?token=s3cret", List("repos"), Nil),
      "https://forge.example/repos",
    )
    assertEquals(Redaction.uri("https://forge.example#frag", Nil, Nil), "https://forge.example")
    assertEquals(Redaction.uri("https://forge.example?x=a@b", Nil, Nil), "https://b")

  test("appendSafeBase truncates malformed '?' or '#' appearing before '://' without leaking credentials"):
    List(
      "https?://user:hunter2@forge.example/api/v1"  -> "https",
      "https#frag://user:hunter2@forge.example/api" -> "https",
      "?://user:hunter2@forge.example"              -> "",
      "#://user:hunter2@forge.example"              -> "",
      "?//user:hunter2@forge.example/api/v1"        -> "",
      "#//user:hunter2@forge.example/api/v1"        -> "",
    ).foreach: (malformed, expected) =>
      val builder = JStringBuilder()
      Redaction.appendSafeBase(builder, malformed)
      val safe    = builder.toString
      assertEquals(safe, expected)
      assert(!safe.contains("hunter2"), s"credential leaked in: $safe")

  test("scheme-relative base uris strip userinfo while preserving path '@' segments"):
    val cases = List(
      "//user:hunter2@forge.example/api/v1"            -> "//forge.example/api/v1",
      "//u:p?ss@forge.example/api/v1"                  -> "//forge.example/api/v1",
      "//u:p#ss@forge.example/api/v1"                  -> "//forge.example/api/v1",
      "//u:p@ss@forge.example/api/v1"                  -> "//forge.example/api/v1",
      "  //user:hunter2@forge.example/api/v1"          -> "  //forge.example/api/v1",
      "//user:hunter2@forge.example?token=s3cret#frag" -> "//forge.example",
      "//user:hunter2@https://forge.example/api/v1"    -> "//https://forge.example/api/v1",
      "//forge.example/api/v1/@me"                     -> "//forge.example/api/v1/@me",
      "///@me"                                         -> "///@me",
    )
    cases.foreach: (baseUri, expected) =>
      val rendered = Redaction.uri(baseUri, Nil, Nil)
      assertEquals(rendered, expected, s"baseUri: $baseUri")
      List("hunter2", "p?ss", "p#ss", "ss@", "s3cret", "frag").foreach: secret =>
        assert(!rendered.contains(secret), s"'$secret' survived in: $rendered")

  test("scheme-relative base uris prefixed with controls, Unicode space separators, or BOM strip userinfo"):
    val prefixes = List(
      "\u0000",
      "\u0001",
      "\u001f",
      "\u007f",
      "\u0085",
      "\u009f",
      "\u00a0",
      "\u2003",
      "\u202f",
      "\u3000",
      "\ufeff",
      "\ufeff\u0000\u00a0\u2003 ",
    )
    prefixes.foreach: prefix =>
      val rendered = Redaction.uri(s"$prefix//user:hunter2@forge.example/api/v1", List("repos"), Nil)
      assertEquals(rendered, s"$prefix//forge.example/api/v1/repos")
      assert(!rendered.contains("hunter2"), s"credential leaked for prefix ${prefix.map(_.toInt)}: $rendered")

  test("isSensitiveHeader matches all sensitive headers case-insensitively and rejects ordinary headers"):
    val sensitive = List(
      "Set-Cookie",
      "Authorization",
      "Proxy-Authorization",
      "Cookie",
      "Sudo",
      "X-Forgejo-OTP",
      "X-Gitea-OTP",
    )
    sensitive.foreach(name => assert(Redaction.isSensitiveHeader(name), s"expected sensitive header: $name"))
    List("Accept", "Content-Type", "X-Request-Id", "Link").foreach: name =>
      assert(!Redaction.isSensitiveHeader(name), s"expected non-sensitive header: $name")

  test("queryParameters masks every sensitive query parameter case-insensitively while preserving order"):
    val query = List(
      "state"         -> "open",
      "token"         -> "tok-1",
      "access_token"  -> "tok-2",
      "private_token" -> "tok-3",
      "password"      -> "pw-1",
      "Sudo"          -> "admin",
      "page"          -> "2",
    )

    assertEquals(
      Redaction.queryParameters(query),
      List(
        "state"         -> "open",
        "token"         -> Redaction.Mask,
        "access_token"  -> Redaction.Mask,
        "private_token" -> Redaction.Mask,
        "password"      -> Redaction.Mask,
        "Sudo"          -> Redaction.Mask,
        "page"          -> "2",
      ),
    )

  test("headerMap masks all sensitive headers case-insensitively and preserves value counts and ordinary headers"):
    val raw = Map(
      "Set-Cookie"          -> List("cookie-a=1", "cookie-b=2"),
      "Authorization"       -> List("token auth-val"),
      "Proxy-Authorization" -> List("Basic proxy-val"),
      "Cookie"              -> List("session=xyz"),
      "Sudo"                -> List("impersonated"),
      "X-Forgejo-OTP"       -> List("111222"),
      "X-Gitea-OTP"         -> List(),
      "X-Request-Id"        -> List("req-42"),
    )

    assertEquals(
      Redaction.headerMap(raw),
      Map(
        "Set-Cookie"          -> List(Redaction.Mask, Redaction.Mask),
        "Authorization"       -> List(Redaction.Mask),
        "Proxy-Authorization" -> List(Redaction.Mask),
        "Cookie"              -> List(Redaction.Mask),
        "Sudo"                -> List(Redaction.Mask),
        "X-Forgejo-OTP"       -> List(Redaction.Mask),
        "X-Gitea-OTP"         -> Nil,
        "X-Request-Id"        -> List("req-42"),
      ),
    )
