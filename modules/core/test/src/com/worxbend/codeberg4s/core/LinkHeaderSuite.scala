package com.worxbend.codeberg4s.core

import munit.FunSuite

import scala.collection.immutable.TreeMap

final class LinkHeaderSuite extends FunSuite:

  private val forgejoHeader: String =
    "<https://codeberg.org/api/v1/repos/forgejo/forgejo/issues?limit=2&page=2>; rel=\"next\"," +
      "<https://codeberg.org/api/v1/repos/forgejo/forgejo/issues?limit=2&page=795>; rel=\"last\""

  test("a live Forgejo header yields the next and last targets"):
    assertEquals(
      LinkHeader.parse(forgejoHeader),
      Map(
        "next" -> "https://codeberg.org/api/v1/repos/forgejo/forgejo/issues?limit=2&page=2",
        "last" -> "https://codeberg.org/api/v1/repos/forgejo/forgejo/issues?limit=2&page=795",
      ),
    )

  test("elements separated by a comma with no following space are still separate"):
    assertEquals(
      LinkHeader.parse("<a?page=2>;rel=\"next\",<a?page=9>;rel=\"last\""),
      Map("next" -> "a?page=2", "last" -> "a?page=9"),
    )

  test("an unquoted parameter containing an angle bracket does not swallow rel"):
    assertEquals(LinkHeader.parse("<https://x?page=2>; ext=a<b; rel=\"next\""), Map("next" -> "https://x?page=2"))

  test("an angle bracket inside a Link parameter does not swallow subsequent Link elements"):
    val header = "<https://x?page=1>; ext=a<b; rel=\"first\", <https://x?page=2>; rel=\"next\""
    assertEquals(
      LinkHeader.parse(header),
      Map("first" -> "https://x?page=1", "next" -> "https://x?page=2"),
    )
    assertEquals(
      LinkHeader.parse("foo; ext=a<b, <https://x?page=2>; rel=\"next\""),
      Map("next" -> "https://x?page=2"),
    )

  test("RFC 9110 quoted-pair escapes in rel are unescaped while unclosed trailing escaped quotes stay raw"):
    assertEquals(LinkHeader.parse("""<https://x?page=2>; rel="\next""""), Map("next" -> "https://x?page=2"))
    assertEquals(
      LinkHeader.parse("""<https://x?page=1>; rel="first\ prev""""),
      Map("first" -> "https://x?page=1", "prev" -> "https://x?page=1"),
    )
    assertEquals(LinkHeader.parse("""<https://x?page=2>; rel="next\""""), Map(""""next\"""" -> "https://x?page=2"))

  test("an unquoted rel value is read exactly like a quoted one"):
    assertEquals(LinkHeader.parse("<a?page=2>; rel=next"), Map("next" -> "a?page=2"))

  test("a relation type is matched case-insensitively"):
    assertEquals(LinkHeader.parse("<a?page=2>; rel=\"NEXT\""), Map("next" -> "a?page=2"))

  test("the rel parameter name is matched case-insensitively"):
    assertEquals(LinkHeader.parse("<x?page=2>; REL=\"next\""), Map("next" -> "x?page=2"))

  test("one element declaring several relation types contributes one entry each"):
    assertEquals(LinkHeader.parse("<a?page=1>; rel=\"first prev\""), Map("first" -> "a?page=1", "prev" -> "a?page=1"))

  test("a last page carries no next relation"):
    val links = LinkHeader.parse("<a?page=1>; rel=\"first\",<a?page=794>; rel=\"prev\"")

    assertEquals(links.get("next"), None)
    assertEquals(links.get("prev"), Some("a?page=794"))

  test("a comma inside the target does not split the element"):
    assertEquals(LinkHeader.parse("<a?q=x,y&page=2>; rel=\"next\""), Map("next" -> "a?q=x,y&page=2"))

  test("a comma or semicolon inside a quoted parameter value splits neither the element nor the parameter"):
    // RFC 8288 lets a link carry a quoted title, and a proxy that decorates the
    // header with one containing a comma used to split the element in two and
    // lose the rel that followed it.
    val header = "<a?page=2>; title=\"a, b; c\"; rel=\"next\",<a?page=795>; rel=\"last\""

    assertEquals(LinkHeader.parse(header), Map("next" -> "a?page=2", "last" -> "a?page=795"))

  test("a quoted rel value containing a semicolon is read as one value"):
    assertEquals(LinkHeader.parse("<a?page=2>; rel=\"next;odd\""), Map("next;odd" -> "a?page=2"))

  test("an escaped quote inside a quoted parameter value does not end the value"):
    val header = "<a?page=2>; title=\"say \\\"hi, there\\\"; ok\"; rel=\"next\""

    assertEquals(LinkHeader.parse(header), Map("next" -> "a?page=2"))

  test("a quote inside the angle-bracketed target is part of the target, not the start of a quoted value"):
    assertEquals(LinkHeader.parse("<a?q=\"x,y>; rel=\"next\""), Map("next" -> "a?q=\"x,y"))

  test("the first occurrence of a repeated relation type wins"):
    assertEquals(LinkHeader.parse("<a?page=2>; rel=\"next\",<b?page=3>; rel=\"next\""), Map("next" -> "a?page=2"))

  test("extra link parameters other than rel are ignored"):
    assertEquals(LinkHeader.parse("<a?page=2>; type=\"text/html\"; rel=\"next\""), Map("next" -> "a?page=2"))

  test("an element with no rel parameter contributes nothing"):
    assertEquals(LinkHeader.parse("<a?page=2>"), Map.empty[String, String])

  test("an element with no target contributes nothing"):
    assertEquals(LinkHeader.parse("rel=\"next\""), Map.empty[String, String])

  test("a wholly malformed header yields an empty map rather than an error"):
    assertEquals(LinkHeader.parse("<<<;;;>>>,,,"), Map.empty[String, String])

  test("an empty header yields an empty map"):
    assertEquals(LinkHeader.parse(""), Map.empty[String, String])

  test("a blank header yields an empty map"):
    assertEquals(LinkHeader.parse("  \t\n  "), Map.empty[String, String])

  test("parsed Link headers are backed by a TreeMap"):
    val parsed = LinkHeader.parse(
      "<a?page=1>; rel=\"first\",<a?page=2>; rel=\"prev\",<a?page=4>; rel=\"next\",<a?page=9>; rel=\"last\",<a?alt>; rel=\"alternate\"",
    )
    assert(parsed.match
      case _: TreeMap[?, ?] => true
      case _                => false)
    assertEquals(parsed.size, 5)

  test("an unreadable element is skipped while its readable neighbour survives"):
    assertEquals(LinkHeader.parse("garbage,<a?page=2>; rel=\"next\""), Map("next" -> "a?page=2"))

  test("surrounding whitespace around the target and the rel value is trimmed"):
    assertEquals(LinkHeader.parse("  < a?page=2 > ;  rel =  \"next\"  "), Map("next" -> "a?page=2"))

  test("a query parameter is read out of a target"):
    assertEquals(LinkHeader.queryParameter("https://x/api?limit=2&page=795", "page"), Some("795"))

  test("a repeated query parameter yields its first value"):
    assertEquals(LinkHeader.queryParameter("https://x/api?page=2&limit=5&page=9", "page"), Some("2"))

  test("a parameter whose name only starts with the requested name does not match"):
    assertEquals(LinkHeader.queryParameter("https://x/api?pages=3", "page"), None)

  test("a query parameter name is matched case-insensitively"):
    assertEquals(LinkHeader.queryParameter("https://x/api?PAGE=3", "page"), Some("3"))

  test("a target with no query string has no parameters"):
    assertEquals(LinkHeader.queryParameter("https://x/api", "page"), None)

  test("a parameter the target does not carry is absent"):
    assertEquals(LinkHeader.queryParameter("https://x/api?limit=2", "page"), None)

  test("a fragment is not mistaken for part of the last parameter value"):
    assertEquals(LinkHeader.queryParameter("https://x/api?page=4#top", "page"), Some("4"))

  test("a question mark inside a fragment is not mistaken for a query string"):
    assertEquals(LinkHeader.queryParameter("https://x/api#sec?page=2", "page"), None)

  test("a stray closing angle bracket before the target does not corrupt parameter parsing"):
    assertEquals(LinkHeader.parse("><https://x/api?page=2>; rel=\"next\""), Map("next" -> "https://x/api?page=2"))

  test("relation tokens handle mixed whitespace and empty rel attributes cleanly"):
    assertEquals(
      LinkHeader.parse("<a?page=1>; rel=\"  FIRST\t\n prev  \""),
      Map("first" -> "a?page=1", "prev" -> "a?page=1"),
    )
    assertEquals(LinkHeader.parse("<a?page=1>; rel=\"   \""), Map.empty[String, String])

  test("queryParameter ignores flags without equals and stops at fragment boundaries"):
    assertEquals(LinkHeader.queryParameter("https://x/api?flag&page=4#b&c=5", "page"), Some("4"))
    assertEquals(LinkHeader.queryParameter("https://x/api?a=1#frag?page=2", "page"), None)
    assertEquals(LinkHeader.queryParameter("https://x/api?flag&other=1", "flag"), None)
    assertEquals(LinkHeader.queryParameter("https://x/api? page = 7 ", "page"), Some("7"))

  test("an empty angle-bracketed target contributes nothing while its neighbour survives"):
    assertEquals(LinkHeader.parse("<>; rel=\"next\""), Map.empty[String, String])
    assertEquals(LinkHeader.parse("<>; rel=\"next\",<https://x?page=2>; rel=\"last\""), Map("last" -> "https://x?page=2"))

  test("queryParameter terminates cleanly on a trailing ampersand"):
    assertEquals(LinkHeader.queryParameter("https://x/api?a=1&", "page"), None)
    assertEquals(LinkHeader.queryParameter("https://x/api?a=1&#frag", "page"), None)
    assertEquals(LinkHeader.queryParameter("https://x/api?&page=2", "page"), Some("2"))

  test("ASCII-only parameter matching rejects Unicode case-folding lookalikes"):
    assertEquals(LinkHeader.queryParameter("https://x/api?\u212aey=1", "key"), None)
    assertEquals(LinkHeader.queryParameter("https://x/api?l\u0131mit=5", "limit"), None)
    assertEquals(LinkHeader.queryParameter("https://x/api?l\u0130mit=5", "limit"), None)
    assertEquals(LinkHeader.queryParameter("https://x/api?\u017fize=9", "size"), None)
    assertEquals(LinkHeader.queryParameter("https://x/api?KEY=1&LIMIT=5", "key"), Some("1"))
    assertEquals(LinkHeader.queryParameter("https://x/api?KEY=1&LIMIT=5", "limit"), Some("5"))
    assert(!HeaderParameters.keyEqualsIgnoreCase("\u212aey=1", 0, 3, "key"))
    assert(!HeaderParameters.keyEqualsIgnoreCase("l\u0131mit=5", 0, 5, "limit"))
    assert(HeaderParameters.keyEqualsIgnoreCase("  KeY  =1", 0, 7, "key"))
