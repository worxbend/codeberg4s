package com.worxbend.codeberg4s.repositories.admin.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.repositories.admin.{CreatePushMirror, MigrateRepository, RemoteAuth, TransferRepository}
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** Forgejo's `MigrateRepoOptions` request model — the body of `POST /repos/migrate`.
  *
  * An object rather than a case class, for the reason [[com.worxbend.codeberg4s.issues.wire.CreateIssueOptionDto]]
  * gives: a request model is a rendering, not a value anyone holds.
  *
  * ==This is one of two places a remote credential is written down==
  *
  * [[com.worxbend.codeberg4s.repositories.admin.RemoteCredential.reveal]] is called here and in
  * [[PushMirrorOptionDto]], and nowhere else. What comes out is handed straight to `Json.render`, which escapes it into
  * the request body — so a credential containing a quote, a backslash or a newline survives intact and cannot break out
  * of the JSON string. The rendered body becomes a [[com.worxbend.codeberg4s.core.RequestBody.Json]], which the
  * pipeline never copies into a [[com.worxbend.codeberg4s.CallContext]] or an error.
  *
  * That boundary is defended in two layers. Both [[com.worxbend.codeberg4s.core.RequestBody.Json]] and
  * [[com.worxbend.codeberg4s.core.CodebergRequest]] override `toString` defensively (`RequestBody.Json` reports only
  * its character length, and `CodebergRequest` masks sensitive query parameters and headers while delegating to
  * `RequestBody.toString`), and the pipeline never logs raw `RequestBody.Json.value` or copies it into a
  * [[com.worxbend.codeberg4s.CallContext]], telemetry event, retry record, or error: `CallContext` carries only the
  * operation, method, redacted URI, request id and elapsed time, and transport failures carry the exception message
  * rather than the body. The rendered `String` itself has no `toString` to redact, so the guarantee rests on those
  * defensive `toString` overrides, the absence of any path logging raw body text, and
  * [[com.worxbend.codeberg4s.repositories.admin.RemoteCredential]]'s mask for the command that produced it.
  *
  * `auth_username` and `auth_password` travel together, and `auth_token` alone: they are the two cases of
  * [[com.worxbend.codeberg4s.repositories.admin.RemoteAuth]], so a body carries one form of authentication or none. The
  * previous shape emitted both a password and a token when both were set and left Forgejo to choose, which is a request
  * no caller means.
  *
  * ==What is not emitted==
  *
  * `uid`, which the spec marks "deprecated (only for backwards compatibility)", is not sent. `repo_owner` supersedes it
  * and is what [[com.worxbend.codeberg4s.repositories.admin.MigrateRepository.ownedBy]] sets.
  */
private[codeberg4s] object MigrateRepoOptionsDto:

  /** The wire key of the remote to fetch from. */
  val CloneAddressKey: String = "clone_addr"

  /** The wire key the remote's password travels under. */
  val AuthPasswordKey: String = "auth_password"

  /** The wire key the remote's token travels under. */
  val AuthTokenKey: String = "auth_token"

  /** Renders `command` as the JSON body to `POST`.
    *
    * The returned string contains any credential in the clear, because that is what has to reach the instance. It is
    * consumed immediately by the request builder and is never logged, never stored and never put in a failure.
    *
    * The two required properties and all nine `Boolean` flags (`private`, `mirror`, `lfs` and the six content flags)
    * are always emitted; everything else only when set. The flags are unconditional so that a migration states what it
    * wants copied rather than depending on the instance's defaults.
    */
  def render(command: MigrateRepository): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne(CloneAddressKey -> JsonValue.Str(command.cloneAddress)).discard
    builder.addOne("repo_name" -> JsonValue.Str(command.repoName.value)).discard
    builder.addOne("private" -> WireValues.bool(command.isPrivate)).discard
    builder.addOne("mirror" -> WireValues.bool(command.isMirror)).discard
    builder.addOne("lfs" -> WireValues.bool(command.lfs)).discard
    builder.addOne("issues" -> WireValues.bool(command.includesIssues)).discard
    builder.addOne("labels" -> WireValues.bool(command.includesLabels)).discard
    builder.addOne("milestones" -> WireValues.bool(command.includesMilestones)).discard
    builder.addOne("pull_requests" -> WireValues.bool(command.includesPullRequests)).discard
    builder.addOne("releases" -> WireValues.bool(command.includesReleases)).discard
    builder.addOne("wiki" -> WireValues.bool(command.includesWiki)).discard
    WireValues.appendStrOf(builder, "repo_owner", command.repoOwner)(_.value)
    WireValues.appendStr(builder, "description", command.description)
    WireValues.appendStrOf(builder, "service", command.service)(_.wireValue)
    command.auth.foreach(appendAuthFields(builder, _))
    WireValues.appendStr(builder, "mirror_interval", command.mirrorInterval)
    WireValues.appendStr(builder, "lfs_endpoint", command.lfsEndpoint)
    Json.render(JsonValue.Obj(builder.result()))

  /** The keys one form of authentication becomes: a username and password together, or a token alone. */
  private def appendAuthFields(builder: VectorBuilder[(String, JsonValue)], auth: RemoteAuth): Unit =
    auth match
      case RemoteAuth.Password(username, password) =>
        builder.addOne("auth_username" -> JsonValue.Str(username)).discard
        builder.addOne(AuthPasswordKey -> JsonValue.Str(password.reveal)).discard
      case RemoteAuth.Token(token)                 =>
        builder.addOne(AuthTokenKey -> JsonValue.Str(token.reveal)).discard

