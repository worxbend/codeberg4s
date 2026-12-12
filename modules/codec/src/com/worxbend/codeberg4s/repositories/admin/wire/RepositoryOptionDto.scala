package com.worxbend.codeberg4s.repositories.admin.wire

import com.worxbend.codeberg4s.RepoName
import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.repositories.BranchName
import com.worxbend.codeberg4s.repositories.admin.{
  CreateRepository,
  EditRepository,
  ExternalTrackerSettings,
  ExternalWikiSettings,
  InternalTrackerSettings,
  ObjectFormat,
  TrustModel
}
import com.worxbend.codeberg4s.syntax.discard
import com.worxbend.codeberg4s.users.account.CreateRepository as AccountCreateRepository

import scala.collection.immutable.VectorBuilder

/** Forgejo's `CreateRepoOption` and `EditRepoOption` request models — the bodies of `POST /user/repos` and
  * `PATCH /repos/{owner}/{repo}`.
  *
  * An object rather than a case class, for the reason [[com.worxbend.codeberg4s.issues.wire.CreateIssueOptionDto]]
  * gives: a request model is a rendering, not a value anyone holds. One object for two models because they overlap in
  * `name`, `description`, `private`, `default_branch` and `template`, and rule 4 of
  * [[com.worxbend.codeberg4s.codec.WireConventions]] says a wire spelling is written exactly once.
  *
  * ==Absent means "leave it alone", and only on the edit==
  *
  * `PATCH /repos/{owner}/{repo}` is documented as "Only fields that are set will be changed", so [[renderEdit]] emits
  * nothing for a `None`. That is why every property of [[com.worxbend.codeberg4s.repositories.admin.EditRepository]] is
  * an `Option[Boolean]` rather than a `Boolean`: rendering `false` for an unset flag would turn every unmentioned
  * feature off in one call.
  *
  * [[renderCreate]] is the other way round. `POST /user/repos` has no "leave alone" semantics — the repository does not
  * exist yet — so its Booleans are plain and are always emitted, which makes the request state exactly what it is
  * asking for rather than depending on the instance's defaults.
  */
