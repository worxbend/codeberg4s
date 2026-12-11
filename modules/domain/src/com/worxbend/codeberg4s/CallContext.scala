package com.worxbend.codeberg4s

/** Everything a caller needs to identify one attempted API call after it failed.
  *
  * A `CallContext` is attached to every remote failure so that a log line or a bug report identifies the operation
  * without the caller having to reconstruct it.
  *
  * '''Security contract:''' `uri` is redacted by the client's request pipeline before this value is built. It must
  * never contain a token, a password, or a `sudo` parameter. Nothing downstream re-derives a URI from the
  * configuration.
  *
  * @param operation
  *   a stable, greppable operation id such as `"issues.list"`, one per endpoint; it never changes, so it is safe to
  *   alert on
  * @param method
  *   the HTTP method that was used
  * @param uri
  *   the request URI, already redacted
  * @param requestId
  *   the `x-request-id` response header, bounded to [[CodebergError.MaxSnippetLength]]; `None` when the instance sent
  *   none or the operation withholds diagnostics
  * @param durationMs
  *   wall-clock milliseconds measured by the client pipeline around the send; `0` in the context reported before the
  *   request is sent, and `0` with uri `"(uri unknown)"` when the context was made for a failure that never reached the
  *   wire
  */
final case class CallContext(
    operation: String,
    method: HttpMethod,
    uri: String,
    requestId: Option[String],
    durationMs: Long,
)
