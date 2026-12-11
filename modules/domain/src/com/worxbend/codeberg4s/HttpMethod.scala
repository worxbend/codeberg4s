package com.worxbend.codeberg4s

/** The HTTP methods this library issues.
  *
  * The domain deliberately owns this type rather than borrowing one from a transport library: nothing below the
  * transport adapter should depend on sttp's `Method`.
  */
enum HttpMethod:
  case Get, Head, Post, Put, Patch, Delete

  /** The uppercase name to put on the wire, for example `"GET"`. */
  def wireName: String =
    this match
      case Get    => "GET"
      case Head   => "HEAD"
      case Post   => "POST"
      case Put    => "PUT"
      case Patch  => "PATCH"
      case Delete => "DELETE"

  /** Whether the method is *safe* in the RFC 9110 sense: it has no intended side effect on the server.
    *
    * Safe methods are always eligible for automatic retry. Whether a mutating request is retried is decided per
    * operation by the library, for the few operations where repeating is harmless; each such operation says so in its
    * Scaladoc. There is no per-call opt-in, because Forgejo offers no idempotency keys.
    */
  def isSafe: Boolean =
    this match
      case Get  | Head                 => true
      case Post | Put | Patch | Delete => false
