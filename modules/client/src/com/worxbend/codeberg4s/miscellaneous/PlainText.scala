package com.worxbend.codeberg4s.miscellaneous

import com.worxbend.codeberg4s.client.PlainText as CanonicalPlainText
import com.worxbend.codeberg4s.core.Decode

/** Binary-compatibility forwarder to [[com.worxbend.codeberg4s.client.PlainText]]. */
private[codeberg4s] object PlainText:

  /** Forwards to [[com.worxbend.codeberg4s.client.PlainText.decoder]]. */
  val decoder: Decode[String] =
    CanonicalPlainText.decoder

  /** Forwards to [[com.worxbend.codeberg4s.client.PlainText.decodedAs]]. */
  def decodedAs[A](interpret: String => A): Decode[A] =
    CanonicalPlainText.decodedAs(interpret)
