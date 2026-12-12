package com.worxbend.codeberg4s.pulls.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.pulls.MergePullRequest
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** Forgejo's `MergePullRequestOption` request model — the body of `POST /repos/{owner}/{repo}/pulls/{index}/merge`.
  *
  * An object rather than a case class, for the reason [[CreatePullRequestOptionDto]] gives.
  *
  * ==The key names are not snake_case, and that is not a typo==
  *
  * This is one of the request bodies whose spelling breaks the convention (see
  * [[com.worxbend.codeberg4s.miscellaneous.wire.MarkdownOptionDto]] and
  * [[com.worxbend.codeberg4s.miscellaneous.wire.MarkupOptionDto]], which are fully capitalised). Forgejo's Go form
  * binds four of its fields by their '''struct field names''' rather than by a JSON tag, so the wire keys are `Do`,
  * `MergeTitleField`, `MergeMessageField` and `MergeCommitID` — capitalised, mid-word capitals and all — while the
  * remaining four are ordinary snake_case (`head_commit_id`, `delete_branch_after_merge`, `force_merge`,
  * `merge_when_checks_succeed`). The pinned spec's `MergePullRequestOption` definition lists exactly that mix, and its
  * `required` array names `Do`. Renaming any of them to look tidy produces a request Forgejo silently ignores half of.
  *
  * '''Only what the caller set is emitted''', with `Do` always present because [[MergeStyle]] has no absent case. The
  * three flags are emitted only when `true`: `false` and absent mean the same thing to Forgejo, and sending
  * `force_merge: false` would be this library asserting a default it was never told.
  */
private[codeberg4s] object MergePullRequestOptionDto:

  /** Renders `command` as the JSON body to `POST`. */
  def render(command: MergePullRequest): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne("Do" -> JsonValue.Str(command.style.wireValue)).discard
    WireValues.appendStr(builder, "MergeTitleField", command.title)
    WireValues.appendStr(builder, "MergeMessageField", command.message)
    WireValues.appendStrOf(builder, "MergeCommitID", command.mergedCommit)(_.value)
    WireValues.appendStrOf(builder, "head_commit_id", command.headCommit)(_.value)
    WireValues.appendTrue(builder, "delete_branch_after_merge", command.deleteBranchAfterMerge)
    WireValues.appendTrue(builder, "force_merge", command.forceMerge)
    WireValues.appendTrue(builder, "merge_when_checks_succeed", command.mergeWhenChecksSucceed)
    Json.render(JsonValue.Obj(builder.result()))
