package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.issues.wire.*
import com.worxbend.codeberg4s.miscellaneous.wire.*
import com.worxbend.codeberg4s.notifications.wire.*
import com.worxbend.codeberg4s.organizations.wire.*
import com.worxbend.codeberg4s.pulls.wire.*
import com.worxbend.codeberg4s.quota.wire.*
import com.worxbend.codeberg4s.repositories.access.wire.*
import com.worxbend.codeberg4s.repositories.actions.wire.*
import com.worxbend.codeberg4s.repositories.admin.wire.*
import com.worxbend.codeberg4s.repositories.gitdata.wire.*
import com.worxbend.codeberg4s.repositories.hooks.wire.*
import com.worxbend.codeberg4s.repositories.wire.*
import com.worxbend.codeberg4s.users.account.wire.*
import com.worxbend.codeberg4s.users.social.wire.*
import com.worxbend.codeberg4s.users.wire.*
import com.worxbend.codeberg4s.wire.ServerVersionDto

import org.scalacheck.Gen
import org.scalacheck.Prop
import org.scalacheck.Prop.forAll

/** Totality properties for wire DTOs across all domain groups.
  *
  * Every response DTO in these groups must convert arbitrary malformed bodies, truncated payloads, and objects with
  * unexpected field kinds into either a domain value or a bounded [[DecodeFailure]] rooted at `$`, never throwing an
  * exception.
  */
