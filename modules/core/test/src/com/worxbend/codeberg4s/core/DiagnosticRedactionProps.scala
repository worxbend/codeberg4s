package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.ValidationError
import com.worxbend.codeberg4s.auth.{ApiToken, Auth, Password}
import com.worxbend.codeberg4s.syntax.discard

import org.scalacheck.Gen
import org.scalacheck.Prop
import org.scalacheck.Prop.forAll

import java.lang.StringBuilder as JStringBuilder
import java.nio.charset.StandardCharsets
import java.util.Base64

/** Property tests for [[DiagnosticRedaction]] across arbitrary Unicode, overlapping, metacharacter, and whitespace
  * credentials.
  */
final class DiagnosticRedactionProps extends PropertyBase:

  private val UnicodeAndMetaParts: Vector[String] = Vector(
    "a",
    "b",
    "x",
    "1",
    "é",
    "ß",
    "雪",
    "😀",
    ".",
    "*",
    "+",
    "?",
    "^",
    "$",
    "(",
    ")",
    "[",
    "]",
    "{",
    "}",
    "|",
    "\\",
    "\"",
    "<",
    ">",
    "/",
    "%",
    "&",
    "=",
    ":",
    "#",
  )

  private val Latin1AndMetaParts: Vector[String] =
    UnicodeAndMetaParts.filter(_.forall(_ <= 0xFF))

  private val nonControlPart: Gen[String] = Gen.oneOf(UnicodeAndMetaParts)

  private val tokenPart: Gen[String] = Gen.oneOf(Latin1AndMetaParts)

  private val rawCredential: Gen[String] =
    Gen
      .choose(3, 12)
      .flatMap(n => Gen.listOfN(n, nonControlPart).map(_.mkString))
      .suchThat(s => s.trim.nonEmpty && !s.exists(_.isControl))

  private val tokenCredential: Gen[String] =
    Gen
      .choose(3, 12)
      .flatMap(n => Gen.listOfN(n, tokenPart).map(_.mkString))
      .suchThat(s => s.trim.nonEmpty && !s.exists(_.isControl))

  private val edgeSpaces: Gen[String] =
    Gen.choose(0, 3).flatMap(n => Gen.listOfN(n, Gen.oneOf(" ", "\u2003", "\u3000")).map(_.mkString))

  private val edgeWhitespacePassword: Gen[String] =
    for
      lead <- edgeSpaces
      core <- rawCredential
      tail <- edgeSpaces
    yield s"$lead$core$tail"

  private val usernameGen: Gen[String] =
    Gen
      .choose(1, 8)
      .flatMap(n => Gen.listOfN(n, Gen.oneOf("a", "b", "ü", "雪", "1", "-", "_")).map(_.mkString))
      .suchThat(u => u.trim.nonEmpty && !u.contains(':') && !u.exists(_.isControl))

  private val surroundingText: Gen[String] =
    Gen.choose(0, 12).flatMap(n => Gen.listOfN(n, Gen.oneOf("clean", "-", " ", "é", "😀", "/", "%", "x")).map(_.mkString))

  private val maxCharsGen: Gen[Int] = Gen.oneOf(0, 1, 2, 3, 5, 8, 12, 24, 64, 200)

  private val regexMetaCredential: Gen[String] =
    for
      meta   <- Gen.oneOf(".*", ".+", "[a-z]", "(foo|bar)", "\\d+$", "^a?b{1,2}")
      suffix <- tokenCredential
    yield s"$meta$suffix"

  private def valid[A](result: Either[ValidationError, A]): A = result match
    case Right(value) => value
    case Left(error)  => fail(s"unexpected validation failure in generator: $error")

  private def lowerPercentHex(encoded: String): String =
    val builder                = JStringBuilder(encoded.length)
    @scala.annotation.tailrec
    def loop(index: Int): Unit =
      if index < encoded.length then
        encoded.charAt(index) match
          case '%' if index + 2 < encoded.length =>
            builder
              .append('%')
              .append(encoded.charAt(index + 1).toLower)
              .append(encoded.charAt(index + 2).toLower)
              .discard
            loop(index + 3)
          case char                              =>
            builder.append(char).discard
            loop(index + 1)
    loop(0)
    builder.toString

  private def jsonEscape(value: String, escapeHtml: Boolean, upperHex: Boolean): String =
    val builder                      = JStringBuilder(value.length + 8)
    @scala.annotation.tailrec
    def appendLoop(index: Int): Unit =
      if index < value.length then
        value.charAt(index) match
          case '\\'              => builder.append("\\\\").discard
          case '"'               => builder.append("\\\"").discard
          case '<' if escapeHtml => builder.append(if upperHex then "\\u003C" else "\\u003c").discard
          case '>' if escapeHtml => builder.append(if upperHex then "\\u003E" else "\\u003e").discard
          case '&' if escapeHtml => builder.append("\\u0026").discard
          case char              => builder.append(char).discard
        appendLoop(index + 1)
    appendLoop(0)
    builder.toString

  private def encodedForms(secret: String): Vector[String] =
    val upper = Redaction.percentEncode(secret)
    val lower = lowerPercentHex(upper)
    val rfc   = jsonEscape(secret, escapeHtml = false, upperHex = false)
    val goLo  = jsonEscape(secret, escapeHtml = true, upperHex = false)
    val goHi  = jsonEscape(secret, escapeHtml = true, upperHex = true)
    Vector(secret, upper, lower, rfc, goLo, goHi).filter(_.nonEmpty).distinct

  private def basicForms(username: String, password: String): Vector[String] =
    val wire = Base64.getEncoder.encodeToString(s"$username:$password".getBytes(StandardCharsets.UTF_8))
    (encodedForms(password) ++ encodedForms(wire)).distinct

  private def basicHeaderForms(username: String, password: String): Vector[String] =
    val edges = Vector(password.stripLeading(), password.stripTrailing(), password.trim, password.strip())
    (basicForms(username, password) ++ edges.flatMap(encodedForms)).distinct

  private def assertNoLeak(rendered: String, forms: Vector[String], label: String): Prop =
    val leaked = forms.filter(rendered.contains)
    Prop.propBoolean(leaked.isEmpty).label(s"$label leaked forms=${leaked.mkString(", ")} in '$rendered'")

  private def assertNoTrailingHighSurrogate(rendered: String, label: String): Prop =
    val bad = rendered.nonEmpty && Character.isHighSurrogate(rendered.charAt(rendered.length - 1))
    Prop.propBoolean(!bad).label(s"$label ended with lone high surrogate: '$rendered'")

  property("token credentials are masked across text, prefix, excerpt, and prefixHeader".tag(Property)):
    forAll(tokenCredential, surroundingText, surroundingText, maxCharsGen) { (secret, left, right, maxChars) =>
      val redaction = DiagnosticRedaction(Auth.Token(valid(ApiToken.from(secret))))
      val forms     = encodedForms(secret)
      val upper     = Redaction.percentEncode(secret)
      val lower     = lowerPercentHex(upper)
      val rfcJson   = jsonEscape(secret, escapeHtml = false, upperHex = false)
      val goLower   = jsonEscape(secret, escapeHtml = true, upperHex = false)
      val goUpper   = jsonEscape(secret, escapeHtml = true, upperHex = true)
      val samples   = Vector(
        s"$left$secret$right",
        s"$left$upper$right",
        s"$left$lower$right",
        s"""{"error":"$left$rfcJson$right"}""",
        s"""{"error":"$left$goLower$right"}""",
        s"""{"error":"$left$goUpper$right"}""",
        s"${"x".repeat(math.max(0, maxChars - 1))}$secret$right",
        s"${"x".repeat(math.max(0, maxChars - 1))}$goLower$right",
      )

      Prop.all(samples.map { sample =>
        val scrubbed = redaction.text(sample)
        val prefixed = redaction.prefix(sample, maxChars)
        val excerpt  = redaction.excerpt(ResponseBody.utf8(sample), maxChars)
        val header   = redaction.prefixHeader(sample, maxChars)

        assertNoLeak(scrubbed, forms, "text") &&
        assertNoLeak(prefixed, forms, "prefix") &&
        assertNoLeak(excerpt, forms, "excerpt") &&
        Prop.propBoolean(prefixed.length <= maxChars) &&
        Prop.propBoolean(excerpt.length <= maxChars) &&
        assertNoTrailingHighSurrogate(prefixed, "prefix") &&
        assertNoTrailingHighSurrogate(excerpt, "excerpt") &&
        header.fold(Prop.passed) { value =>
          assertNoLeak(value, forms, "prefixHeader") &&
          Prop.propBoolean(value.length <= maxChars) &&
          assertNoTrailingHighSurrogate(value, "prefixHeader")
        }
      }*)
    }

  property("basic credentials with edge whitespace scrub raw, base64 wire, and header-trimmed forms".tag(Property)):
    forAll(usernameGen, edgeWhitespacePassword, surroundingText, maxCharsGen) {
      (username, rawPassword, pad, maxChars) =>
        val trimmedUser = username.trim
        val auth        = valid(Auth.basic(username, valid(Password.from(rawPassword))))
        val redaction   = DiagnosticRedaction(auth)
        val textForms   = basicForms(trimmedUser, rawPassword)
        val hdrForms    = basicHeaderForms(trimmedUser, rawPassword)
        val wire       = Base64.getEncoder.encodeToString(s"$trimmedUser:$rawPassword".getBytes(StandardCharsets.UTF_8))
        val samples    = Vector(
          s"$pad$rawPassword$pad",
          s"$pad$wire$pad",
          s"${"x".repeat(math.max(0, maxChars - 1))}$rawPassword$pad",
        )
        val hdrSamples = Vector(
          s"  $pad${rawPassword.trim}$pad  ",
          s"  $pad${rawPassword.strip()}$pad  ",
          s"  $pad${rawPassword.stripLeading()}$pad  ",
          s"  $pad${rawPassword.stripTrailing()}$pad  ",
        )

        val textProp = Prop.all(samples.map { sample =>
          val scrubbed = redaction.text(sample)
          val prefixed = redaction.prefix(sample, maxChars)
          val excerpt  = redaction.excerpt(ResponseBody.utf8(sample), maxChars)
          assertNoLeak(scrubbed, textForms, "basic.text") &&
          assertNoLeak(prefixed, textForms, "basic.prefix") &&
          assertNoLeak(excerpt, textForms, "basic.excerpt")
        }*)

        val hdrProp = Prop.all(hdrSamples.map { hdrSample =>
          redaction.prefixHeader(hdrSample, maxChars).fold(Prop.passed) { value =>
            assertNoLeak(value, hdrForms, "basic.prefixHeader") &&
            Prop.propBoolean(value.length <= maxChars) &&
            assertNoTrailingHighSurrogate(value, "basic.prefixHeader")
          }
        }*)

        textProp && hdrProp
    }

  property("overlapping and adjacent credentials never leave a surviving occurrence".tag(Property)):
    forAll(tokenCredential, tokenCredential, maxCharsGen) { (partA, partB, maxChars) =>
      val secret      = s"$partA$partB$partA"
      val overlapping = s"$partA$partB$partA$partB$partA"
      val adjacent    = s"$secret$secret"
      val redaction   = DiagnosticRedaction(Auth.Token(valid(ApiToken.from(secret))))
      val forms       = encodedForms(secret)
      val sample      = s"pre-$overlapping-$adjacent-post"

      val scrubbed = redaction.text(sample)
      val prefixed = redaction.prefix(sample, maxChars)
      val excerpt  = redaction.excerpt(ResponseBody.utf8(sample), maxChars)
      val header   = redaction.prefixHeader(s"  $sample  ", maxChars)

      assertNoLeak(scrubbed, forms, "overlap.text") &&
      assertNoLeak(prefixed, forms, "overlap.prefix") &&
      assertNoLeak(excerpt, forms, "overlap.excerpt") &&
      header.fold(Prop.passed)(assertNoLeak(_, forms, "overlap.prefixHeader"))
    }

  property("regex metacharacters in credentials match literally and leave ordinary text intact".tag(Property)):
    forAll(regexMetaCredential, maxCharsGen) { (secret, maxChars) =>
      val redaction = DiagnosticRedaction(Auth.Token(valid(ApiToken.from(secret))))
      val forms     = encodedForms(secret)
      val unrelated = "ordinary-status-200-ok"
      val matching  = s"error near $secret in response"

      val literalMatch =
        assertNoLeak(redaction.text(matching), forms, "meta.text") &&
        assertNoLeak(redaction.prefix(matching, maxChars), forms, "meta.prefix") &&
        assertNoLeak(redaction.excerpt(ResponseBody.utf8(matching), maxChars), forms, "meta.excerpt") &&
        redaction.prefixHeader(matching, maxChars).fold(Prop.passed)(assertNoLeak(_, forms, "meta.prefixHeader"))

      val unrelatedIntact =
        if forms.exists(unrelated.contains) then Prop.passed
        else Prop.propBoolean(redaction.text(unrelated).eq(unrelated)).label("unrelated text was altered or copied")

      literalMatch && unrelatedIntact
    }

  property("excerpt never leaks credential prefixes when a non-BMP surrogate shortens the decode window".tag(Property)):
    val coreGen  =
      Gen
        .choose(6, 12)
        .flatMap(n => Gen.listOfN(n, Gen.oneOf("a", "b", "c", "7", "9", "q")).map(_.mkString))
    val limitGen = Gen.oneOf(24, 48, 96, 512)

    forAll(coreGen, limitGen) { (core, maxChars) =>
      val secret      = s"$core😀"
      val encoded     = Redaction.percentEncode(secret)
      val redaction   = DiagnosticRedaction(valid(Auth.basic("u", valid(Password.from(secret)))))
      val forms       = basicForms("u", secret)
      val windowChars = maxChars + encoded.length
      val padLen      = math.max(0, windowChars - (secret.length - 1) - encoded.length)
      val samples     = Vector(
        s"$encoded${"_".repeat(padLen)}${secret}tail",
        s"${"_".repeat(maxChars - 1)}$encoded😀tail",
      )

      Prop.all(samples.map { sample =>
        val excerpt = redaction.excerpt(ResponseBody.utf8(sample), maxChars)
        assertNoLeak(excerpt, forms, "surrogate.excerpt") &&
        Prop.propBoolean(!excerpt.contains(core)).label(s"surrogate.excerpt leaked core '$core' in '$excerpt'") &&
        Prop.propBoolean(excerpt.length <= maxChars) &&
        assertNoTrailingHighSurrogate(excerpt, "surrogate.excerpt")
      }*)
    }

  property("RFC 8259 and Go HTML-escaped JSON credential echoes never leak across boundaries".tag(Property)):
    val jsonSpecial = Gen.oneOf("\"", "\\", "<", ">", "&")
    val jsonSecret  =
      for
        prefix  <- Gen.listOfN(2, Gen.oneOf("a", "b", "1", "9")).map(_.mkString)
        special <- Gen.nonEmptyListOf(jsonSpecial).map(_.take(4).mkString)
        suffix  <- Gen.listOfN(2, Gen.oneOf("x", "y", "2", "8")).map(_.mkString)
      yield s"$prefix$special$suffix"

    forAll(jsonSecret, edgeSpaces, edgeSpaces, maxCharsGen) { (core, lead, tail, maxChars) =>
      val rawPassword = s"$lead$core$tail"
      val tokenRed    = DiagnosticRedaction(Auth.Token(valid(ApiToken.from(core))))
      val basicRed    = DiagnosticRedaction(valid(Auth.basic("user", valid(Password.from(rawPassword)))))
      val tokenForms  = encodedForms(core)
      val basicAll    = basicForms("user", rawPassword)
      val basicHdrAll = basicHeaderForms("user", rawPassword)

      val tokenSamples = Vector(
        jsonEscape(core, escapeHtml = false, upperHex = false),
        jsonEscape(core, escapeHtml = true, upperHex  = false),
        jsonEscape(core, escapeHtml = true, upperHex  = true),
      )

      val tokenProp = Prop.all(tokenSamples.map { encoded =>
        val straddling = s"${"z".repeat(math.max(0, maxChars - 1))}${encoded}tail"
        val excerpt    = tokenRed.excerpt(ResponseBody.utf8(straddling), maxChars)
        assertNoLeak(tokenRed.text(s"""{"v":"$encoded"}"""), tokenForms, "json.token.text") &&
        assertNoLeak(excerpt, tokenForms, "json.token.excerpt") &&
        Prop.propBoolean(excerpt.length <= maxChars) &&
        assertNoTrailingHighSurrogate(excerpt, "json.token.excerpt")
      }*)

      val rawEncoded  = jsonEscape(rawPassword, escapeHtml = true, upperHex = false)
      val trimEncoded = jsonEscape(rawPassword.strip(), escapeHtml = true, upperHex = false)
      val basicProp   =
        assertNoLeak(basicRed.text(s"""{"v":"$rawEncoded"}"""), basicAll, "json.basic.text") &&
        assertNoLeak(
          basicRed.excerpt(ResponseBody.utf8(s"${"z".repeat(math.max(0, maxChars - 1))}${rawEncoded}tail"), maxChars),
          basicAll,
          "json.basic.excerpt",
        ) &&
        basicRed.prefixHeader(s"hdr-$trimEncoded-end", maxChars).fold(Prop.passed) { value =>
          assertNoLeak(value, basicHdrAll, "json.basic.prefixHeader") &&
          Prop.propBoolean(value.length <= maxChars)
        }

      tokenProp && basicProp
    }
