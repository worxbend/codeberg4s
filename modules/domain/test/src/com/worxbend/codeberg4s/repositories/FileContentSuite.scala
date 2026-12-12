package com.worxbend.codeberg4s.repositories

import munit.FunSuite

import java.nio.charset.StandardCharsets
import java.util.Base64 as JavaBase64

final class FileContentSuite extends FunSuite:

  private val Text: String = "# Welcome to Forgejo\n"

  private val Bytes: Array[Byte] = Text.getBytes(StandardCharsets.UTF_8)

  private val Encoded: String = JavaBase64.getEncoder.encodeToString(Bytes)

  test("base64 content decodes to the bytes the file holds"):
    assertEquals(FileContent.Base64(Encoded).decoded.map(_.toVector), Some(Bytes.toVector))

  test("base64 content reads back as UTF-8 text"):
    assertEquals(FileContent.Base64(Encoded).text, Some(Text))

  test("the encoded payload is kept verbatim"):
    assertEquals(FileContent.Base64(Encoded).raw, Encoded)

  test("a payload that cannot be base64 answers None instead of throwing"):
    assertEquals(FileContent.Base64("A").decoded, None)

  test("a payload that is not base64 answers None rather than the alphabet characters inside it"):
    assertEquals(FileContent.Base64("not base64 at all!!").decoded, None)

  test("an encoding this library does not implement answers None rather than guessing"):
    assertEquals(FileContent.Opaque(Some("uuencode"), Encoded).decoded, None)

  test("an unimplemented encoding still keeps the payload"):
    assertEquals(FileContent.Opaque(Some("uuencode"), Encoded).raw, Encoded)

  test("base64 with embedded line breaks decodes, since MIME base64 permits them"):
    assertEquals(FileContent.Base64(Encoded.grouped(4).mkString("\n")).text, Some(Text))

  test("whitespace other than CR and LF is not base64, matching Go's decoder"):
    for payload <- List("QU JD", "QUJD\t", "QUJD ", "\u001cQUJD", "QUJD\u2028QUJD") do
      assertEquals(FileContent.Base64(payload).decoded, None, payload)

  test("a CRLF-wrapped MIME payload decodes"):
    val long    = "Forgejo wiki page text. ".repeat(20)
    val wrapped = JavaBase64.getMimeEncoder.encodeToString(long.getBytes(StandardCharsets.UTF_8))
    assert(wrapped.contains("\r\n"), wrapped)
    assertEquals(FileContent.Base64(wrapped).text, Some(long))

  test("an invalid character before or after a line break is rejected during decoding"):
    assertEquals(FileContent.Base64("QU!D\nQUJD").decoded, None)
    assertEquals(FileContent.Base64("QU\nJD!").decoded, None)

  test("isPaddedBase64 skips CR/LF while enforcing padding placement and canonical trailing bits"):
    assert(FileContent.isPaddedBase64(""))
    assert(FileContent.isPaddedBase64("\r\n"))
    assert(FileContent.isPaddedBase64("Y\r\nQ\n=\r="))
    assert(FileContent.isPaddedBase64("aGk=\r\n"))
    assert(!FileContent.isPaddedBase64("QUI"))
    assert(!FileContent.isPaddedBase64("YR=="))
    assert(!FileContent.isPaddedBase64("aGl="))
    assert(!FileContent.isPaddedBase64("AA=A"))
    assert(!FileContent.isPaddedBase64("AA==\nAAAA"))
    assert(!FileContent.isPaddedBase64("YQ== "))

  test("standard base64 '+' and '/' characters decode and pass padding validation"):
    val bytes   = Array[Byte](0xFB.toByte, 0xEF.toByte, 0xBE.toByte, 0xFF.toByte, 0xFF.toByte, 0xFF.toByte)
    val encoded = JavaBase64.getEncoder.encodeToString(bytes)
    assertEquals(encoded, "++++////")
    assert(FileContent.isPaddedBase64(encoded))
    assert(FileContent.isPaddedBase64("+/+/"))
    assertEquals(FileContent.Base64(encoded).decoded.map(_.toVector), Some(bytes.toVector))
    assertEquals(
      FileContent.Base64("+/+/").decoded.map(_.toVector),
      Some(JavaBase64.getDecoder.decode("+/+/").toVector),
    )