final class WireDtoTotalityProps extends PropertyBase:

  private val fieldKey: Gen[String] = Gen.oneOf(
    "id",
    "number",
    "name",
    "title",
    "state",
    "login",
    "full_name",
    "owner",
    "user",
    "body",
    "sha",
    "ref",
    "path",
    "url",
    "html_url",
    "type",
    "labels",
    "assignees",
    "assets",
    "files",
    "entries",
    "tree",
    "groups",
    "rules",
    "subjects",
    "workflow_runs",
    "jobs",
    "commit",
    "commits",
    "created_at",
    "updated_at",
    "closed_at",
    "is_locked",
    "private",
    "active",
    "email",
    "client_id",
    "key",
    "fingerprint",
    "block_id",
    "unread",
    "subject",
    "version",
    "software",
    "protocols",
    "services",
    "inbound",
    "outbound",
    "usage",
    "max_response_items",
    "default_paging_num",
    "allowed_reactions",
    "allowed_types",
    "source",
    "permission",
    "units",
    "timestamp",
    "duration",
    "steps",
    "inviter",
    "invited",
    "token",
    "expires_at",
    "is_expired",
    "org_id",
    "team_id",
    "started",
    "stopped",
    "sha1",
    "client_secret",
    "remote_address",
    "submodule_git_url",
    "clone_url",
    "ssh_url",
    "original_url",
    "wiki_ssh_url",
    "wiki_clone_url",
    "config",
  )

  private val hostileObject: Gen[String] =
    Gen
      .choose(0, 6)
      .flatMap(count => Gen.listOfN(count, fieldKey.flatMap(k => PropertyBase.value.map(v => (k, v)))))
      .map(entries => Json.render(JsonValue.Obj.from(entries.distinctBy((k, _) => k))))

  private val mixedBody: Gen[String] =
    Gen.frequency(2 -> PropertyBase.body, 2 -> hostileObject)

  private def isUsableFailure(failure: DecodeFailure): Prop =
    Prop.propBoolean(failure.message.trim.nonEmpty).label("a failure must carry a non-empty message") &&
    Prop
      .propBoolean(failure.message.length <= Json.MaxReasonLength + 3)
      .label(s"failure message exceeded bound (${failure.message.length} chars): ${failure.message}") &&
    Prop
      .propBoolean(failure.path.render.startsWith("$"))
      .label(s"failure path must start with '$$', got '${failure.path.render}'")

  private def checkModel[D <: WireModel[Any] : JsonDecoder](raw: String, label: String): Prop =
    Json.decode[D](raw).flatMap(_.toDomain) match
      case Right(_)      => Prop.passed
      case Left(failure) => isUsableFailure(failure).label(s"$label on '$raw'")

  private def checkWith[D: JsonDecoder](raw: String, label: String)(convert: D => Either[DecodeFailure, ?]): Prop =
    Json.decode[D](raw).flatMap(convert) match
      case Right(_)      => Prop.passed
      case Left(failure) => isUsableFailure(failure).label(s"$label on '$raw'")

  private def checkTotal[D: JsonDecoder](raw: String, label: String)(project: D => Any): Prop =
    Json.decode[D](raw) match
      case Right(dto)    =>
        val _ = project(dto)
        Prop.passed
      case Left(failure) => isUsableFailure(failure).label(s"$label on '$raw'")

  property("issue DTOs are total over arbitrary and field-hostile JSON bodies".tag(Property)):
    forAll(mixedBody) { raw =>
      checkModel[IssueDto](raw, "IssueDto") &&
      checkModel[CommentDto](raw, "CommentDto") &&
      checkModel[LabelDto](raw, "LabelDto") &&
      checkModel[MilestoneDto](raw, "MilestoneDto") &&
      checkModel[AttachmentDto](raw, "AttachmentDto") &&
      checkModel[ReactionDto](raw, "ReactionDto") &&
      checkModel[TrackedTimeDto](raw, "TrackedTimeDto") &&
      checkModel[TimelineCommentDto](raw, "TimelineCommentDto") &&
      checkTotal[RepositoryMetaDto](raw, "RepositoryMetaDto")(_.toSlug) &&
      checkWith[IssueSubscriptionDto](raw, "IssueSubscriptionDto")(_.toDomain) &&
      checkWith[IssueDeadlineDto](raw, "IssueDeadlineDto")(_.toDomain)
    }

  property("pull request DTOs are total over arbitrary and field-hostile JSON bodies".tag(Property)):
    forAll(mixedBody) { raw =>
      checkModel[PullRequestDto](raw, "PullRequestDto") &&
      checkModel[ReviewDto](raw, "ReviewDto") &&
      checkModel[ReviewCommentDto](raw, "ReviewCommentDto") &&
      checkModel[ChangedFileDto](raw, "ChangedFileDto") &&
      checkModel[PullRequestBranchDto](raw, "PullRequestBranchDto")
    }

  property("quota DTOs are total over arbitrary and field-hostile JSON bodies".tag(Property)):
    forAll(mixedBody) { raw =>
      checkWith[QuotaInfoDto](raw, "QuotaInfoDto")(_.toDomain) &&
      checkTotal[QuotaGroupDto](raw, "QuotaGroupDto")(_.toDomain) &&
      checkTotal[QuotaRuleDto](raw, "QuotaRuleDto")(_.toDomain) &&
      checkModel[QuotaUsedArtifactDto](raw, "QuotaUsedArtifactDto") &&
      checkModel[QuotaUsedAttachmentDto](raw, "QuotaUsedAttachmentDto") &&
      checkModel[QuotaUsedPackageDto](raw, "QuotaUsedPackageDto")
    }

  property("repository core, release, content, and access DTOs are total over arbitrary bodies".tag(Property)):
    forAll(mixedBody) { raw =>
      checkModel[RepositoryDto](raw, "RepositoryDto") &&
      checkModel[BranchDto](raw, "BranchDto") &&
      checkModel[CommitDto](raw, "CommitDto") &&
      checkModel[RepoCommitDto](raw, "RepoCommitDto") &&
      checkModel[ReleaseDto](raw, "ReleaseDto") &&
      checkModel[ReleaseAssetDto](raw, "ReleaseAssetDto") &&
      checkModel[TagDto](raw, "TagDto") &&
      checkWith[RepositoryContentDto](raw, "RepositoryContentDto")(_.toDomain) &&
      checkModel[ContentEntryDto](raw, "ContentEntryDto") &&
      checkModel[BranchProtectionDto](raw, "BranchProtectionDto") &&
      checkModel[TagProtectionDto](raw, "TagProtectionDto") &&
      checkModel[DeployKeyDto](raw, "DeployKeyDto") &&
      checkModel[CollaboratorAccessDto](raw, "CollaboratorAccessDto") &&
      checkTotal[ArchiveDownloadCountDto](raw, "ArchiveDownloadCountDto")(_.toDomain) &&
      checkModel[CommitAffectedFileDto](raw, "CommitAffectedFileDto") &&
      checkModel[CommitMetaDto](raw, "CommitMetaDto") &&
      checkTotal[CommitStatsDto](raw, "CommitStatsDto")(_.toDomain) &&
      checkTotal[GitIdentityDto](raw, "GitIdentityDto")(_.toDomain) &&
      checkModel[PayloadCommitDto](raw, "PayloadCommitDto") &&
      checkTotal[PermissionDto](raw, "PermissionDto")(_.toDomain) &&
      checkTotal[InternalTrackerDto](raw, "InternalTrackerDto")(identity) &&
      checkWith[TopicNamesDto](raw, "TopicNamesDto")(_.toDomain) &&
      checkTotal[VerificationDto](raw, "VerificationDto")(_.toDomain)
    }

  property("repository actions, hooks, admin, and gitdata DTOs are total over arbitrary bodies".tag(Property)):
    forAll(mixedBody) { raw =>
      checkModel[ActionRunDto](raw, "ActionRunDto") &&
      checkModel[ActionRunnerDto](raw, "ActionRunnerDto") &&
      checkModel[ActionRunJobDto](raw, "ActionRunJobDto") &&
      checkModel[ActionRunJobDetailsDto](raw, "ActionRunJobDetailsDto") &&
      checkModel[ActionRunJobStepDto](raw, "ActionRunJobStepDto") &&
      checkModel[ActionArtifactDto](raw, "ActionArtifactDto") &&
      checkModel[ActionSecretDto](raw, "ActionSecretDto") &&
      checkModel[ActionVariableDto](raw, "ActionVariableDto") &&
      checkModel[ActionTaskDto](raw, "ActionTaskDto") &&
      checkModel[RegisteredRunnerDto](raw, "RegisteredRunnerDto") &&
      checkWith[DispatchedWorkflowRunDto](raw, "DispatchedWorkflowRunDto")(_.toDomain) &&
      checkTotal[ActionRepoRefDto](raw, "ActionRepoRefDto")(_.toSlug) &&
      checkModel[WebhookDto](raw, "WebhookDto") &&
      checkModel[GitHookDto](raw, "GitHookDto") &&
      checkModel[IssueTemplateDto](raw, "IssueTemplateDto") &&
      checkTotal[IssueFormFieldDto](raw, "IssueFormFieldDto")(_.toDomain) &&
      checkModel[IssueConfigDto](raw, "IssueConfigDto") &&
      checkModel[IssueConfigValidationDto](raw, "IssueConfigValidationDto") &&
      checkModel[IssueContactLinkDto](raw, "IssueContactLinkDto") &&
      checkModel[WikiCommitDto](raw, "WikiCommitDto") &&
      checkModel[WikiPageDto](raw, "WikiPageDto") &&
      checkModel[WikiPageMetaDto](raw, "WikiPageMetaDto") &&
      checkWith[WikiCommitListDto](raw, "WikiCommitListDto")(env =>
        WireModel.all(JsonPath.Root.field(WikiCommitListDto.EntriesKey), env.entries)
      ) &&
      checkModel[PushMirrorDto](raw, "PushMirrorDto") &&
      checkModel[ActivityDto](raw, "ActivityDto") &&
      checkModel[TopicSummaryDto](raw, "TopicSummaryDto") &&
      checkTotal[LanguageStatisticsDto](raw, "LanguageStatisticsDto")(_.toDomain) &&
      checkTotal[IssuePinsAllowedDto](raw, "IssuePinsAllowedDto")(_.toDomain) &&
      checkTotal[SyncForkInfoDto](raw, "SyncForkInfoDto")(_.toDomain) &&
      checkTotal[WatchInfoDto](raw, "WatchInfoDto")(_.toDomain) &&
      checkModel[FilesResponseDto](raw, "FilesResponseDto") &&
      checkWith[GitTreeDto](raw, "GitTreeDto")(_.toDomain) &&
      checkModel[CompareDto](raw, "CompareDto") &&
      checkModel[CombinedStatusDto](raw, "CombinedStatusDto") &&
      checkModel[CommitStatusDto](raw, "CommitStatusDto") &&
      checkModel[AnnotatedTagDto](raw, "AnnotatedTagDto") &&
      checkTotal[EditorConfigDto](raw, "EditorConfigDto")(_.toDomain) &&
      checkModel[FileCommitDto](raw, "FileCommitDto") &&
      checkModel[GitBlobDto](raw, "GitBlobDto") &&
      checkModel[GitEntryDto](raw, "GitEntryDto") &&
      checkModel[GitObjectDto](raw, "GitObjectDto") &&
      checkModel[NoteDto](raw, "NoteDto") &&
      checkModel[ReferenceDto](raw, "ReferenceDto") &&
      checkModel[FileResponseDto](raw, "FileResponseDto") &&
      checkWith[WorkflowRunsEnvelopeDto[ActionRunDto]](raw, "WorkflowRunsEnvelopeDto")(env =>
        WireModel.all(JsonPath.Root.field(WorkflowRunsEnvelopeDto.EntriesKey), env.entries)
      ) &&
      checkWith[TopicSearchEnvelopeDto](raw, "TopicSearchEnvelopeDto")(env =>
        WireModel.all(JsonPath.Root.field(TopicSearchEnvelopeDto.EntriesKey), env.entries)
      )
    }

  property("WireModel.all over vector DTO arrays always yields domain items or bounded failure".tag(Property)):
    forAll(PropertyBase.body) { raw =>
      checkWith[Vector[IssueDto]](raw, "Vector[IssueDto]")(dtos => WireModel.all(JsonPath.Root, dtos)) &&
      checkWith[Vector[ReviewDto]](raw, "Vector[ReviewDto]")(dtos => WireModel.all(JsonPath.Root, dtos)) &&
      checkWith[Vector[ChangedFileDto]](raw, "Vector[ChangedFileDto]")(dtos => WireModel.all(JsonPath.Root, dtos)) &&
      checkWith[Vector[QuotaUsedArtifactDto]](raw, "Vector[QuotaUsedArtifactDto]")(dtos =>
        WireModel.all(JsonPath.Root, dtos)
      ) &&
      checkWith[Vector[RepositoryDto]](raw, "Vector[RepositoryDto]")(dtos => WireModel.all(JsonPath.Root, dtos)) &&
      checkWith[Vector[TeamInviteDto]](raw, "Vector[TeamInviteDto]")(dtos => WireModel.all(JsonPath.Root, dtos))
    }

  property("user, account, and social DTOs are total over arbitrary and field-hostile JSON bodies".tag(Property)):
    forAll(mixedBody) { raw =>
      checkModel[UserDto](raw, "UserDto") &&
      checkModel[PublicKeyDto](raw, "PublicKeyDto") &&
      checkModel[EmailDto](raw, "EmailDto") &&
      checkModel[OAuth2ApplicationDto](raw, "OAuth2ApplicationDto") &&
      checkWith[UserSettingsDto](raw, "UserSettingsDto")(_.toDomain) &&
      checkModel[AccessTokenDto](raw, "AccessTokenDto") &&
      checkWith[AccessTokenDto](raw, "AccessTokenDto.toCreated")(_.toCreated) &&
      checkModel[BlockedUserDto](raw, "BlockedUserDto") &&
      checkModel[GpgKeyEmailDto](raw, "GpgKeyEmailDto") &&
      checkModel[GpgKeyDto](raw, "GpgKeyDto") &&
      checkModel[HeatmapEntryDto](raw, "HeatmapEntryDto") &&
      checkModel[StopWatchDto](raw, "StopWatchDto")
    }

  property("organization, notification, and miscellaneous DTOs are total over arbitrary bodies".tag(Property)):
    forAll(mixedBody) { raw =>
      checkModel[OrganizationDto](raw, "OrganizationDto") &&
      checkWith[OrganizationPermissionsDto](raw, "OrganizationPermissionsDto")(_.toDomain) &&
      checkModel[TeamDto](raw, "TeamDto") &&
      checkModel[TeamInviteDto](raw, "TeamInviteDto") &&
      checkModel[NotificationCountDto](raw, "NotificationCountDto") &&
      checkModel[NotificationSubjectDto](raw, "NotificationSubjectDto") &&
      checkModel[NotificationThreadDto](raw, "NotificationThreadDto") &&
      checkModel[GitignoreTemplateDto](raw, "GitignoreTemplateDto") &&
      checkModel[LicenseTemplateDto](raw, "LicenseTemplateDto") &&
      checkModel[LicenseTemplateSummaryDto](raw, "LicenseTemplateSummaryDto") &&
      checkModel[NodeInfoDto](raw, "NodeInfoDto") &&
      checkModel[NodeInfoSoftwareDto](raw, "NodeInfoSoftwareDto") &&
      checkTotal[NodeInfoServicesDto](raw, "NodeInfoServicesDto")(_.toDomainValue) &&
      checkTotal[NodeInfoUsageDto](raw, "NodeInfoUsageDto")(_.toDomainValue) &&
      checkTotal[NodeInfoUsersDto](raw, "NodeInfoUsersDto")(_.toDomainValue) &&
      checkModel[ServerApiSettingsDto](raw, "ServerApiSettingsDto") &&
      checkModel[ServerVersionDto](raw, "ServerVersionDto") &&
      checkWith[ServerAttachmentSettingsDto](raw, "ServerAttachmentSettingsDto")(_.toDomain) &&
      checkWith[ServerRepositorySettingsDto](raw, "ServerRepositorySettingsDto")(_.toDomain) &&
      checkWith[ServerUiSettingsDto](raw, "ServerUiSettingsDto")(_.toDomain) &&
      checkModel[TemplateLabelDto](raw, "TemplateLabelDto") &&
      checkWith[Vector[String]](raw, "TemplateNamesDto")(TemplateNamesDto.toDomainAll(JsonPath.Root, _))
    }
