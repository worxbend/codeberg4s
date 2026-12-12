package com.worxbend.codeberg4s.client

import com.worxbend.codeberg4s.core.ResponseBody
import com.worxbend.codeberg4s.miscellaneous.PlainText as LegacyPlainText

import munit.FunSuite

final class PlainTextSuite extends FunSuite:

  test("decoder returns the body text unchanged without trimming"):
    val body = ResponseBody.utf8("  -----BEGIN PGP PUBLIC KEY BLOCK-----\n")

    assertEquals(PlainText.decoder(body), Right("  -----BEGIN PGP PUBLIC KEY BLOCK-----\n"))
    assertEquals(LegacyPlainText.decoder(body), Right("  -----BEGIN PGP PUBLIC KEY BLOCK-----\n"))

  test("decodedAs transforms the body text and preserves legacy forwarder parity"):
    val body = ResponseBody.utf8("challenge-token")

    assertEquals(PlainText.decodedAs(_.length)(body), Right(15))
    assertEquals(LegacyPlainText.decodedAs(_.length)(body), Right(15))
