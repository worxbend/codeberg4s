package com.worxbend.codeberg4s.pulls.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.pulls.DismissReview

import scala.collection.immutable.VectorBuilder

/** Forgejo's `DismissPullReviewOptions` request model — the body of
  * `POST /repos/{owner}/{repo}/pulls/{index}/reviews/{id}/dismissals`.
  *
  * '''Only what the caller set is emitted''', and `priors` is emitted only when `true`: `false` and absent mean the
  * same thing to Forgejo, and sending `"priors": false` would be this library asserting a reach the caller never asked
  * for. An empty body — which is what [[com.worxbend.codeberg4s.pulls.DismissReview.Empty]] renders to — is a valid
  * dismissal with no recorded reason.
  */
private[codeberg4s] object DismissPullReviewOptionsDto:

  /** Renders `command` as the JSON body to `POST`. */
  def render(command: DismissReview): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    WireValues.appendStr(builder, "message", command.message)
    WireValues.appendTrue(builder, "priors", command.priors)
    Json.render(JsonValue.Obj(builder.result()))