/** Forgejo's `TransferRepoOption` request model — the body of `POST /repos/{owner}/{repo}/transfer`.
  *
  * `new_owner` is the model's single required property and is always emitted. `team_ids` is emitted only when the
  * command names a team: an empty array and an absent key are the same request to Forgejo, and sending `[]` would
  * suggest the caller meant something by it.
  */
private[codeberg4s] object TransferRepoOptionDto:

  /** The wire key of the account receiving the repository. */
  val NewOwnerKey: String = "new_owner"

  /** The wire key of the teams granted access afterwards. */
  val TeamIdsKey: String = "team_ids"

  /** Renders `command` as the JSON body to `POST`. */
  def render(command: TransferRepository): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne(NewOwnerKey -> JsonValue.Str(command.newOwner.value)).discard
    if command.teamIds.nonEmpty then
      builder.addOne(TeamIdsKey -> WireValues.identifiersOf(command.teamIds)(_.value)).discard
    Json.render(JsonValue.Obj(builder.result()))

/** Forgejo's `CreatePushMirrorOption` request model — the body of `POST /repos/{owner}/{repo}/push_mirrors`.
  *
  * The second of the two places a [[com.worxbend.codeberg4s.repositories.admin.RemoteCredential]] is written down; see
  * [[MigrateRepoOptionsDto]] for what that means and why it is safe.
  *
  * `remote_address` is emitted unconditionally even though the spec declares nothing required, because a mirror without
  * one has nowhere to push — see [[com.worxbend.codeberg4s.repositories.admin.CreatePushMirror.to]]. The two Booleans
  * are emitted unconditionally so the request states what it wants rather than depending on the instance's defaults.
  */
private[codeberg4s] object PushMirrorOptionDto:

  /** The wire key of the remote being pushed to. */
  val RemoteAddressKey: String = "remote_address"

  /** The wire key the remote's password travels under. */
  val RemotePasswordKey: String = "remote_password"

  /** Renders `command` as the JSON body to `POST`.
    *
    * The returned string contains the credential in the clear when the command carries one. It is consumed immediately
    * by the request builder and is never logged, never stored and never put in a failure.
    */
  def render(command: CreatePushMirror): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne(RemoteAddressKey -> JsonValue.Str(command.remoteAddress)).discard
    builder.addOne("sync_on_commit" -> WireValues.bool(command.syncOnCommit)).discard
    builder.addOne("use_ssh" -> WireValues.bool(command.useSsh)).discard
    WireValues.appendStr(builder, "remote_username", command.remoteUsername)
    WireValues.appendStrOf(builder, RemotePasswordKey, command.remoteCredential)(_.reveal)
    WireValues.appendStr(builder, "interval", command.interval)
    WireValues.appendStr(builder, "branch_filter", command.branchFilter)
    Json.render(JsonValue.Obj(builder.result()))
