package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.ValidationError
import com.worxbend.codeberg4s.issues.{
  AttachmentKind,
  IssueKind,
  IssueSearchSort,
  IssueStateChange,
  LifecycleState,
  StateFilter
}
import com.worxbend.codeberg4s.notifications.NotificationSubjectFilter
import com.worxbend.codeberg4s.organizations.{OrganizationLabelSort, TeamPermission}
import com.worxbend.codeberg4s.pulls.{DiffFormat, MergeStyle, PullRequestSort, UpdateStyle}
import com.worxbend.codeberg4s.repositories.access.CollaboratorPermission
import com.worxbend.codeberg4s.repositories.actions.{ActionStatus, JobLogFormat, RunnerStatus}
import com.worxbend.codeberg4s.repositories.admin.{
  ActivityOperation,
  FileBytes,
  FileOperation,
  MigrationService,
  ObjectFormat,
  TrustModel
}
import com.worxbend.codeberg4s.repositories.gitdata.{CommitStatusSort, CommitStatusState}
import com.worxbend.codeberg4s.repositories.hooks.HookType
import com.worxbend.codeberg4s.repositories.{CommitSha, ContentPath, RepositorySearchSort, SortDirection}
import com.worxbend.codeberg4s.users.account.RepositoryOrder
import com.worxbend.codeberg4s.users.{UserSearchSort, UserVisibility}

import munit.FailException
import munit.FunSuite

import java.nio.charset.StandardCharsets
import java.util.Locale

/** Checks every domain `wireValue` spelling against the enum lists `spec/swagger.v1.json` declares.
  *
  * A round trip (`parse(v.wireValue) == Some(v)`) passes for a misspelling or for two swapped spellings, because
  * `parse` is derived from `wireValue`. The spec is an independent oracle, so each row here compares the '''whole
  * set''' of a domain enum's spellings with the spec's list for the property or parameter that enum is sent as.
  *
  * The spec is outranked by the golden fixtures (see [[GoldenFixtures]]), so a row that fails is a question to answer,
  * not an automatic library fix. A domain enum that deliberately models more than the spec names its extra spellings in
  * [[WireEnumSpecSuite.Row.beyondSpec]], with the reason beside the row.
  *
  * `build.mill` puts `spec/` on this module's '''test''' classpath only; no published jar carries the spec.
  */
final class WireEnumSpecSuite extends FunSuite:
  import WireEnumSpecSuite.*

  private lazy val spec: JsonValue =
    val stream = Option(getClass.getResourceAsStream(SpecResource)).getOrElse(fail(s"missing $SpecResource"))
    val body   =
      try String(stream.readAllBytes(), StandardCharsets.UTF_8)
      finally stream.close()
    Json.parse(body).fold(failure => fail(s"$SpecResource does not parse: $failure"), identity)

  /** The `enum` list at `location`, or on its `items` for an array-typed parameter such as `status`; fails the test
    * when the spec has no such list.
    */
  private def specEnum(location: SpecLocation): Set[String] =
    val declaration = location match
      case SpecLocation.Property(definition, property) =>
        spec.field("definitions").flatMap(_.field(definition)).flatMap(_.field("properties")).flatMap(_.field(property))
      case SpecLocation.Parameter(path, method, name)  =>
        spec
          .field("paths")
          .flatMap(_.field(path))
          .flatMap(_.field(method))
          .flatMap(_.field("parameters"))
          .flatMap(_.arrOpt)
          .flatMap(_.find(_.field("name").flatMap(_.strOpt).exists(_.contentEquals(name))))

    val enumList = declaration.flatMap(node => node.field("enum").orElse(node.field("items").flatMap(_.field("enum"))))

    enumList.flatMap(_.arrOpt) match
      case Some(values) => values.flatMap(_.strOpt).toSet
      case None         => fail(s"the spec declares no enum at $location")

  test("the spec helper reads a known enum exactly"):
    assertEquals(specEnum(SpecLocation.Property("Attachment", "type")), Set("attachment", "external"))

  test("the spec helper fails on a location with no enum"):
    intercept[FailException](specEnum(SpecLocation.Property("Attachment", "name")))

  Rows.foreach: row =>
    test(s"${row.label} spells exactly what ${row.location} declares"):
      assertEquals(row.domain, specEnum(row.location) ++ row.beyondSpec)

