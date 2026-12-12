package com.worxbend.codeberg4s.repositories.access.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.repositories.access.{
  BranchProtectionSettings,
  CreateBranchProtection,
  EditBranchProtection
}
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** The twenty-three tunables both branch protection request models share, rendered once.
  *
  * `CreateBranchProtectionOption` and `EditBranchProtectionOption` differ by exactly two properties — the create model
  * also declares `rule_name` and the deprecated `branch_name` — so everything else is emitted from here and the two
  * renderers below add only what is theirs. That is not just economy: a switch that reached the create body and not the
  * edit body would be a rule a caller could set and never change.
  *
  * ==Only what the caller stated is emitted==
  *
  * A field the caller left unset is absent from the body, not `false`. On a `PATCH` that is the whole point — Forgejo
  * leaves an absent property alone, and a body naming all twenty-three would reset every switch the caller did not
  * mention. On a `POST` it means Forgejo's own defaults apply, which is what a caller who said nothing asked for.
  *
  * ==An empty array is emitted, and it means "clear this list"==
  *
  * `Some(Vector.empty)` renders as `[]` and not as absence. Emptying a whitelist is a thing a caller does on purpose,
  * and folding it into "no change" would make the tightening of a rule silently do nothing. `None` is how "leave it" is
  * spelled.
  *
  * Every key comes from [[BranchProtectionWire]]; see that object for why, and for the one name that is singular where
  * its neighbours are plural.
  */
private[wire] object BranchProtectionSettingsDto:

  private type FieldBuilder = VectorBuilder[(String, JsonValue)]

  /** Appends the stated tunables as JSON fields, in the order the spec declares them.
    *
    * The order is stable so that a rendered body can be asserted as an exact string — a renderer's product is bytes,
    * and a test that re-parsed them would not notice a key that moved.
    */
  def appendFields(builder: FieldBuilder, settings: BranchProtectionSettings): Unit =
    WireValues.appendBool(builder, BranchProtectionWire.EnablePush, settings.enablePush)
    WireValues.appendBool(builder, BranchProtectionWire.EnablePushWhitelist, settings.enablePushWhitelist)
    appendStringsOf(builder, BranchProtectionWire.PushWhitelistUsernames, settings.pushWhitelistUsernames)(_.value)
    appendStringsOf(builder, BranchProtectionWire.PushWhitelistTeams, settings.pushWhitelistTeams)(_.value)
    WireValues.appendBool(builder, BranchProtectionWire.PushWhitelistDeployKeys, settings.pushWhitelistDeployKeys)
    WireValues.appendBool(builder, BranchProtectionWire.EnableMergeWhitelist, settings.enableMergeWhitelist)
    appendStringsOf(builder, BranchProtectionWire.MergeWhitelistUsernames, settings.mergeWhitelistUsernames)(_.value)
    appendStringsOf(builder, BranchProtectionWire.MergeWhitelistTeams, settings.mergeWhitelistTeams)(_.value)
    WireValues.appendBool(builder, BranchProtectionWire.EnableStatusCheck, settings.enableStatusCheck)
    appendStrings(builder, BranchProtectionWire.StatusCheckContexts, settings.statusCheckContexts)
    settings.requiredApprovals match
      case Some(count) =>
        builder.addOne(BranchProtectionWire.RequiredApprovals -> WireValues.whole(count.value)).discard
      case None        => ()
    WireValues.appendBool(builder, BranchProtectionWire.EnableApprovalsWhitelist, settings.enableApprovalsWhitelist)
    appendStringsOf(builder, BranchProtectionWire.ApprovalsWhitelistUsernames, settings.approvalsWhitelistUsernames)(
      _.value
    )
    appendStringsOf(builder, BranchProtectionWire.ApprovalsWhitelistTeams, settings.approvalsWhitelistTeams)(_.value)
    WireValues.appendBool(builder, BranchProtectionWire.BlockOnRejectedReviews, settings.blockOnRejectedReviews)
    WireValues.appendBool(
      builder,
      BranchProtectionWire.BlockOnOfficialReviewRequests,
      settings.blockOnOfficialReviewRequests,
    )
    WireValues.appendBool(builder, BranchProtectionWire.BlockOnOutdatedBranch, settings.blockOnOutdatedBranch)
    WireValues.appendBool(builder, BranchProtectionWire.DismissStaleApprovals, settings.dismissStaleApprovals)
    WireValues.appendBool(builder, BranchProtectionWire.IgnoreStaleApprovals, settings.ignoreStaleApprovals)
    WireValues.appendBool(builder, BranchProtectionWire.RequireSignedCommits, settings.requireSignedCommits)
    WireValues.appendStr(builder, BranchProtectionWire.ProtectedFilePatterns, settings.protectedFilePatterns)
    WireValues.appendStr(builder, BranchProtectionWire.UnprotectedFilePatterns, settings.unprotectedFilePatterns)
    WireValues.appendBool(builder, BranchProtectionWire.ApplyToAdmins, settings.applyToAdmins)

  private def appendStrings(builder: FieldBuilder, key: String, values: Option[Vector[String]]): Unit =
    values match
      case Some(items) => builder.addOne(key -> WireValues.strings(items)).discard
      case None        => ()

  private def appendStringsOf[A](builder: FieldBuilder, key: String, values: Option[Vector[A]])(
      extract: A => String
  ): Unit =
    values match
      case Some(items) => builder.addOne(key -> WireValues.stringsOf(items)(extract)).discard
      case None        => ()