private[codeberg4s] object RepositoryOptionDto:

  /** The wire key of the repository's name, on both models. */
  val NameKey: String = "name"

  /** The wire key of the repository's description, on both models. */
  val DescriptionKey: String = "description"

  /** The wire key of the visibility flag, on both models. */
  val PrivateKey: String = "private"

  /** The wire key of the template flag, on both models. */
  val TemplateKey: String = "template"

  /** The wire key of the default branch, on both models. */
  val DefaultBranchKey: String = "default_branch"

  /** The wire key of the flag that writes an initial commit. Only `CreateRepoOption` has it. */
  val AutoInitKey: String = "auto_init"

  /** The wire key of the README template. Only `CreateRepoOption` has it. */
  val ReadmeKey: String = "readme"

  /** The wire key of the `.gitignore` templates. Only `CreateRepoOption` has it. */
  val GitignoresKey: String = "gitignores"

  /** The wire key of the licence template. Only `CreateRepoOption` has it. */
  val LicenseKey: String = "license"

  /** The wire key of the issue label set. Only `CreateRepoOption` has it. */
  val IssueLabelsKey: String = "issue_labels"

  /** The wire key of the object format. Only `CreateRepoOption` has it. */
  val ObjectFormatNameKey: String = "object_format_name"

  /** The wire key of the trust model. Only `CreateRepoOption` has it. */
  val TrustModelKey: String = "trust_model"

  /** Shared wire payload for Forgejo's `CreateRepoOption`, reused by
    * [[com.worxbend.codeberg4s.users.account.wire.AccountOptionDto]].
    */
  private[codeberg4s] final case class CreateRepoOption(
      name: RepoName,
      description: Option[String],
      isPrivate: Boolean,
      autoInit: Boolean,
      isTemplate: Boolean,
      defaultBranch: Option[BranchName],
      readme: Option[String],
      gitignores: Option[String],
      license: Option[String],
      issueLabels: Option[String],
      objectFormat: Option[ObjectFormat],
      trustModel: Option[TrustModel],
  )

  /** Bridges both public `CreateRepository` command models into [[CreateRepoOption]]. */
  private[codeberg4s] object CreateRepoOption:

    /** Projects an admin repository-creation command into [[CreateRepoOption]]. */
    def from(command: CreateRepository): CreateRepoOption =
      CreateRepoOption(
        name          = command.name,
        isPrivate     = command.isPrivate,
        autoInit      = command.autoInit,
        isTemplate    = command.isTemplate,
        description   = command.description,
        defaultBranch = command.defaultBranch,
        readme        = command.readme,
        gitignores    = command.gitignores,
        license       = command.license,
        issueLabels   = command.issueLabels,
        objectFormat  = command.objectFormat,
        trustModel    = command.trustModel,
      )

    /** Projects an account repository-creation command into [[CreateRepoOption]]. */
    def from(command: AccountCreateRepository): CreateRepoOption =
      CreateRepoOption(
        name          = command.name,
        description   = command.description,
        isPrivate     = command.isPrivate,
        isTemplate    = command.isTemplate,
        autoInit      = command.autoInit,
        defaultBranch = command.defaultBranch,
        gitignores    = command.gitignores,
        license       = command.license,
        readme        = command.readme,
        issueLabels   = command.issueLabels,
        objectFormat  = command.objectFormat,
        trustModel    = command.trustModel,
      )

  /** Preserves each endpoint suite's pinned JSON key ordering for `CreateRepoOption`. */
  private[codeberg4s] enum CreateRepoFieldOrder:
    case Admin
    case Account

  private type FieldBuilder = VectorBuilder[(String, JsonValue)]

  /** Renders `command` as the JSON body to `POST`.
    *
    * Every Boolean is emitted; every optional string and enum is emitted only when set. See the object note for why the
    * two rules differ from [[renderEdit]]'s.
    */
  def renderCreate(command: CreateRepository): String =
    renderCreateOption(CreateRepoOption.from(command), CreateRepoFieldOrder.Admin)

  /** Renders a `CreateRepoOption` payload using the caller's pinned key order. */
  private[codeberg4s] def renderCreateOption(option: CreateRepoOption, order: CreateRepoFieldOrder): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne(NameKey -> JsonValue.Str(option.name.value)).discard
    order match
      case CreateRepoFieldOrder.Admin   =>
        builder.addOne(PrivateKey -> JsonValue.Bool(option.isPrivate)).discard
        builder.addOne(AutoInitKey -> JsonValue.Bool(option.autoInit)).discard
        builder.addOne(TemplateKey -> JsonValue.Bool(option.isTemplate)).discard
        WireValues.appendStr(builder, DescriptionKey, option.description)
        option.defaultBranch.foreach(branch => builder.addOne(DefaultBranchKey -> JsonValue.Str(branch.value)).discard)
        WireValues.appendStr(builder, ReadmeKey, option.readme)
        WireValues.appendStr(builder, GitignoresKey, option.gitignores)
        WireValues.appendStr(builder, LicenseKey, option.license)
      case CreateRepoFieldOrder.Account =>
        WireValues.appendStr(builder, DescriptionKey, option.description)
        builder.addOne(PrivateKey -> JsonValue.Bool(option.isPrivate)).discard
        builder.addOne(TemplateKey -> JsonValue.Bool(option.isTemplate)).discard
        builder.addOne(AutoInitKey -> JsonValue.Bool(option.autoInit)).discard
        option.defaultBranch.foreach(branch => builder.addOne(DefaultBranchKey -> JsonValue.Str(branch.value)).discard)
        WireValues.appendStr(builder, GitignoresKey, option.gitignores)
        WireValues.appendStr(builder, LicenseKey, option.license)
        WireValues.appendStr(builder, ReadmeKey, option.readme)
    WireValues.appendStr(builder, IssueLabelsKey, option.issueLabels)
    option.objectFormat.foreach(format => builder.addOne(ObjectFormatNameKey -> JsonValue.Str(format.wireValue)).discard)
    option.trustModel.foreach(model => builder.addOne(TrustModelKey -> JsonValue.Str(model.wireValue)).discard)
    Json.render(JsonValue.Obj(builder.result()))

  /** Renders `command` as the JSON body to `PATCH`.
    *
    * Emits only what the command set. An [[com.worxbend.codeberg4s.repositories.admin.EditRepository.Empty]] renders as
    * `{}`, which Forgejo accepts and which changes nothing.
    */
  def renderEdit(command: EditRepository): String =
    val builder          = VectorBuilder[(String, JsonValue)]()
    command.name.foreach(value          => builder.addOne(NameKey -> JsonValue.Str(value.value)).discard)
    WireValues.appendStr(builder, DescriptionKey, command.description)
    WireValues.appendStr(builder, "website", command.website)
    WireValues.appendBool(builder, PrivateKey, command.isPrivate)
    WireValues.appendBool(builder, TemplateKey, command.isTemplate)
    command.defaultBranch.foreach(value => builder.addOne(DefaultBranchKey -> JsonValue.Str(value.value)).discard)
    WireValues.appendBool(builder, "archived", command.archived)
    appendUnitFields(builder, command)
    appendMergeFields(builder, command)
    appendMirrorFields(builder, command)
    appendTrackerFields(builder, command)
    Json.render(JsonValue.Obj(builder.result()))

  private def appendUnitFields(builder: FieldBuilder, command: EditRepository): Unit =
    WireValues.appendBool(builder, "has_issues", command.hasIssues)
    WireValues.appendBool(builder, "has_wiki", command.hasWiki)
    WireValues.appendBool(builder, "has_pull_requests", command.hasPullRequests)
    WireValues.appendBool(builder, "has_projects", command.hasProjects)
    WireValues.appendBool(builder, "has_releases", command.hasReleases)
    WireValues.appendBool(builder, "has_packages", command.hasPackages)
    WireValues.appendBool(builder, "has_actions", command.hasActions)

  private def appendMergeFields(builder: FieldBuilder, command: EditRepository): Unit =
    WireValues.appendBool(builder, "allow_merge_commits", command.allowMergeCommits)
    WireValues.appendBool(builder, "allow_rebase", command.allowRebase)
    WireValues.appendBool(builder, "allow_rebase_explicit", command.allowRebaseExplicit)
    WireValues.appendBool(builder, "allow_squash_merge", command.allowSquashMerge)
    WireValues.appendBool(builder, "allow_fast_forward_only_merge", command.allowFastForwardOnlyMerge)
    WireValues.appendBool(builder, "allow_manual_merge", command.allowManualMerge)
    WireValues.appendBool(builder, "allow_rebase_update", command.allowRebaseUpdate)
    WireValues.appendBool(builder, "autodetect_manual_merge", command.autodetectManualMerge)
    WireValues.appendBool(builder, "default_delete_branch_after_merge", command.defaultDeleteBranchAfterMerge)
    WireValues.appendBool(builder, "default_allow_maintainer_edit", command.defaultAllowMaintainerEdit)
    command.defaultMergeStyle.foreach(style  =>
      builder.addOne("default_merge_style" -> JsonValue.Str(style.wireValue)).discard
    )
    command.defaultUpdateStyle.foreach(style =>
      builder.addOne("default_update_style" -> JsonValue.Str(style.wireValue)).discard
    )
    WireValues.appendBool(builder, "ignore_whitespace_conflicts", command.ignoreWhitespaceConflicts)

  private def appendMirrorFields(builder: FieldBuilder, command: EditRepository): Unit =
    WireValues.appendBool(builder, "enable_prune", command.enablePrune)
    WireValues.appendStr(builder, "mirror_interval", command.mirrorInterval)
    command.wikiBranch.foreach(branch => builder.addOne("wiki_branch" -> JsonValue.Str(branch.value)).discard)
    WireValues.appendBool(builder, "globally_editable_wiki", command.globallyEditableWiki)

  private def appendTrackerFields(builder: FieldBuilder, command: EditRepository): Unit =
    command.externalTracker.foreach(settings => builder.addOne("external_tracker" -> externalTracker(settings)).discard)
    command.externalWiki.foreach(settings    => builder.addOne("external_wiki" -> externalWiki(settings)).discard)
    command.internalTracker.foreach(settings => builder.addOne("internal_tracker" -> internalTracker(settings)).discard)

  private def externalTracker(settings: ExternalTrackerSettings): JsonValue =
    val builder = VectorBuilder[(String, JsonValue)]()
    WireValues.appendStr(builder, "external_tracker_url", settings.url)
    WireValues.appendStr(builder, "external_tracker_format", settings.format)
    WireValues.appendStr(builder, "external_tracker_style", settings.style)
    WireValues.appendStr(builder, "external_tracker_regexp_pattern", settings.regexpPattern)
    JsonValue.Obj(builder.result())

  private def externalWiki(settings: ExternalWikiSettings): JsonValue =
    settings.url match
      case Some(value) => JsonValue.Obj("external_wiki_url" -> JsonValue.Str(value))
      case None        => JsonValue.Obj(Vector.empty)

  private def internalTracker(settings: InternalTrackerSettings): JsonValue =
    val builder = VectorBuilder[(String, JsonValue)]()
    WireValues.appendBool(builder, "enable_time_tracker", settings.enableTimeTracker)
    WireValues.appendBool(builder, "allow_only_contributors_to_track_time", settings.allowOnlyContributorsToTrackTime)
    WireValues.appendBool(builder, "enable_issue_dependencies", settings.enableIssueDependencies)
    JsonValue.Obj(builder.result())
