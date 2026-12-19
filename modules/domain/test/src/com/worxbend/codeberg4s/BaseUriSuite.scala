package com.worxbend.codeberg4s

import munit.FunSuite

final class BaseUriSuite extends FunSuite:

  test("accepts an https api root"):
    assertEquals(value(BaseUri.from("https://codeberg.org/api/v1")), Some("https://codeberg.org/api/v1"))

  test("accepts a plain http root, for a local instance"):
    assertEquals(value(BaseUri.from("http://localhost:3000/api/v1")), Some("http://localhost:3000/api/v1"))

  test("removes trailing slashes"):
    assertEquals(value(BaseUri.from("https://codeberg.org/api/v1///")), Some("https://codeberg.org/api/v1"))

  test("trims surrounding whitespace"):
    assertEquals(value(BaseUri.from("  https://codeberg.org/api/v1  ")), Some("https://codeberg.org/api/v1"))

  test("rejects a blank value"):
    assertEquals(field(BaseUri.from("   ")), Some("baseUri"))

  test("rejects a scheme this library cannot speak"):
    assertEquals(field(BaseUri.from("ftp://codeberg.org")), Some("baseUri"))

  test("rejects a relative uri"):
    assertEquals(field(BaseUri.from("codeberg.org/api/v1")), Some("baseUri"))

  test("rejects a scheme with no host"):
    assertEquals(field(BaseUri.from("https://")), Some("baseUri"))

  test("rejects an empty authority before the path"):
    assertEquals(BaseUri.from("https:///api/v1"), Left(ValidationError("baseUri", HostMessage)))

  test("rejects a port with no host"):
    assertEquals(BaseUri.from("http://:3000/api/v1"), Left(ValidationError("baseUri", HostMessage)))

  test("rejects a whitespace-only host or whitespace before a port"):
    assertEquals(BaseUri.from("https:// /api/v1"), Left(ValidationError("baseUri", HostMessage)))
    assertEquals(BaseUri.from("https://   /"), Left(ValidationError("baseUri", HostMessage)))
    assertEquals(BaseUri.from("https://\u2003/api/v1"), Left(ValidationError("baseUri", HostMessage)))
    assertEquals(BaseUri.from("https://\u00a0/api/v1"), Left(ValidationError("baseUri", HostMessage)))
    assertEquals(BaseUri.from("https://\u2007/api/v1"), Left(ValidationError("baseUri", HostMessage)))
    assertEquals(BaseUri.from("https://\u202f/api/v1"), Left(ValidationError("baseUri", HostMessage)))
    assertEquals(BaseUri.from("http:// :3000/api/v1"), Left(ValidationError("baseUri", HostMessage)))
    assertEquals(BaseUri.from("http://\u2003:3000/api/v1"), Left(ValidationError("baseUri", HostMessage)))
    assertEquals(BaseUri.from("http://\u00a0:3000/api/v1"), Left(ValidationError("baseUri", HostMessage)))
    assertEquals(BaseUri.from("http://\u2007:3000/api/v1"), Left(ValidationError("baseUri", HostMessage)))
    assertEquals(BaseUri.from("http://\u202f:3000/api/v1"), Left(ValidationError("baseUri", HostMessage)))

  test("rejects embedded whitespace in host or path"):
    val whitespace = Left(ValidationError("baseUri", "must not contain whitespace"))
    assertEquals(BaseUri.from("https://codeberg .org/api/v1"), whitespace)
    assertEquals(BaseUri.from("https://codeberg.org/api v1"), whitespace)
    assertEquals(BaseUri.from("https://codeberg.org/api\u2003v1"), whitespace)
    assertEquals(BaseUri.from("https://codeberg\u00a0.org/api/v1"), whitespace)
    assertEquals(BaseUri.from("https://codeberg.org/api\u00a0v1"), whitespace)
    assertEquals(BaseUri.from("https://codeberg.org/api\u2007v1"), whitespace)
    assertEquals(BaseUri.from("https://codeberg.org/api\u202fv1"), whitespace)

  test("still accepts a syntactically non-numeric port so transport parsing remains testable"):
    assertEquals(value(BaseUri.from("https://forge.example:nope/api/v1")), Some("https://forge.example:nope/api/v1"))

  test("rejects an embedded control character"):
    assertEquals(field(BaseUri.from("https://codeberg.org/api\nv1")), Some("baseUri"))

  test("rejects a leading control character rather than trimming it away"):
    assertEquals(BaseUri.from("\u0001https://codeberg.org/api/v1"), Left(ValidationError("baseUri", ControlMessage)))

  test("rejects a trailing control character rather than trimming it away"):
    assertEquals(BaseUri.from("https://codeberg.org/api/v1\u0000"), Left(ValidationError("baseUri", ControlMessage)))

  test("still trims a trailing newline as padding"):
    assertEquals(value(BaseUri.from("https://codeberg.org/api/v1\n")), Some("https://codeberg.org/api/v1"))

  test("rejects user information, which would otherwise be reproduced in every error"):
    assertEquals(field(BaseUri.from("https://u:p@h/api/v1")), Some("baseUri"))

  test("the rejection of user information does not echo the credential back"):
    val rejected = message(BaseUri.from("https://user:hunter2@h/api/v1"))

    assert(rejected.isDefined, "a base URI carrying a password must be rejected")
    assert(!rejected.exists(_.contains("hunter2")), s"the message repeated the password: $rejected")

  test("rejects a query string"):
    assertEquals(field(BaseUri.from("https://h/api/v1?token=x")), Some("baseUri"))

  test("rejects a fragment"):
    assertEquals(field(BaseUri.from("https://h/api/v1#frag")), Some("baseUri"))

  test("an at sign inside the path is not user information"):
    assertEquals(value(BaseUri.from("https://h/api/v1/@me")), Some("https://h/api/v1/@me"))

  test("the Codeberg constant points at the public api root"):
    assertEquals(BaseUri.Codeberg.value, "https://codeberg.org/api/v1")

  test("carriesUserInfo detects credentials even when the scheme is uppercase"):
    assert(BaseUri.carriesUserInfo("HTTPS://user:secret@forge.example/hook"))
    assert(BaseUri.carriesUserInfo("HTTP://user:secret@forge.example/hook"))
    assert(!BaseUri.carriesUserInfo("HTTPS://forge.example/@me"))

  test("carriesUserInfo detects userinfo in scheme-relative and general scheme authorities"):
    Vector(
      "//user:pass@forge.example/hook",
      "//token@forge.example/hook",
      "//user:pass@forge.example?q=1",
      "//user:pass@forge.example#frag",
      "//user:pass@forge.example",
      "  //user:pass@forge.example/hook  ",
      "ftp://user:pass@files.example/archive.tar.gz",
      "ssh://git@codeberg.org/owner/repo.git",
      "git+https://user:pass@forge.example/owner/repo.git",
      "CUSTOM+1.0://user@host.example?x=1",
    ).foreach: candidate =>
      assert(BaseUri.carriesUserInfo(candidate), s"expected carriesUserInfo to detect '$candidate'")

  test("carriesUserInfo accepts @ outside authority and strings without a scheme authority"):
    Vector(
      "https://forge.example/@me",
      "https://forge.example?user=@me",
      "https://forge.example#@me",
      "//forge.example/@me",
      "//forge.example?user=@me",
      "//forge.example#@me",
      "///@me",
      "https:///@me",
      "git+https://forge.example/@team/repo",
      "foo/bar://user@host",
      "not valid://user@host",
      "git@codeberg.org:owner/repo.git",
    ).foreach: candidate =>
      assert(!BaseUri.carriesUserInfo(candidate), s"expected carriesUserInfo to accept '$candidate'")

  test("carriesUserInfo detects '?' and '#' inside embedded URL passwords while preserving query/fragment '@'"):
    Vector(
      "https://user:p?ss@forge.example/hook",
      "https://user:p#ss@forge.example/hook",
      "https://user:p?s#s@forge.example/hook",
      "https://user:p?ss@forge.example",
      "https://user:p#ss@forge.example",
      "https://p?ss@forge.example/hook",
      "https://p#ss@forge.example/hook",
      "//user:p?ss@forge.example/hook",
      "//user:p#ss@forge.example",
      "//p?ss@forge.example/hook",
      "git+https://user:p?ss@forge.example/owner/repo.git",
    ).foreach: candidate =>
      assert(BaseUri.carriesUserInfo(candidate), s"expected carriesUserInfo to detect '$candidate'")

    Vector(
      "https://forge.example?user=@me",
      "https://forge.example#@me",
      "//forge.example?user=@me",
      "//forge.example#@me",
      "https://forge.example?q=1/path@me",
      "https://forge.example?q=1",
      "https://forge.example#frag",
    ).foreach: candidate =>
      assert(!BaseUri.carriesUserInfo(candidate), s"expected carriesUserInfo to accept '$candidate'")

  test(
    "carriesUserInfo strips ASCII controls, DEL, C1 controls, Unicode spaces, and BOM prefixes before detecting userinfo"
  ):
    Vector(
      "\u2003https://user:secret@forge.example/hook",
      "\u3000https://token@forge.example/hook\u3000",
      "\u2003//user:secret@forge.example/hook",
      "\u3000//token@forge.example/hook",
      "\u2003ssh://git:secret@codeberg.org/owner/repo.git",
      "\u3000ssh://git@codeberg.org/owner/repo.git",
      "\u0000https://user:secret@forge.example/hook",
      "\u0000//user:secret@forge.example/hook",
      "\u0000\u2003https://user:secret@forge.example/hook\u0000",
      "\u007fhttps://user:secret@forge.example/hook\u007f",
      "\u0085https://user:secret@forge.example/hook\u0085",
      "\u00a0https://user:secret@forge.example/hook\u00a0",
      "\u202f//user:secret@forge.example/hook\u202f",
      "\ufeffhttps://user:secret@forge.example/hook\ufeff",
      "\ufeff\u00a0\u0085\u007f//token@forge.example/hook",
    ).foreach: candidate =>
      assert(BaseUri.carriesUserInfo(candidate), s"expected carriesUserInfo to detect '$candidate'")

    Vector(
      "\u2003https://forge.example/@me",
      "\u3000//forge.example/@me\u3000",
      "\u0000https://forge.example/@me",
      "\u007fhttps://forge.example/@me",
      "\u0085https://forge.example/@me",
      "\u00a0https://forge.example/@me",
      "\u202f//forge.example/@me",
      "\ufeffhttps://forge.example/@me",
    ).foreach: candidate =>
      assert(!BaseUri.carriesUserInfo(candidate), s"expected carriesUserInfo to accept '$candidate'")

  test("SaturatingSum saturates negative underflow at Long.MinValue"):
    assertEquals(SaturatingSum.of(Seq(Long.MinValue, -1L)), Long.MinValue)
    assertEquals(SaturatingSum.of(Seq(Long.MaxValue, 1L)), Long.MaxValue)

  test("stripPadding handles empty, all-padding, single-character, and padded inputs"):
    assertEquals(BaseUri.stripPadding(""), "")
    assertEquals(BaseUri.stripPadding(" \t\u00a0\u2007\u202f\ufeff "), "")
    assertEquals(BaseUri.stripPadding("a"), "a")
    assertEquals(BaseUri.stripPadding(" \u00a0a\u202f "), "a")
    assertEquals(BaseUri.stripPadding("ab"), "ab")
    assertEquals(BaseUri.stripPadding("\u00a0ab\u202f"), "ab")

  private val ControlMessage: String = "must not contain a control character"
  private val HostMessage: String    = "must have a host after the scheme"

  private def value(result: Either[ValidationError, BaseUri]): Option[String] =
    result.toOption.map(_.value)

  private def field(result: Either[ValidationError, ?]): Option[String] =
    result.swap.toOption.map(_.field)

  private def message(result: Either[ValidationError, ?]): Option[String] =
    result.swap.toOption.map(_.message)