/** Forgejo's `CreateBranchProtectionOption` request model — the body of
  * `POST /repos/{owner}/{repo}/branch_protections`.
  *
  * An object rather than a case class, for the reason [[com.worxbend.codeberg4s.issues.wire.CreateIssueOptionDto]]
  * gives: a request model is a rendering, not a value anyone holds.
  *
  * `rule_name` is always emitted, because a rule without one matches nothing —
  * [[com.worxbend.codeberg4s.repositories.access.CreateBranchProtection.on]] is why it cannot be missing. The
  * deprecated `branch_name` is emitted only when the caller explicitly asked for it; see
  * [[com.worxbend.codeberg4s.repositories.access.CreateBranchProtection.legacyBranchName]]. Everything else comes from
  * [[BranchProtectionSettingsDto]].
  */
private[codeberg4s] object CreateBranchProtectionOptionDto:

  /** Renders `command` as the JSON body to `POST`. */
  def render(command: CreateBranchProtection): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne(BranchProtectionWire.RuleName -> JsonValue.Str(command.ruleName.value)).discard
    command.legacyBranchName match
      case Some(branch) => builder.addOne(BranchProtectionWire.BranchName -> JsonValue.Str(branch.value)).discard
      case None         => ()
    BranchProtectionSettingsDto.appendFields(builder, command.settings)
    Json.render(JsonValue.Obj(builder.result()))

/** Forgejo's `EditBranchProtectionOption` request model — the body of
  * `PATCH /repos/{owner}/{repo}/branch_protections/{name}`.
  *
  * The whole body is [[BranchProtectionSettingsDto]] and nothing else: the spec's edit model declares neither
  * `rule_name` nor `branch_name`, so a rule cannot be renamed through this endpoint and this renderer has no way to
  * try.
  *
  * A command that states nothing renders to `{}`. That is deliberate — see
  * [[com.worxbend.codeberg4s.repositories.access.EditBranchProtection.Nothing]] — and it is the reading that cannot
  * accidentally unprotect a branch.
  */
private[codeberg4s] object EditBranchProtectionOptionDto:

  /** Renders `command` as the JSON body to `PATCH`. */
  def render(command: EditBranchProtection): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    BranchProtectionSettingsDto.appendFields(builder, command.settings)
    Json.render(JsonValue.Obj(builder.result()))