object WireEnumSpecSuite:

  private val SpecResource = "/swagger.v1.json"

  /** Where an enum list sits in the spec: on a definition's property, or on an operation's parameter. */
  private enum SpecLocation:
    case Property(definition: String, property: String)
    case Parameter(path: String, method: String, name: String)

    override def toString: String = this match
      case Property(definition, property) => s"definitions/$definition/properties/$property"
      case Parameter(path, method, name)  => s"${method.toUpperCase(Locale.ROOT)} $path ?$name"

  /** One domain enum against one spec list.
    *
    * @param domain
    *   every spelling the domain enum can produce for its known (non-`Other`) cases
    * @param beyondSpec
    *   spellings the domain models on purpose although the spec's list omits them; empty for an exact match
    */
  private final case class Row(
      label: String,
      domain: Set[String],
      location: SpecLocation,
      beyondSpec: Set[String] = Set.empty,
  )

  private def property(definition: String, name: String) = SpecLocation.Property(definition, name)

  private def query(path: String, name: String) = SpecLocation.Parameter(path, "get", name)

  private def orFail[A](result: Either[ValidationError, A]): A =
    result.fold(error => throw IllegalStateException(s"bad test fixture: $error"), identity)

  /** One value per [[FileOperation]] case; the payloads are irrelevant, only the case decides the spelling. */
  private val fileOperations: List[FileOperation] =
    val path = orFail(ContentPath.from("a.txt"))
    val sha  = orFail(CommitSha.from("aaaa"))
    List(
      FileOperation.Create(path, FileBytes.ofText("a")),
      FileOperation.Update(path, FileBytes.ofText("a"), sha, None),
      FileOperation.Delete(path, sha),
    )

  private val Rows: List[Row] = List(
    // Definition-level enums.
    Row("RunnerStatus", RunnerStatus.values.map(_.wireValue).toSet, property("ActionRunner", "status")),
    Row("ActivityOperation", ActivityOperation.values.map(_.wireValue).toSet, property("Activity", "op_type")),
    Row(
      "CollaboratorPermission",
      CollaboratorPermission.values.map(_.wireName).toSet,
      property("AddCollaboratorOption", "permission"),
    ),
    Row(
      "TeamPermission",
      TeamPermission.values.map(_.wireName).toSet,
      property("Team", "permission"),
    ),
    Row(
      "UserVisibility",
      UserVisibility.values.map(_.wireName).toSet,
      property("CreateOrgOption", "visibility"),
    ),
    Row(
      "IssueStateChange",
      IssueStateChange.values.map(_.wireValue).toSet,
      property("CreateMilestoneOption", "state"),
    ),
    Row(
      "LifecycleState",
      Set(LifecycleState.OpenWire, LifecycleState.ClosedWire),
      property("CreateMilestoneOption", "state"),
    ),
    // `Other` carries an unrecognised spelling verbatim, so only the two known cases are listed.
    Row(
      "AttachmentKind",
      Set(AttachmentKind.Uploaded, AttachmentKind.External).map(_.wireValue),
      property("Attachment", "type"),
    ),
    Row("FileOperation", fileOperations.map(_.wireValue).toSet, property("ChangeFileOperation", "operation")),
    // `Other` carries an unrecognised spelling verbatim, so only the known cases are listed.
    Row(
      "HookType",
      Set(
        HookType.Forgejo,
        HookType.Gitea,
        HookType.Gogs,
        HookType.Slack,
        HookType.Discord,
        HookType.Dingtalk,
        HookType.MsTeams,
        HookType.Telegram,
        HookType.Feishu,
        HookType.WeChatWork,
        HookType.Packagist,
      ).map(_.wireValue),
      property("CreateHookOption", "type"),
    ),
    Row("ObjectFormat", ObjectFormat.values.map(_.wireValue).toSet, property("CreateRepoOption", "object_format_name")),
    Row("TrustModel", TrustModel.values.map(_.wireValue).toSet, property("CreateRepoOption", "trust_model")),
    // `rebase-update-only` is a repository default (`default_merge_style`, whose description lists it), never a
    // merge request's `Do`; see the MergeStyle type note.
    Row(
      "MergeStyle",
      MergeStyle.values.map(_.wireValue).toSet,
      property("MergePullRequestOption", "Do"),
      beyondSpec = Set("rebase-update-only"),
    ),
    Row("MigrationService", MigrationService.values.map(_.wireValue).toSet, property("MigrateRepoOptions", "service")),
    // Parameter-level enums.
    Row("UserSearchSort", UserSearchSort.values.map(_.wireValue).toSet, query("/users/search", "sort")),
    Row(
      "NotificationSubjectFilter",
      NotificationSubjectFilter.values.map(_.wireValue).toSet,
      query("/notifications", "subject-type"),
    ),
    Row("OrganizationLabelSort", OrganizationLabelSort.values.map(_.wireValue).toSet, query("/orgs/{org}/labels", "sort")),
    Row("StateFilter", StateFilter.values.map(_.wireValue).toSet, query("/repos/{owner}/{repo}/issues", "state")),
    Row("IssueKind", IssueKind.values.map(_.wireValue).toSet, query("/repos/{owner}/{repo}/issues", "type")),
    Row("IssueSearchSort", IssueSearchSort.values.map(_.wireValue).toSet, query("/repos/issues/search", "sort")),
    Row("RepositorySearchSort", RepositorySearchSort.values.map(_.wireValue).toSet, query("/repos/search", "sort")),
    Row("SortDirection", SortDirection.values.map(_.wireValue).toSet, query("/repos/search", "order")),
    Row("ActionStatus", ActionStatus.values.map(_.wireValue).toSet, query("/repos/{owner}/{repo}/actions/runs", "status")),
    Row(
      "JobLogFormat",
      JobLogFormat.values.map(_.wireValue).toSet,
      query("/repos/{owner}/{repo}/actions/jobs/{job_id}/logs", "format"),
    ),
    Row(
      "CommitStatusSort",
      CommitStatusSort.values.map(_.wireValue).toSet,
      query("/repos/{owner}/{repo}/commits/{ref}/statuses", "sort"),
    ),
    // `skipped` is documented in Forgejo's CommitStatusState description and sent on responses, though omitted from
    // the query parameter enum; see the CommitStatusState / CommitStatusQuery notes.
    Row(
      "CommitStatusState",
      CommitStatusState.values.map(_.wireName).toSet,
      query("/repos/{owner}/{repo}/commits/{ref}/statuses", "state"),
      beyondSpec = Set("skipped"),
    ),
    Row(
      "DiffFormat",
      DiffFormat.values.map(_.wireValue).toSet,
      query("/repos/{owner}/{repo}/pulls/{index}.{diffType}", "diffType"),
    ),
    Row("PullRequestSort", PullRequestSort.values.map(_.wireValue).toSet, query("/repos/{owner}/{repo}/pulls", "sort")),
    Row(
      "UpdateStyle",
      UpdateStyle.values.map(_.wireValue).toSet,
      SpecLocation.Parameter("/repos/{owner}/{repo}/pulls/{index}/update", "post", "style"),
    ),
    // `Default` sends no `order_by` at all (`wireValue` is `None`), so it contributes no spelling.
    Row("RepositoryOrder", RepositoryOrder.values.flatMap(_.wireValue).toSet, query("/user/repos", "order_by")),
  )
