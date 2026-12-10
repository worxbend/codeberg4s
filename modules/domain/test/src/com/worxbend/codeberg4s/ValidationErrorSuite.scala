package com.worxbend.codeberg4s

import munit.FunSuite

final class ValidationErrorSuite extends FunSuite:

  test("the extractor reads a validation failure apart"):
    ValidationError("owner", "must not be blank") match
      case ValidationError(field, message) => assertEquals((field, message), ("owner", "must not be blank"))
