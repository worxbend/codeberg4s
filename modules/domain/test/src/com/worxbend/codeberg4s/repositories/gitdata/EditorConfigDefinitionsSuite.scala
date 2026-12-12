package com.worxbend.codeberg4s.repositories.gitdata

import munit.FunSuite

/** Unit tests for [[EditorConfigDefinitions]] case-insensitive lookup branches. */
final class EditorConfigDefinitionsSuite extends FunSuite:

  test("valueOf matches exact, lowercase, and mixed-case map keys case-insensitively"):
    val definitions = EditorConfigDefinitions(
      Map(
        "Indent_Style"    -> "space",
        "MAX_LINE_LENGTH" -> "120",
        "charset"         -> "utf-8",
      )
    )

    assertEquals(definitions.valueOf("Indent_Style"), Some("space"))
    assertEquals(definitions.valueOf("indent_style"), Some("space"))
    assertEquals(definitions.valueOf("  INDENT_STYLE  "), Some("space"))
    assertEquals(definitions.valueOf("max_line_length"), Some("120"))
    assertEquals(definitions.valueOf("Max_Line_Length"), Some("120"))
    assertEquals(definitions.valueOf("CHARSET"), Some("utf-8"))
    assertEquals(definitions.valueOf("missing"), None)
    assertEquals(definitions.isEmpty, false)
