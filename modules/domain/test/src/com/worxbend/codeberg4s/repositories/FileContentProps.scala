package com.worxbend.codeberg4s.repositories

import com.worxbend.codeberg4s.PropertyBase
import com.worxbend.codeberg4s.repositories.admin.FileBytes

import org.scalacheck.Arbitrary.arbitrary
import org.scalacheck.Gen
import org.scalacheck.Prop.AnyOperators
import org.scalacheck.Prop.forAll

import java.util.Base64 as JavaBase64

/** What `FileContent.decoded` promises: whatever a standard encoder produces, unwrapped or CRLF-wrapped, decodes back
  * to the bytes it encoded. Random bytes reach the `+` and `/` corners of the alphabet.
  */
final class FileContentProps extends PropertyBase:

  private val bytes: Gen[Array[Byte]] = Gen.listOf(arbitrary[Byte]).map(_.toArray)

  property("an unwrapped standard encoding decodes to the bytes it encoded".tag(Property)):
    forAll(bytes) { original =>
      FileContent.Base64(JavaBase64.getEncoder.encodeToString(original)).decoded.map(_.toVector) ?= Some(
        original.toVector
      )
    }

  property("a CRLF-wrapped MIME encoding decodes to the bytes it encoded".tag(Property)):
    forAll(bytes) { original =>
      FileContent.Base64(JavaBase64.getMimeEncoder.encodeToString(original)).decoded.map(_.toVector) ?= Some(
        original.toVector
      )
    }

  property("what FileBytes encodes, FileContent decodes".tag(Property)):
    forAll(bytes) { original =>
      FileContent.Base64(FileBytes.ofBytes(original).base64).decoded.map(_.toVector) ?= Some(original.toVector)
    }
