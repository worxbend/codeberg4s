package com.worxbend.codeberg4s

import munit.FunSuite

final class DiagnosticTextSuite extends FunSuite:

  test("prefixLength returns 0 for non-positive limits or empty strings"):
    assertEquals(DiagnosticText.prefixLength("abc", 0), 0)
    assertEquals(DiagnosticText.prefixLength("abc", -3), 0)
    assertEquals(DiagnosticText.prefixLength("", 5), 0)
    assertEquals(DiagnosticText.prefixLength("", -1), 0)

  test("prefixLength returns value.length when the string fits within maxChars"):
    assertEquals(DiagnosticText.prefixLength("abc", 3), 3)
    assertEquals(DiagnosticText.prefixLength("abc", 10), 3)

  test("prefixLength does not split a UTF-16 surrogate pair at the cut boundary"):
    assertEquals(DiagnosticText.prefixLength("a😀b", 2), 1)
    assertEquals(DiagnosticText.prefixLength("😀b", 1), 0)
    assertEquals(DiagnosticText.prefixLength("a😀b", 3), 3)
    assertEquals(DiagnosticText.prefixLength("abcd", 2), 2)

  test("prefix returns empty string for non-positive limits"):
    assertEquals(DiagnosticText.prefix("abc", 0), "")
    assertEquals(DiagnosticText.prefix("abc", -2), "")
    assertEquals(DiagnosticText.prefix("", -1), "")

  test("prefix returns the input unchanged when it fits and truncates safely when it exceeds maxChars"):
    assertEquals(DiagnosticText.prefix("abc", 3), "abc")
    assertEquals(DiagnosticText.prefix("abc", 5), "abc")
    assertEquals(DiagnosticText.prefix("abcdef", 3), "abc")
    assertEquals(DiagnosticText.prefix("a😀b", 2), "a")
    assertEquals(DiagnosticText.prefix("😀b", 1), "")
    assertEquals(DiagnosticText.prefix("a😀b", 3), "a😀")

  test("bound returns empty string for non-positive limits without emitting an ellipsis"):
    assertEquals(DiagnosticText.bound("", -1), "")
    assertEquals(DiagnosticText.bound("abc", 0), "")
    assertEquals(DiagnosticText.bound("abc", -5), "")

  test("bound returns the input unchanged when it fits within maxChars"):
    assertEquals(DiagnosticText.bound("", 3), "")
    assertEquals(DiagnosticText.bound("abc", 3), "abc")
    assertEquals(DiagnosticText.bound("abc", 10), "abc")

  test("bound truncates oversized inputs at maxChars without splitting surrogate pairs and appends an ellipsis"):
    assertEquals(DiagnosticText.bound("abcdef", 3), "abc...")
    assertEquals(DiagnosticText.bound("a😀b", 2), "a...")
    assertEquals(DiagnosticText.bound("😀b", 1), "...")

  test("boundTotal returns empty string for non-positive total limits"):
    assertEquals(DiagnosticText.boundTotal("", 0), "")
    assertEquals(DiagnosticText.boundTotal("", -1), "")
    assertEquals(DiagnosticText.boundTotal("abc", 0), "")
    assertEquals(DiagnosticText.boundTotal("abc", -4), "")

  test("boundTotal returns the input unchanged when it fits within maxTotalChars"):
    assertEquals(DiagnosticText.boundTotal("", 3), "")
    assertEquals(DiagnosticText.boundTotal("a", 1), "a")
    assertEquals(DiagnosticText.boundTotal("abc", 3), "abc")
    assertEquals(DiagnosticText.boundTotal("abcdef", 6), "abcdef")
    assertEquals(DiagnosticText.boundTotal("abcdef", 10), "abcdef")

  test("boundTotal truncates to a prefix of the ellipsis when maxTotalChars is 1 to 3"):
    assertEquals(DiagnosticText.boundTotal("abcd", 1), ".")
    assertEquals(DiagnosticText.boundTotal("abcd", 2), "..")
    assertEquals(DiagnosticText.boundTotal("abcd", 3), "...")

  test("boundTotal keeps total length within maxTotalChars and preserves surrogate pairs"):
    assertEquals(DiagnosticText.boundTotal("abcdef", 5), "ab...")
    assertEquals(DiagnosticText.boundTotal("a😀bcd", 5), "a...")
    assertEquals(DiagnosticText.boundTotal("a😀bcde", 6), "a😀...")
    assertEquals(DiagnosticText.boundTotal("😀bcd", 4), "...")

  test("nonBlankMessage falls back to the exception class name when message is null or blank"):
    assertEquals(DiagnosticText.nonBlankMessage(new IllegalArgumentException()), "java.lang.IllegalArgumentException")
    assertEquals(DiagnosticText.nonBlankMessage(new IllegalArgumentException("")), "java.lang.IllegalArgumentException")
    assertEquals(
      DiagnosticText.nonBlankMessage(new IllegalArgumentException("   \t\n ")),
      "java.lang.IllegalArgumentException",
    )
    assertEquals(
      DiagnosticText.nonBlankMessage(new IllegalArgumentException("\u2003")),
      "java.lang.IllegalArgumentException",
    )
    assertEquals(
      DiagnosticText.nonBlankMessage(new IllegalArgumentException("\u3000")),
      "java.lang.IllegalArgumentException",
    )
    assertEquals(
      DiagnosticText.nonBlankMessage(new IllegalArgumentException("\u00a0")),
      "java.lang.IllegalArgumentException",
    )
    assertEquals(
      DiagnosticText.nonBlankMessage(new IllegalArgumentException("\u2007")),
      "java.lang.IllegalArgumentException",
    )
    assertEquals(
      DiagnosticText.nonBlankMessage(new IllegalArgumentException(" \u2003\u3000\u00a0\u2007\u202f\t\n")),
      "java.lang.IllegalArgumentException",
    )

  test("nonBlankMessage returns the Throwable message when it contains non-blank text"):
    assertEquals(DiagnosticText.nonBlankMessage(new IllegalArgumentException("boom")), "boom")
    assertEquals(DiagnosticText.nonBlankMessage(new IllegalArgumentException("  boom  ")), "  boom  ")
    assertEquals(DiagnosticText.nonBlankMessage(new IllegalArgumentException("\u00a0boom\u2003")), "\u00a0boom\u2003")
