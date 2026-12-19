package com.worxbend.codeberg4s.core

import munit.FunSuite

import java.nio.charset.{Charset, StandardCharsets}

/** [[ResponseBody]] is where the library stopped turning every response into text.
  *
  * Two things here are worth more than the rest. The first is that the charset is '''read''' rather than assumed: sttp
  * used to pick it off `Content-Type` inside `asStringAlways`, and moving the byte-to-text step out of the transport
  * would have silently thrown that away. The second is [[ResponseBody.excerpt]], which bounds a number of characters
  * over an array of bytes — the operation with the trap in it, since slicing bytes at a fixed length cuts a multi-byte
  * character in half.
  */
final class ResponseBodySuite extends FunSuite:

  /** Three bytes in UTF-8, one character. */
  private val euro: String = "€"

  /** Four bytes in UTF-8, two characters — a surrogate pair. */
  private val grin: String = "😀"

  /** What a decoder writes where it could not read a character, and therefore the marker of a byte slice that cut one
    * in half.
    */
  private val replacement: Char = '�'

  private def utf8(text: String): ResponseBody = ResponseBody.utf8(text)

  // --- bytes and text -------------------------------------------------------

  test("the bytes come back exactly as they went in"):
    val raw = Array[Byte](-1, -2, 0, 65)

    assertEquals(ResponseBody.of(raw, StandardCharsets.UTF_8).bytes.toList, raw.toList)

  test("bytes is a copy, so writing into it changes neither the size nor the text of the body"):
    val body     = ResponseBody.of("abc".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)
    val returned = body.bytes

    returned(0) = 'z'.toByte

    assertEquals(body.size, 3)
    assertEquals(body.text, "abc")
    assertEquals(body.bytes.toList, "abc".getBytes(StandardCharsets.UTF_8).toList)
    assert(!body.bytes.eq(returned), "two reads of bytes must not share an array")

  test("writing into the adopted array after construction is the caller's breach, not this type's"):
    // Documents the boundary: the array is adopted uncopied on the way in, so
    // the constructor's caller — the transport — is the one party that could
    // still write through. Every reader after that gets a copy.
    val raw  = Array[Byte](1, 2, 3)
    val body = ResponseBody.of(raw, StandardCharsets.UTF_8)

    raw(0) = 9

    assertEquals(body.bytes.toList, List[Byte](9, 2, 3))

  // --- leadingText ----------------------------------------------------------

  test("leadingText hands back the whole text when the body fits within the bound"):
    assertEquals(utf8("""{"a":1}""").leadingText(64), """{"a":1}""")

  test("leadingText decodes only the first maxBytes bytes of a body beyond the bound"):
    assertEquals(utf8("x".repeat(2000)).leadingText(512), "x".repeat(512))

  test("leadingText is bounded in bytes, not characters, so a cut multi-byte tail is accepted as damage"):
    val leading = utf8(euro.repeat(100)).leadingText(7)

    assertEquals(leading.length, 3)
    assertEquals(leading.take(2), euro.repeat(2))
    assertEquals(leading.charAt(2), replacement)

  test("leadingText of an empty body, or under a bound of zero or less, is empty"):
    assertEquals(ResponseBody.Empty.leadingText(64), "")
    assertEquals(utf8("payload").leadingText(0), "")
    assertEquals(utf8("payload").leadingText(-1), "")

  test("text decodes with the charset the response declared"):
    val latin1 = ResponseBody.of("café".getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.ISO_8859_1)

    assertEquals(latin1.text, "café")

  test("bytes that are invalid in the declared charset become replacement characters, not a failure"):
    val broken = ResponseBody.of(Array[Byte](-1, -2), StandardCharsets.UTF_8)

    assert(broken.text.forall(_.equals(replacement)), s"expected only replacement characters, got ${broken.text}")

  test("size and isEmpty report the bytes, not the decoded text"):
    assertEquals(utf8(euro).size, 3)
    assert(!utf8(euro).isEmpty)
    assert(ResponseBody.Empty.isEmpty)
    assertEquals(ResponseBody.Empty.size, 0)

  // --- blankness ------------------------------------------------------------

  test("a body of ASCII whitespace is blank, and so is an empty one"):
    assert(ResponseBody.Empty.isBlank)
    assert(utf8("").isBlank)
    assert(utf8(" \t\r\n\f").isBlank)

  test("a body with anything else in it is not blank"):
    assert(!utf8("{}").isBlank)
    assert(!utf8("  x  ").isBlank)
    assert(!utf8(euro).isBlank)

  // --- the UTF-8 requirement ------------------------------------------------

  test("utf8Bytes hands back the same array when the response declared UTF-8, so the JSON path copies nothing"):
    val raw  = """{"a":1}""".getBytes(StandardCharsets.UTF_8)
    val body = ResponseBody.of(raw, StandardCharsets.UTF_8)

    assert(body.utf8Bytes.eq(raw))

  test("utf8Bytes transcodes when the response declared something else"):
    val latin1 = ResponseBody.of("café".getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.ISO_8859_1)

    assertEquals(String(latin1.utf8Bytes, StandardCharsets.UTF_8), "café")
    assert(!latin1.utf8Bytes.eq(latin1.bytes))

  // --- charset negotiation --------------------------------------------------

  test("a response with no content type is read as UTF-8"):
    assertEquals(ResponseBody.charsetOf(None), StandardCharsets.UTF_8)

  test("a content type with no charset parameter is read as UTF-8"):
    assertEquals(ResponseBody.charsetOf(Some("application/json")), StandardCharsets.UTF_8)

  test("the declared charset is honoured, whatever case it was written in"):
    assertEquals(ResponseBody.charsetOf(Some("text/plain; CharSet=ISO-8859-1")), StandardCharsets.ISO_8859_1)

  test("charset parameter matching uses ASCII case folding and rejects Unicode lookalikes"):
    assertEquals(ResponseBody.charsetOf(Some("text/plain; char\u017fet=ISO-8859-1")), StandardCharsets.UTF_8)
    assertEquals(ResponseBody.charsetOf(Some("text/plain; CHARSET=ISO-8859-1")), StandardCharsets.ISO_8859_1)

  test("a quoted charset value is unquoted, as RFC 9110 allows"):
    assertEquals(ResponseBody.charsetOf(Some("""text/plain; charset="utf-8"""")), StandardCharsets.UTF_8)

  test("quoted-pair escapes in charset values are unescaped per RFC 9110 and unclosed escaped quotes stay raw"):
    assertEquals(ResponseBody.charsetOf(Some("""text/plain; charset="iso\-8859\-1"""")), StandardCharsets.ISO_8859_1)
    assertEquals(HeaderParameters.unquote(""""iso\-8859\-1""""), "iso-8859-1")
    assertEquals(HeaderParameters.unquote(""""a\\b""""), """a\b""")
    assertEquals(HeaderParameters.unquote(""""a\\""""), """a\""")
    assertEquals(HeaderParameters.unquote(""""\\""""), """\""")
    val unclosedNext  = "\"next\\\""
    val unclosedSlash = "\"\\\""
    val unclosedThree = "\"a\\\\\\\""
    assertEquals(HeaderParameters.unquote(unclosedNext), unclosedNext)
    assertEquals(HeaderParameters.unquote(unclosedSlash), unclosedSlash)
    assertEquals(HeaderParameters.unquote(unclosedThree), unclosedThree)

  test("a charset parameter after another parameter is still found"):
    assertEquals(ResponseBody.charsetOf(Some("text/plain; boundary=x; charset=US-ASCII")), StandardCharsets.US_ASCII)

  test("an unknown or illegal charset name falls back to UTF-8 rather than failing the request"):
    assertEquals(ResponseBody.charsetOf(Some("text/plain; charset=klingon-1")), StandardCharsets.UTF_8)
    assertEquals(ResponseBody.charsetOf(Some("text/plain; charset=not a name")), StandardCharsets.UTF_8)
    assertEquals(ResponseBody.charsetOf(Some("text/plain; charset=")), StandardCharsets.UTF_8)

  test("what Forgejo actually sends is read as UTF-8"):
    assertEquals(ResponseBody.charsetOf(Some("application/json;charset=utf-8")), StandardCharsets.UTF_8)
    assertEquals(ResponseBody.charsetOf(Some("application/json;charset=UTF-8")), StandardCharsets.UTF_8)
    assertEquals(ResponseBody.charsetOf(Some("application/json;charset=Utf-8")), StandardCharsets.UTF_8)
    assertEquals(ResponseBody.charsetOf(Some("application/json;charset=uTf-8")), StandardCharsets.UTF_8)
    assertEquals(ResponseBody.charsetOf(Some("application/json;charset=utF-8")), StandardCharsets.UTF_8)
    assertEquals(ResponseBody.charsetOf(Some("application/json;charset=utf8")), StandardCharsets.UTF_8)

  test("charsetOf distinguishes 5-char non-UTF-8 charsets and single-character mismatches"):
    val cp850 = Charset.forName("cp850")
    assertNotEquals(cp850, StandardCharsets.UTF_8)
    assertEquals(ResponseBody.charsetOf(Some("text/plain; charset=cp850")), cp850)
    assertEquals(ResponseBody.charsetOf(Some("text/plain; charset=uxf-8")), StandardCharsets.UTF_8)
    assertEquals(ResponseBody.charsetOf(Some("text/plain; charset=utx-8")), StandardCharsets.UTF_8)
    assertEquals(ResponseBody.charsetOf(Some("text/plain; charset=utf_8")), StandardCharsets.UTF_8)
    assertEquals(ResponseBody.charsetOf(Some("text/plain; charset=utf-9")), StandardCharsets.UTF_8)

  // --- excerpt --------------------------------------------------------------

  test("a body shorter than the bound comes back whole"):
    assertEquals(utf8("""{"a":1}""").excerpt(512), """{"a":1}""")

  test("a body longer than the bound is cut at that many characters"):
    assertEquals(utf8("x".repeat(2000)).excerpt(512), "x".repeat(512))

  test("the bound counts characters, so a three-byte character is one of them"):
    // The whole point. 512 euro signs are 1,536 bytes; a bound applied to bytes
    // would have answered 512 bytes, which is 170 characters and a broken one.
    assertEquals(utf8(euro.repeat(2000)).excerpt(512), euro.repeat(512))

  test("cutting never splits a multi-byte character"):
    val excerpt = utf8(euro.repeat(2000)).excerpt(512)

    assert(!excerpt.contains(replacement), "a replacement character means the byte slice cut a character in half")

  test("a four-byte character, which is two characters, is also counted correctly"):
    val excerpt = utf8(grin.repeat(2000)).excerpt(512)

    assertEquals(excerpt, grin.repeat(256))
    assert(!excerpt.contains(replacement))

  test("excerpt never splits a UTF-16 surrogate pair at the cut boundary"):
    assertEquals(utf8(grin).excerpt(1), "")
    assertEquals(utf8(s"a${grin}b").excerpt(2), "a")
    assertEquals(utf8(grin.repeat(10)).excerpt(3), grin)
    assertEquals(utf8("x".repeat(511) + grin + "tail").excerpt(512), "x".repeat(511))
    val utf16Bytes = ("x".repeat(511) + grin + "tail").getBytes(StandardCharsets.UTF_16)
    val utf16      = ResponseBody.of(utf16Bytes, StandardCharsets.UTF_16)
    assertEquals(utf16.excerpt(512), "x".repeat(511))

  test("a bound of zero or less yields nothing"):
    assertEquals(utf8("payload").excerpt(0), "")
    assertEquals(utf8("payload").excerpt(-1), "")

  test("an empty body excerpts to nothing"):
    assertEquals(ResponseBody.Empty.excerpt(512), "")

  test("a charset that is not ASCII-compatible still excerpts the right number of characters"):
    val utf16 = ResponseBody.of("x".repeat(2000).getBytes(StandardCharsets.UTF_16), StandardCharsets.UTF_16)

    assertEquals(utf16.excerpt(512), "x".repeat(512))

  test("excerpt handles single-byte, UTF-16 endian, encodable multi-byte, and unencodable charsets"):
    val ascii = ResponseBody.of("x".repeat(2000).getBytes(StandardCharsets.US_ASCII), StandardCharsets.US_ASCII)
    assertEquals(ascii.excerpt(512), "x".repeat(512))

    val latin1 = ResponseBody.of("é".repeat(2000).getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.ISO_8859_1)
    assertEquals(latin1.excerpt(512), "é".repeat(512))

    val utf16Be = ResponseBody.of("x".repeat(2000).getBytes(StandardCharsets.UTF_16BE), StandardCharsets.UTF_16BE)
    assertEquals(utf16Be.excerpt(512), "x".repeat(512))

    val utf16Le = ResponseBody.of("x".repeat(2000).getBytes(StandardCharsets.UTF_16LE), StandardCharsets.UTF_16LE)
    assertEquals(utf16Le.excerpt(512), "x".repeat(512))

    // Malformed high-surrogate + BMP unit consumes 4 bytes for 1 replacement char in UTF-16BE/LE,
    // so a 2-byte/char slice would cut a subsequent valid surrogate pair across the boundary.
    val malformedBe = Array[Byte](
      0x00,
      0x61, // 'a'
      0xD8.toByte,
      0x00,
      0x00,
      0x62, // unpaired high surrogate + 'b' -> 1 replacement char (4 bytes)
      0xD8.toByte,
      0x3D,
      0xDE.toByte,
      0x00, // valid surrogate pair '😀'
      0x00,
      0x63, // 'c'
    )
    val bodyBe      = ResponseBody.of(malformedBe, StandardCharsets.UTF_16BE)
    assertEquals(bodyBe.excerpt(3), s"a$replacement")

    val malformedLe = Array[Byte](
      0x61,
      0x00,        // 'a'
      0x00,
      0xD8.toByte,
      0x62,
      0x00,        // unpaired high surrogate + 'b' -> 1 replacement char (4 bytes)
      0x3D,
      0xD8.toByte,
      0x00,
      0xDE.toByte, // valid surrogate pair '😀'
      0x63,
      0x00,        // 'c'
    )
    val bodyLe      = ResponseBody.of(malformedLe, StandardCharsets.UTF_16LE)
    assertEquals(bodyLe.excerpt(3), s"a$replacement")

    val shiftJis = Charset.forName("Shift_JIS")
    assert(shiftJis.canEncode)
    val jpBody   = ResponseBody.of("あ".repeat(100).getBytes(shiftJis), shiftJis)
    assertEquals(jpBody.excerpt(12), "あ".repeat(12))

    val unencodable = Charset.forName("ISO-2022-CN")
    assert(!unencodable.canEncode)
    val asciiBytes  = "abcdef".getBytes(StandardCharsets.US_ASCII)
    assertEquals(ResponseBody.of(asciiBytes, unencodable).excerpt(4), "abcd")

  test("excerpt decodes stateful ISO-2022-JP incrementally past zero-character escape padding"):
    val iso2022Jp = Charset.forName("ISO-2022-JP")
    val escAscii  = Array[Byte](0x1B, 0x28, 0x42)
    val padding   = Array.tabulate(500 * escAscii.length)(i => escAscii(i % escAscii.length))

    val shortPayload = ResponseBody.of(padding ++ "hello".getBytes(iso2022Jp), iso2022Jp)
    assertEquals(shortPayload.excerpt(10), "hello")

    val longPayload = ResponseBody.of(padding ++ "abcdefghijklmno".getBytes(iso2022Jp), iso2022Jp)
    assertEquals(longPayload.excerpt(10), "abcdefghij")

    val tinyBody = ResponseBody.of("hi".getBytes(iso2022Jp), iso2022Jp)
    assertEquals(tinyBody.excerpt(10), "hi")
    assertEquals(shortPayload.excerpt(Int.MaxValue), "hello")

  // --- value semantics ------------------------------------------------------

  test("two bodies with the same bytes and charset are equal, and hash alike"):
    val one = utf8("payload")
    val two = utf8("payload")

    assertEquals(one, two)
    assertEquals(one.hashCode, two.hashCode)

  test("bodies differing in bytes or in charset are not equal"):
    val ascii = ResponseBody.of("payload".getBytes(StandardCharsets.US_ASCII), StandardCharsets.US_ASCII)

    assertNotEquals(utf8("payload"), utf8("other"))
    assertNotEquals[Any, Any](utf8("payload"), ascii)

  test("a body is not equal to something that is not a body"):
    assertNotEquals[Any, Any](utf8("payload"), "payload")

  test("toString reports the size and the charset and never the payload"):
    val rendered = utf8("s3cret-token").toString

    assert(!rendered.contains("s3cret"), s"a body must not render its payload, got $rendered")
    assert(rendered.contains("12 B"), rendered)
    assert(rendered.contains("UTF-8"), rendered)

  test("isBlank does not mistake UTF-16BE non-whitespace whose bytes equal 0x20 for blank"):
    val dagger = ResponseBody.of("†".getBytes(StandardCharsets.UTF_16BE), StandardCharsets.UTF_16BE)
    assert(!dagger.isBlank, "U+2020 in UTF-16BE is [0x20, 0x20] and is not blank")

  test("charsetOf ignores a quoted semicolon-charset inside another parameter"):
    val header = Some("""multipart/mixed; boundary="a;charset=us-ascii"; charset = "iso-8859-1"""")
    assertEquals(ResponseBody.charsetOf(header), StandardCharsets.ISO_8859_1)

  test("charsetOf handles escaped quotes inside a preceding parameter"):
    val header = Some("""multipart/mixed; boundary="a\";charset=us-ascii"; charset="iso-8859-1"""")
    assertEquals(ResponseBody.charsetOf(header), StandardCharsets.ISO_8859_1)

  test("charsetOf and HeaderParameters handle backslash escapes and valueless parameters"):
    assertEquals(
      ResponseBody.charsetOf(Some("""multipart/mixed; boundary="a\\"; charset="iso-8859-1"""")),
      StandardCharsets.ISO_8859_1,
    )
    assertEquals(
      ResponseBody.charsetOf(Some("""multipart/mixed; boundary="unclosed\""")),
      StandardCharsets.UTF_8,
    )
    assertEquals(
      ResponseBody.charsetOf(Some("text/plain; flag; ; charset=us-ascii")),
      StandardCharsets.US_ASCII,
    )
    assertEquals(
      ResponseBody.charsetOf(Some("text/plain; charset=iso-8859-1; boundary=x")),
      StandardCharsets.ISO_8859_1,
    )
    assertEquals(ResponseBody.charsetOf(Some("text/plain; charset")), StandardCharsets.UTF_8)
    assertEquals(ResponseBody.charsetOf(Some("text/plain;")), StandardCharsets.UTF_8)

    assertEquals(HeaderParameters.findParameter("flag; charset=utf-8", "charset"), Some("utf-8"))
    assertEquals(HeaderParameters.findParameter("charset=utf-8; boundary=x", "charset"), Some("utf-8"))
    assertEquals(HeaderParameters.findParameter("flag", "charset"), None)
    assertEquals(HeaderParameters.splitElements(""""a\\",b"""), List(""""a\\"""", "b"))
    assertEquals(HeaderParameters.splitElements(""""unclosed\"""), List(""""unclosed\"""))
    assertEquals(HeaderParameters.trimLeft("  \tabc  ", 0, 8), 3)
    assertEquals(HeaderParameters.trimRight("  \tabc  ", 3, 8), 6)
    assertEquals(HeaderParameters.trimLeft("   ", 0, 3), 3)
    assertEquals(HeaderParameters.trimRight("   ", 3, 3), 3)
    assertEquals(HeaderParameters.trimLeft("x", 1, 1), 1)
    assertEquals(HeaderParameters.trimRight("x", 1, 1), 1)
