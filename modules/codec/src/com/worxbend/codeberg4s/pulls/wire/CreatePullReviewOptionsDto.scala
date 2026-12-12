package com.worxbend.codeberg4s.pulls.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.pulls.CreateReview
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** Forgejo's `CreatePullReviewOptions` request model — the body of `POST /repos/{owner}/{repo}/pulls/{index}/reviews`.
  *
  * An object rather than a case class, for the reason [[CreatePullRequestOptionDto]] gives.
  *
  * '''Only what the caller set is emitted.''' The definition declares no required property, and every key here means
  * something different when absent: no `event` leaves the review pending, no `commit_id` pins it to whatever the head
  * is at the moment Forgejo handles the request, and no `comments` makes it summary-only. Sending `"body": ""` or
  * `"comments": []` would assert a default this library was never told.
  *
  * The `event` values are [[com.worxbend.codeberg4s.pulls.ReviewState]]'s own wire spellings — upper case with
  * underscores, unlike the rest of the API — written by [[com.worxbend.codeberg4s.pulls.ReviewState.wireValue]] rather
  * than re-spelled here.
  */
private[codeberg4s] object CreatePullReviewOptionsDto:

  /** Renders `command` as the JSON body to `POST`. */
  def render(command: CreateReview): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    WireValues.appendStr(builder, "body", command.body)
    WireValues.appendStrOf(builder, "event", command.event)(_.wireValue)
    WireValues.appendStrOf(builder, "commit_id", command.commit)(_.value)
    if command.comments.nonEmpty then
      builder.addOne("comments" -> JsonValue.Arr(command.comments.map(NewReviewCommentDto.obj))).discard
    Json.render(JsonValue.Obj(builder.result()))
