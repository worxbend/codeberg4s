package com.worxbend.codeberg4s.core

/** The port every transport adapter implements — the single hole through which this library reaches the network.
  *
  * '''Failure contract.''' A `Left` means no complete response was produced: DNS, TLS, connection, timeout, or a body
  * that passed the bound the caller asked for and was abandoned part-read. Every HTTP status, including `4xx` and
  * `5xx`, arrives as a `Right`; deciding what a status means belongs to [[StatusMapping]], not to the adapter. An
  * implementation must therefore not throw for non-fatal transport failures (fatal errors and unsafe cleanup graphs
  * still propagate) and must not translate a status into a failure.
  *
  * '''Security contract.''' `redactedUri` is what gets recorded in a [[com.worxbend.codeberg4s.CallContext]], so an
  * implementation must log or report that value and never the URI it actually dialled — see [[Redaction.uri]]. Adding
  * the `Authorization` header is the adapter's job. Core also assumes, without checking, that every implementation:
  *   - drops any `Authorization` or `Proxy-Authorization` entry in `request.headers` before it applies the configured
  *     [[com.worxbend.codeberg4s.auth.Auth]];
  *   - never follows redirects, so a `3xx` arrives as a `Right` response;
  *   - scrubs the configured credentials from any failure detail it reports;
  *   - never logs or renders `request` or its body, because `request.body` can carry credential material (Actions
  *     secret values, a migration's `auth_password` or `auth_token`, push-mirror passwords).
  *
  * `com.worxbend.codeberg4s.transport.SttpHttpPort` is the reference implementation.
  *
  * @tparam F
  *   the effect the client runs in
  */
trait HttpPort[F[_]]:

  /** Sends `request` and returns the response, or the classified reason no response arrived.
    *
    * @param request
    *   the call to make, with unencoded path segments and no client `Authorization` header (note that `request.body`
    *   may still carry credential material)
    * @param redactedUri
    *   the URI as it may be shown to a human, already percent-encoded and stripped of credential material
    * @param maxBodyBytes
    *   how many bytes of response body the caller is willing to hold. The bound belongs to the call rather than to the
    *   adapter because it differs per operation: an archive download asks for
    *   [[com.worxbend.codeberg4s.CodebergConfig.maxDownloadBodyBytes]] where every other call asks for the smaller
    *   [[com.worxbend.codeberg4s.CodebergConfig.maxResponseBodyBytes]]. An implementation that reads more than this
    *   must abandon the body as [[com.worxbend.codeberg4s.TransportCause.ResponseTooLarge]]
    */
  def send(
      request: CodebergRequest,
      redactedUri: String,
      maxBodyBytes: Long,
  ): F[Either[TransportFailure, CodebergResponse]]

/** Internal marker for [[HttpPort]] implementations that ignore `redactedUri` because they neither log nor report it.
  *
  * Kept package-private so the published [[HttpPort]] trait stays binary-compatible with `0.1.1`.
  */
private[codeberg4s] trait IgnoresRedactedUri
