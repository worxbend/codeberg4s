package com.worxbend.codeberg4s.repositories.wire

import com.worxbend.codeberg4s.WireVocabulary
import com.worxbend.codeberg4s.repositories.FileContent

/** The one reading of Forgejo's `content` and `encoding` wire pair, shared by every DTO that carries it. */
private[repositories] object FileContentWire:

  /** Pairs `content` with `encoding`, since neither means anything alone.
    *
    * An unrecognised encoding keeps the payload verbatim rather than dropping it — see
    * [[com.worxbend.codeberg4s.repositories.FileContent.Opaque]].
    */
  def of(content: Option[String], encoding: Option[String]): Option[FileContent] =
    content.map: payload =>
      encoding.map(value => WireVocabulary.asciiLowerCase(value.trim)) match
        case Some("base64") => FileContent.Base64(payload)
        case _              => FileContent.Opaque(encoding, payload)
