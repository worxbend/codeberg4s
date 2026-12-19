package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.auth.{ApiToken, Auth, Password}
import com.worxbend.codeberg4s.{CodebergError, TransportCause, ValidationError}

import munit.FunSuite

import java.nio.charset.{Charset, StandardCharsets}
import java.util.Base64

final class DiagnosticRedactionSuite extends FunSuite:

  private def valid[A](value: Either[ValidationError, A]): A = value match
    case Right(result) => result
    case Left(error)   => fail(s"invalid synthetic fixture: $error")

  private def token(value: String): DiagnosticRedaction = DiagnosticRedaction(Auth.Token(valid(ApiToken.from(value))))

  private def basic(username: String, password: String): DiagnosticRedaction =
    DiagnosticRedaction(valid(Auth.basic(username, valid(Password.from(password)))))

  test("overlapping occurrences are masked as one span rather than leaving a credential suffix"):
    assertEquals(token("aba").text("before ababa after"), s"before ${Redaction.Mask} after")

  test("repeated adjacent occurrences and separated occurrences are all masked"):
    assertEquals(
      token("diagnostic-only-token").text("diagnostic-only-tokendiagnostic-only-token / diagnostic-only-token"),
      s"${Redaction.Mask}${Redaction.Mask} / ${Redaction.Mask}"
    )

  test("a raw password overlapping the beginning of its Basic wire value does not prevent the longer match"):
    val password = "dT"
    val wire     = Base64.getEncoder.encodeToString(s"u:$password".getBytes(StandardCharsets.UTF_8))
    assert(wire.startsWith(password), "fixture must exercise a shorter match at the same position")
    assertEquals(basic("u", password).text(s"Basic $wire / $password"), s"Basic ${Redaction.Mask} / ${Redaction.Mask}")

  test("password whitespace and Unicode match the exact UTF-8 Basic wire encoding"):
    val password = " pässwörd-雪 "
    val wire     = Base64.getEncoder.encodeToString(s"üser:$password".getBytes(StandardCharsets.UTF_8))
    assertEquals(
      basic(" üser ", password).text(s"raw:$password wire:$wire"),
      s"raw:${Redaction.Mask} wire:${Redaction.Mask}"
    )

  test("header edge representations do not become generic text redaction false positives"):
    val password  = " diagnostic-only-header-password "
    val redaction = basic("u", password)
    Vector(password.trim, password.stripLeading(), password.stripTrailing()).foreach: ordinary =>
      assertEquals(redaction.text(s"ordinary:$ordinary:end"), s"ordinary:$ordinary:end")
    assertEquals(redaction.text(s"raw:$password:end"), s"raw:${Redaction.Mask}:end")

  test("header diagnostics alone scrub raw and adapter-normalized password representations before trimming"):
    val password  = "  diagnostic-only-header-password  "
    val redaction = basic("u", password)
    Vector(password, password.stripLeading(), password.stripTrailing(), password.trim).foreach: representation =>
      assertEquals(redaction.prefixHeader(representation, 200), Some(Redaction.Mask))
      assertEquals(
        redaction.prefixHeader(s"ordinary:$representation:end", 200),
        Some(s"ordinary:${Redaction.Mask}:end")
      )
    assertEquals(redaction.prefixHeader(" \t ordinary-id \t ", 200), Some("ordinary-id"))
    assertEquals(redaction.prefixHeader(" \t ", 200), None)
    assertEquals(redaction.prefixHeader(password, 0), None)

  test("header diagnostics scrub passwords padded with Unicode whitespace on both ends"):
    val password  = "\u2003diagnostic-only-unicode-password\u2003"
    val stripped  = "diagnostic-only-unicode-password"
    val redaction = basic("u", password)

    assertEquals(password.strip(), stripped)
    assertEquals(password.trim, password)
    Vector(password, password.stripLeading(), password.stripTrailing(), stripped).foreach: representation =>
      assertEquals(redaction.prefixHeader(representation, 200), Some(Redaction.Mask))
      assertEquals(
        redaction.prefixHeader(s"ordinary:$representation:end", 200),
        Some(s"ordinary:${Redaction.Mask}:end")
      )
    assertEquals(redaction.text(s"ordinary:$stripped:end"), s"ordinary:$stripped:end")

  test("header diagnostics match the complete value before clipping credential-edge representations"):
    val password = " diagnostic-only-header-password "
    val prefix   = "x".repeat(195)
    assertEquals(
      basic("u", password).prefixHeader(prefix + password.stripTrailing() + "  tail", 200),
      Some(prefix + Redaction.Mask + " t")
    )

  test("credential metacharacters are literal, not a regular expression"):
    assertEquals(token("a.*[b]$").text("aZZb / a.*[b]$ / a.*[b]$"), s"aZZb / ${Redaction.Mask} / ${Redaction.Mask}")

  test("clipping happens after full credential matching, including nonpositive limits"):
    val redaction = token("diagnostic-only-token")
    val prefix    = "x".repeat(195)
    assertEquals(redaction.prefix(prefix + "diagnostic-only-token tail", 200), prefix + Redaction.Mask + " t")
    assertEquals(redaction.prefix("diagnostic-only-token", 0), "")
    assertEquals(redaction.prefix("diagnostic-only-token", -1), "")

  test("anonymous, empty, and nonmatching text remain unchanged"):
    assertEquals(DiagnosticRedaction(Auth.Anonymous).hasSecrets, false)
    assertEquals(token("diagnostic-only-token").hasSecrets, true)
    assertEquals(basic("u", "pw").hasSecrets, true)
    assertEquals(DiagnosticRedaction(Auth.Anonymous).text("ordinary reason"), "ordinary reason")
    assertEquals(token("diagnostic-only-token").text(""), "")
    assertEquals(token("diagnostic-only-token").text("ordinary reason"), "ordinary reason")

  test("text without any configured credential is returned as the same instance"):
    val value = "a value without it"
    assert(token("diagnostic-only-token").text(value).eq(value))
    assert(basic("u", " diagnostic-only-password ").prefixHeader(value, 200).exists(_.eq(value)))

  test("a credential matching the mask itself is withheld instead of reintroduced"):
    assertEquals(basic("u", "*").text("echo *"), "")

  test("a mask cannot recreate a configured credential at its boundary with ordinary text"):
    assertEquals(token("x***").text("xx***"), "")

  test("all transport categories survive while details are scrubbed and bounded"):
    val redaction                                      = token("diagnostic-only-token")
    val detail                                         = "diagnostic-only-token " + "x".repeat(300)
    val safe                                           = Redaction.Mask + " " + "x".repeat(196)
    val constructors: Vector[String => TransportCause] = Vector(
      TransportCause.ConnectionFailed.apply,
      TransportCause.Timeout.apply,
      TransportCause.Tls.apply,
      TransportCause.Dns.apply,
      TransportCause.Interrupted.apply,
      TransportCause.ResponseTooLarge.apply,
      TransportCause.Unknown.apply,
    )
    constructors.foreach: construct =>
      assertEquals(redaction.cause(construct(detail)), construct(safe))

  test("percent-encoded forms of a secret are scrubbed in both uppercase and lowercase hex"):
    val redaction = token("secret/value+1")
    assertEquals(redaction.text("echo secret%2Fvalue%2B1"), s"echo ${Redaction.Mask}")
    assertEquals(redaction.text("echo secret%2fvalue%2b1"), s"echo ${Redaction.Mask}")

  test("prefix, prefixHeader, and excerpt never split a UTF-16 surrogate pair at the cut boundary"):
    val grin      = "😀"
    val redaction = token("sec")
    val headerRed = basic("u", " sec ")

    assertEquals(redaction.prefix(s"a${grin}tail", 2), "a")
    assertEquals(redaction.prefix(s"sec${grin}tail", 4), Redaction.Mask)
    assertEquals(headerRed.prefixHeader(s"  a${grin}tail  ", 2), Some("a"))
    assertEquals(headerRed.prefixHeader(s"  sec ${grin}tail  ", 4), Some(Redaction.Mask))

    // Anonymous excerpt
    assertEquals(DiagnosticRedaction(Auth.Anonymous).excerpt(ResponseBody.utf8(s"a${grin}tail"), 2), "a")

    // Short body branch (window.length < windowChars)
    assertEquals(redaction.excerpt(ResponseBody.utf8(s"a$grin"), 2), "a")

    // Long body branch (window.length >= windowChars): secret after limit, surrogate at limit
    assertEquals(redaction.excerpt(ResponseBody.utf8(s"a${grin}sec_tail"), 2), "a")

    // Long body branch: secret before limit, mask shifts surrogate pair onto maxChars boundary
    assertEquals(redaction.excerpt(ResponseBody.utf8(s"sec${grin}tail"), 4), Redaction.Mask)

    // Long body branch: no secret match in window, surrogate at limit
    assertEquals(redaction.excerpt(ResponseBody.utf8(s"a${grin}ordinary_tail"), 2), "a")

  test("excerpt respects zero/empty, short-window, straddling-boundary, and Int.MaxValue bounds"):
    val redaction = token("secret-tok")

    assertEquals(redaction.excerpt(ResponseBody.utf8("secret-tok"), 0), "")
    assertEquals(redaction.excerpt(ResponseBody.utf8("secret-tok"), -1), "")
    assertEquals(redaction.excerpt(ResponseBody.Empty, 10), "")
    assertEquals(DiagnosticRedaction(Auth.Anonymous).excerpt(ResponseBody.Empty, 10), "")

    // Short body branch (window.length < windowChars): body.length == maxChars and secret straddling maxChars
    assertEquals(redaction.excerpt(ResponseBody.utf8("secret-tok"), 10), Redaction.Mask)
    assertEquals(redaction.excerpt(ResponseBody.utf8("absecret-tok"), 6), s"ab${Redaction.Mask}")

    // Long body branch (window.length == windowChars): secret straddling maxChars is masked, not truncated to prefix
    assertEquals(redaction.excerpt(ResponseBody.utf8("absecret-tok-and-more-tail"), 6), s"ab${Redaction.Mask}")

    // Long body branch: secret starting exactly at maxChars does not mask preceding text
    assertEquals(redaction.excerpt(ResponseBody.utf8("abcdefsecret-tok-tail"), 6), "abcdef")

    // Saturates maxChars + maxSecretLength at Int.MaxValue without overflow
    assertEquals(redaction.excerpt(ResponseBody.utf8("hello secret-tok"), Int.MaxValue), s"hello ${Redaction.Mask}")

  test("indexOf slice scrubbing preserves clean slices, overlapping spans, adjacent spans, and limit boundaries"):
    val password = "aba"
    val wire     = Base64.getEncoder.encodeToString(s"u:$password".getBytes(StandardCharsets.UTF_8))
    val red      = basic("u", password)
    val prefix   = "clean-" * 20
    val suffix   = "-tail" * 20
    assertEquals(
      red.text(s"${prefix}ababa-${wire}aba-$password$password$suffix"),
      s"$prefix${Redaction.Mask}-${Redaction.Mask}${Redaction.Mask}-${Redaction.Mask}${Redaction.Mask}$suffix",
    )

    val tok = token("aba")
    assertEquals(tok.excerpt(ResponseBody.utf8("xababatail"), 4), s"x${Redaction.Mask}")
    assertEquals(tok.excerpt(ResponseBody.utf8("xabatail"), 4), s"x${Redaction.Mask}")
    assertEquals(tok.excerpt(ResponseBody.utf8("xaabatail"), 3), "xa*")
    assertEquals(tok.excerpt(ResponseBody.utf8("xxabatail"), 5), s"xx${Redaction.Mask}")
    assertEquals(tok.excerpt(ResponseBody.utf8("xaaabatail"), 3), "xaa")

  test("excerpt never leaks a truncated credential prefix on surrogate-shortened window boundaries"):
    val secret    = "secret12😀"
    val encoded   = Redaction.percentEncode(secret)
    val redaction = basic("u", secret)

    Vector(25, CodebergError.MaxSnippetLength).foreach: maxChars =>
      val windowChars = maxChars + encoded.length
      val padLen      = windowChars - (secret.length - 1) - encoded.length
      val shiftedBody = ResponseBody.utf8(encoded + "x".repeat(padLen) + secret + "tail")
      assertEquals(shiftedBody.excerpt(windowChars).length, windowChars - 1)

      val shiftedExcerpt = redaction.excerpt(shiftedBody, maxChars)
      assertEquals(shiftedExcerpt, Redaction.Mask + "x".repeat(maxChars - encoded.length))
      assert(!shiftedExcerpt.contains("secret"), s"credential prefix leaked at maxChars=$maxChars: $shiftedExcerpt")

      val boundaryBody    = ResponseBody.utf8("x".repeat(maxChars - 1) + encoded + "😀tail")
      assertEquals(boundaryBody.excerpt(windowChars).length, windowChars - 1)
      val boundaryExcerpt = redaction.excerpt(boundaryBody, maxChars)
      assertEquals(boundaryExcerpt, "x".repeat(maxChars - 1) + "*")
      assert(!boundaryExcerpt.contains("secret"), s"boundary secret leaked at maxChars=$maxChars: $boundaryExcerpt")

  test("excerpt scrubs secrets in ISO-2022-JP bodies with leading ESC ( B padding straddling the byte cutoff"):
    val iso2022Jp = Charset.forName("ISO-2022-JP")
    val escAscii  = Array[Byte](0x1B, 0x28, 0x42)
    val secret    = "secret-token-1234"
    val redaction = token(secret)

    def paddedBody(escRepeats: Int, payload: String): ResponseBody =
      val padding = Array.tabulate(escRepeats * escAscii.length)(i => escAscii(i % escAscii.length))
      ResponseBody.of(padding ++ payload.getBytes(iso2022Jp), iso2022Jp)

    // Repeat ESC ( B so the secret straddles both 4x and 8x naive byte cutoffs and far beyond them.
    val maxChars = 10
    Vector(36, 73, 400).foreach: repeats =>
      val body    = paddedBody(repeats, s"ab$secret-tail")
      val excerpt = redaction.excerpt(body, maxChars)
      assertEquals(excerpt, s"ab${Redaction.Mask}")
      assert(!excerpt.contains("secret"), s"credential prefix leaked at repeats=$repeats: $excerpt")

      val widerExcerpt = redaction.excerpt(body, 25)
      assertEquals(widerExcerpt, s"ab${Redaction.Mask}-tail")
      assert(!widerExcerpt.contains("secret"), s"credential prefix leaked at wider repeats=$repeats: $widerExcerpt")

    // Secret straddling maxChars after leading ESC ( B padding and Kanji switch sequences.
    val mixedBody    = paddedBody(200, s"日本語ab$secret-and-a-long-tail")
    val mixedExcerpt = redaction.excerpt(mixedBody, 8)
    assertEquals(mixedExcerpt, s"日本語ab${Redaction.Mask}")
    assert(!mixedExcerpt.contains("secret"), s"credential prefix leaked in mixed ISO-2022-JP: $mixedExcerpt")

    // Int.MaxValue bound on a stateful charset must not overflow or over-allocate.
    val unbounded = redaction.excerpt(paddedBody(50, s"hello $secret"), Int.MaxValue)
    assertEquals(unbounded, s"hello ${Redaction.Mask}")

  test("multi-pattern scrubbing handles large repeated inputs with absent and interleaved patterns accurately"):
    val password  = " secret/value+1 "
    val wire      = Base64.getEncoder.encodeToString(s"user:$password".getBytes(StandardCharsets.UTF_8))
    val encoded   = Redaction.percentEncode(password)
    val redaction = basic("user", password)
    val repeats   = 10000

    // Raw password repeats 10,000 times while percent-encoded lowercase and wire forms are absent or sparse.
    val repeatedChunk = s"k=$password;"
    val maskedChunk   = s"k=${Redaction.Mask};"
    val input         = s"$repeatedChunk".repeat(repeats) + s"mid:$encoded;" + repeatedChunk.repeat(200) + s"end:$wire"
    val expected      = maskedChunk.repeat(repeats) + s"mid:${Redaction.Mask};" + maskedChunk.repeat(200) +
      s"end:${Redaction.Mask}"

    val scrubbed = redaction.text(input)
    assertEquals(scrubbed, expected)
    assert(!scrubbed.contains("secret/value+1"))
    assert(!scrubbed.contains(wire))
    assert(!scrubbed.contains(encoded))

    // Exercise multi-pattern headerSecrets cache with trimmed/stripped variants absent except at tail.
    val trimmed      = password.trim
    val headerInput  = s"h=$trimmed;".repeat(4000) + s"tail:$wire"
    val headerExpect = s"h=${Redaction.Mask};".repeat(4000) + s"tail:${Redaction.Mask}"
    assertEquals(redaction.prefixHeader(headerInput, headerExpect.length + 10), Some(headerExpect))

  test("RFC 8259 and Go HTML-escaped JSON forms of credentials are scrubbed across text, excerpt, and headers"):
    val quoteSlash = """sec"ret\val"""
    val quoteRed   = token(quoteSlash)
    assertEquals(quoteRed.text("""{"msg":"sec\"ret\\val"}"""), s"""{"msg":"${Redaction.Mask}"}""")

    val htmlOnly = "tok<a>&b"
    val htmlRed  = token(htmlOnly)
    assertEquals(htmlRed.text("""{"msg":"tok\u003ca\u003e\u0026b"}"""), s"""{"msg":"${Redaction.Mask}"}""")
    assertEquals(htmlRed.text("""{"msg":"tok\u003Ca\u003E\u0026b"}"""), s"""{"msg":"${Redaction.Mask}"}""")

    val ampOnly = "tok&only"
    assertEquals(token(ampOnly).text("""{"msg":"tok\u0026only"}"""), s"""{"msg":"${Redaction.Mask}"}""")

    val combined    = """ a"b\c<d>e&f """
    val combinedRed = basic("user", combined)
    val rfcEscaped  = """ a\"b\\c<d>e&f """
    val goLower     = """ a\"b\\c\u003cd\u003ee\u0026f """
    val goUpper     = """ a\"b\\c\u003Cd\u003Ee\u0026f """
    val trimmedRfc  = """a\"b\\c<d>e&f"""
    val trimmedGo   = """a\"b\\c\u003cd\u003ee\u0026f"""
    Vector(combined, rfcEscaped, goLower, goUpper).foreach: encoded =>
      assertEquals(combinedRed.text(s"""{"echo":"$encoded"}"""), s"""{"echo":"${Redaction.Mask}"}""")
    Vector(trimmedRfc, trimmedGo).foreach: headerEncoded =>
      assertEquals(combinedRed.prefixHeader(s"id-$headerEncoded-tail", 200), Some(s"id-${Redaction.Mask}-tail"))
      // Trimmed header-edge forms do not bleed into generic body/text redaction.
      assertEquals(combinedRed.text(s"ordinary:$headerEncoded:end"), s"ordinary:$headerEncoded:end")

  test("excerpt widens its decode window to scrub boundary-straddling JSON-escaped credentials"):
    val secret    = "s<1>&<2>"
    val goEscaped = """s\u003c1\u003e\u0026\u003c2\u003e"""
    val redaction = token(secret)
    val maxChars  = 12
    val body      = ResponseBody.utf8(s"xx$goEscaped-trailing-data")
    val excerpt   = redaction.excerpt(body, maxChars)
    assertEquals(excerpt, s"xx${Redaction.Mask}")
    assert(!excerpt.contains("""s\u003c"""), s"JSON-escaped credential prefix leaked in excerpt: $excerpt")

    val widerExcerpt = redaction.excerpt(body, goEscaped.length + 7)
    assertEquals(widerExcerpt, s"xx${Redaction.Mask}-trai")

  test("initial multi-pattern scan reuses cached absent and early-stop positions accurately"):
    val secret    = "a/b<c"
    val upperPct  = "a%2Fb%3Cc"
    val lowerPct  = "a%2fb%3cc"
    val goLower   = """a/b\u003cc"""
    val goUpper   = """a/b\u003Cc"""
    val redaction = token(secret)

    // Pattern k > 0 matches at index 0 (stops initial scan early, leaving later patterns unqueried),
    // followed by a later unqueried pattern and repeated matches of k.
    assertEquals(
      redaction.text(s"$lowerPct-$goUpper-$lowerPct"),
      s"${Redaction.Mask}-${Redaction.Mask}-${Redaction.Mask}",
    )

    // Pattern k > 0 matches later in the string while a later pattern matches earlier (found < earliest),
    // and another later pattern matches after (found >= earliest).
    assertEquals(
      redaction.text(s"pre-$goLower-mid-$upperPct-post-$goUpper"),
      s"pre-${Redaction.Mask}-mid-${Redaction.Mask}-post-${Redaction.Mask}",
    )
