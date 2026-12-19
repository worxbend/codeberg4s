package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.issues.*
import com.worxbend.codeberg4s.issues.wire.*
import com.worxbend.codeberg4s.miscellaneous.wire.{MarkdownOptionDto, MarkupOptionDto}
import com.worxbend.codeberg4s.miscellaneous.{MarkdownRenderRequest, MarkupRenderRequest}
import com.worxbend.codeberg4s.organizations.*
import com.worxbend.codeberg4s.organizations.wire.*
import com.worxbend.codeberg4s.pulls.*
import com.worxbend.codeberg4s.pulls.wire.*
import com.worxbend.codeberg4s.repositories.access.*
import com.worxbend.codeberg4s.repositories.access.wire.*
import com.worxbend.codeberg4s.repositories.actions.*
import com.worxbend.codeberg4s.repositories.actions.wire.*
import com.worxbend.codeberg4s.repositories.admin.*
import com.worxbend.codeberg4s.repositories.admin.wire.*
import com.worxbend.codeberg4s.repositories.gitdata.wire.{DiffPatchOptionsDto, GitDataQueries, NoteOptionsDto}
import com.worxbend.codeberg4s.repositories.gitdata.{ApplyDiffPatch, CommitInclude, GitAuthor}
import com.worxbend.codeberg4s.repositories.hooks.*
import com.worxbend.codeberg4s.repositories.hooks.wire.*
import com.worxbend.codeberg4s.repositories.publishing.*
import com.worxbend.codeberg4s.repositories.publishing.wire.*
import com.worxbend.codeberg4s.repositories.{BranchName, CommitSha, ContentPath, TagName}
import com.worxbend.codeberg4s.users.Username
import com.worxbend.codeberg4s.users.account.wire.*
import com.worxbend.codeberg4s.users.account.{CreateRepository as UserCreateRepository, *}
import com.worxbend.codeberg4s.users.social.*
import com.worxbend.codeberg4s.users.social.wire.{
  CreateAccessTokenOptionDto,
  CreateGpgKeyOptionDto,
  CreateKeyOptionDto as UserCreateKeyOptionDto,
  RemoteFollowOptionDto,
  VerifyGpgKeyOptionDto
}
import com.worxbend.codeberg4s.{AvatarImage, JsonPath, Owner, RepoName}

import org.scalacheck.Gen
import org.scalacheck.Prop
import org.scalacheck.Prop.AnyOperators
import org.scalacheck.Prop.forAll

import scala.concurrent.duration.DurationLong

import java.time.Instant

/** Escaping and valid-JSON round-trip properties for wire option renderers.
  *
  * Every option renderer emits a request body from caller-supplied text. Feeding adversarial strings with quotes,
  * backslashes, newlines, C0 control characters, DEL, JavaScript line terminators, and supplementary-plane emoji must
  * always yield valid JSON objects whose parsed string fields match the input verbatim.
  */
final class OptionRenderersProps extends PropertyBase:

  private val sampleOwner: Owner            = Owner.from("worxbend").getOrElse(sys.error("valid owner"))
  private val sampleRepo: RepoName          = RepoName.from("codeberg4s").getOrElse(sys.error("valid repo"))
  private val sampleOrg: OrgName            = OrgName.from("forgejo").getOrElse(sys.error("valid org"))
  private val sampleTeam: TeamName          = TeamName.from("maintainers").getOrElse(sys.error("valid team"))
  private val sampleWikiPage: WikiPageName  = WikiPageName.from("Home").getOrElse(sys.error("valid wiki page"))
  private val sampleGpgToken: GpgKeyToken   = GpgKeyToken.from("d3adb33f").getOrElse(sys.error("valid gpg token"))
  private val sampleOpenPgp: OpenPgpKeyId   = OpenPgpKeyId.from("3AA5C34371567BD2").getOrElse(sys.error("valid key id"))
  private val sampleBranch: BranchName      = BranchName.from("main").getOrElse(sys.error("valid branch"))
  private val sampleTag: TagName            = TagName.from("v1.0.0").getOrElse(sys.error("valid tag"))
  private val sampleRule: BranchRuleName    = BranchRuleName.from("main").getOrElse(sys.error("valid rule"))
  private val samplePattern: TagNamePattern = TagNamePattern.from("v*").getOrElse(sys.error("valid pattern"))
  private val sampleLabel: LabelName        = LabelName.from("bug").getOrElse(sys.error("valid label"))
  private val sampleColor: LabelColor       = LabelColor.from("ee0701").getOrElse(sys.error("valid color"))
  private val sampleHead: PullRequestHead   = PullRequestHead.branch(sampleBranch)
  private val sampleVar: VariableName       = VariableName.from("MY_VAR").getOrElse(sys.error("valid variable"))
  private val sampleUser: Username          = Username.from("alice").getOrElse(sys.error("valid user"))
  private val sampleLabelId: LabelId        = LabelId.from(7L).getOrElse(sys.error("valid label id"))
  private val sampleTeamId: TeamId          = TeamId.from(42L).getOrElse(sys.error("valid team id"))
  private val sampleSha: CommitSha          =
    CommitSha.from("0123456789abcdef0123456789abcdef01234567").getOrElse(sys.error("valid sha"))
  private val samplePath: ContentPath       = ContentPath.from("docs/guide.md").getOrElse(sys.error("valid path"))
  private val sampleInstant: Instant        = Instant.parse("2026-12-31T12:00:00Z")

  private val nonBlankBody: Gen[String] = PropertyBase.escapingText.map(text => s"x${text}x")
  private val safeTitle: Gen[String]    = PropertyBase.nonBlankText.map(text => s"t${text.filterNot(_.isControl)}t")

  private def parseObject(rendered: String): Either[String, Map[String, JsonValue]] =
    Json.parse(rendered) match
      case Right(JsonValue.Obj(entries)) => Right(entries.toMap)
      case Right(other)                  => Left(s"expected JSON object, got ${other.kind}: $rendered")
      case Left(failure)                 => Left(s"rendered invalid JSON (${failure.message}): $rendered")

  private def assertStringFields(rendered: String, expected: (String, String)*): Prop =
    parseObject(rendered) match
      case Left(problem) => Prop.falsified.label(problem)
      case Right(fields) =>
        expected.foldLeft(Prop.passed):
          case (acc, (key, value)) =>
            val fieldCheck = fields.get(key) match
              case Some(JsonValue.Str(actual)) if actual.equals(value) => Prop.passed
              case other => Prop.falsified.label(s"field '$key' expected '$value', got $other in $rendered")
            acc && fieldCheck

  private def assertNestedStringFields(rendered: String, nestedKey: String, expected: (String, String)*): Prop =
    parseObject(rendered) match
      case Left(problem) => Prop.falsified.label(problem)
      case Right(fields) =>
        fields.get(nestedKey) match
          case Some(JsonValue.Obj(entries)) =>
            val nested = entries.toMap
            expected.foldLeft(Prop.passed):
              case (acc, (key, value)) =>
                val fieldCheck = nested.get(key) match
                  case Some(JsonValue.Str(actual)) if actual.equals(value) => Prop.passed
                  case other                                               =>
                    Prop.falsified.label(s"nested '$nestedKey.$key' expected '$value', got $other in $rendered")
                acc && fieldCheck
          case other                        =>
            Prop.falsified.label(s"field '$nestedKey' expected JSON object, got $other in $rendered")

  property("issue option renderers produce valid JSON and preserve escaped text".tag(Property)):
    forAll(safeTitle, nonBlankBody, PropertyBase.escapingText) { (titleText, bodyText, freeText) =>
      val createIssue = CreateIssue
        .of(titleText)
        .getOrElse(sys.error(s"valid title: $titleText"))
        .withBody(freeText)
        .onRef(freeText)
      val editIssue   = EditIssue.Empty.withTitle(freeText).withBody(freeText).onRef(freeText)
      val createCmt   = CreateComment.of(bodyText).getOrElse(sys.error("non-blank comment"))
      val editCmt     = EditComment.of(bodyText).getOrElse(sys.error("non-blank comment"))
      val createLabel = CreateLabel.of(sampleLabel, sampleColor).describedAs(freeText)
      val editLabel   = EditLabel.Empty.describedAs(freeText)
      val createMs    =
        CreateMilestone.of(titleText).getOrElse(sys.error(s"valid milestone: $titleText")).describedAs(freeText)
      val editMs      = EditMilestone.Empty.renamedTo(freeText).describedAs(freeText)
      val editAttach  = EditAttachment.Empty.renamedTo(freeText).pointingAt(freeText)
      val lockIssue   = LockIssue.withReason(freeText)
      val labelUpdate =
        LabelUpdate.of(Vector(LabelRef.ById(sampleLabelId), LabelRef.ByName(sampleLabel))).recordedAt(sampleInstant)
      val labelRemove = LabelRemoval.Empty.recordedAt(sampleInstant)

      assertStringFields(
        CreateIssueOptionDto.render(createIssue),
        "title" -> createIssue.title,
        "body"  -> freeText,
        "ref"   -> freeText,
      ) &&
      assertStringFields(
        EditIssueOptionDto.render(editIssue),
        "title" -> freeText,
        "body"  -> freeText,
        "ref"   -> freeText,
      ) &&
      assertStringFields(CreateIssueCommentOptionDto.render(createCmt), "body" -> createCmt.body) &&
      assertStringFields(EditIssueCommentOptionDto.render(editCmt), "body" -> editCmt.body) &&
      assertStringFields(CreateLabelOptionDto.render(createLabel), "description" -> freeText) &&
      assertStringFields(EditLabelOptionDto.render(editLabel), "description" -> freeText) &&
      assertStringFields(
        MilestoneOptionDto.renderCreate(createMs),
        "title"       -> createMs.title,
        "description" -> freeText,
      ) &&
      assertStringFields(MilestoneOptionDto.renderEdit(editMs), "title" -> freeText, "description" -> freeText) &&
      assertStringFields(
        EditAttachmentOptionDto.render(editAttach),
        "name"                 -> freeText,
        "browser_download_url" -> freeText,
      ) &&
      assertStringFields(IssueLockOptionDto.render(lockIssue), "reason" -> freeText) &&
      assertStringFields(IssueLockOptionDto.render(LockIssue.Empty)) &&
      assertStringFields(
        IssueLabelsOptionDto.renderUpdate(labelUpdate),
        "updated_at" -> Timestamps.render(sampleInstant),
      ) &&
      Prop.propBoolean(
        parseObject(IssueLabelsOptionDto.renderUpdate(labelUpdate))
          .exists(_.get("labels").equals(Some(JsonValue.Arr(JsonValue.Int64(7L), JsonValue.Str(sampleLabel.value)))))
      ) &&
      assertStringFields(
        IssueLabelsOptionDto.renderRemoval(labelRemove),
        "updated_at" -> Timestamps.render(sampleInstant),
      ) &&
      Prop.propBoolean(parseObject(IssueLabelsOptionDto.renderRemoval(LabelRemoval.Empty)).equals(Right(Map.empty))) &&
      assertStringFields(
        EditDeadlineOptionDto.renderOptional(Some(sampleInstant)),
        "due_date" -> Timestamps.render(sampleInstant),
      ) &&
      Prop.propBoolean(
        parseObject(EditDeadlineOptionDto.renderOptional(None)).equals(Right(Map("due_date" -> JsonValue.Null)))
      )
    }

  property("pull request option renderers produce valid JSON and preserve escaped text".tag(Property)):
    forAll(safeTitle, nonBlankBody, PropertyBase.escapingText) { (titleText, bodyText, freeText) =>
      val createPr  = CreatePullRequest
        .of(titleText, sampleHead, sampleBranch)
        .getOrElse(sys.error(s"valid PR: $titleText"))
        .withBody(freeText)
      val editPr    = EditPullRequest.Empty.withTitle(freeText).withBody(freeText)
      val mergePr   = MergePullRequest
        .using(MergeStyle.Merge)
        .getOrElse(sys.error("valid style"))
        .withTitle(freeText)
        .withMessage(freeText)
      val createRv  = CreateReview.Empty.withBody(freeText)
      val dismiss   = DismissReview.Empty.withMessage(freeText)
      val submit    = SubmitReview.saying(ReviewState.Comment).withBody(freeText)
      val comment   = NewReviewComment.onFile("src/Main.scala", bodyText).getOrElse(sys.error("valid comment"))
      val reviewReq = ReviewRequest(Vector(sampleUser), Vector(freeText))

      assertStringFields(CreatePullRequestOptionDto.render(createPr), "title" -> createPr.title, "body" -> freeText) &&
      assertStringFields(EditPullRequestOptionDto.render(editPr), "title" -> freeText, "body" -> freeText) &&
      assertStringFields(
        MergePullRequestOptionDto.render(mergePr),
        "MergeTitleField"   -> freeText,
        "MergeMessageField" -> freeText,
      ) &&
      assertStringFields(CreatePullReviewOptionsDto.render(createRv), "body" -> freeText) &&
      assertStringFields(DismissPullReviewOptionsDto.render(dismiss), "message" -> freeText) &&
      assertStringFields(SubmitPullReviewOptionsDto.render(submit), "body" -> freeText) &&
      assertStringFields(NewReviewCommentDto.render(comment), "body" -> comment.body, "path" -> "src/Main.scala") &&
      Prop.propBoolean(
        parseObject(PullReviewRequestOptionsDto.render(reviewReq)).equals(
          Right(
            Map(
              "reviewers"      -> JsonValue.Arr(JsonValue.Str(sampleUser.value)),
              "team_reviewers" -> JsonValue.Arr(JsonValue.Str(freeText)),
            )
          )
        )
      ) &&
      Prop.propBoolean(parseObject(PullReviewRequestOptionsDto.render(ReviewRequest.Empty)).equals(Right(Map.empty)))
    }

  property("repository option renderers produce valid JSON and preserve escaped text".tag(Property)):
    forAll(nonBlankBody, PropertyBase.escapingText) { (requiredText, freeText) =>
      val hookSecret = HookSecret.from(requiredText).getOrElse(sys.error("non-empty hook secret"))
      val createRepo = CreateRepository.named(sampleRepo).describedAs(freeText).withReadme(freeText)
      val editRepo   = EditRepository.Empty.describedAs(freeText).linkingTo(freeText)
      val createHook = CreateHook
        .to(HookType.Forgejo, "https://ci.example/hook", HookContentType.Json)
        .configured("note", freeText)
        .filteringBranches(freeText)
        .signedWith(hookSecret)
      val editHook   = EditHook.Empty.filteringBranches(freeText).signedWith(hookSecret)
      val editGit    = EditGitHook.of(freeText)
      val bpSettings = BranchProtectionSettings.Unchanged.protectingFiles(freeText).unprotectingFiles(freeText)
      val createBp   = CreateBranchProtection.on(sampleRule).withSettings(bpSettings)
      val editBp     = EditBranchProtection.of(bpSettings)
      val createTp   = CreateTagProtection.matching(samplePattern)
      val editTp     = EditTagProtection.Nothing.matching(samplePattern)
      val createRel  = CreateRelease.of(sampleTag).titled(freeText).withNotes(freeText)
      val editRel    = EditRelease.Empty.titled(freeText).withNotes(freeText)
      val createTag  = CreateTag.of(sampleTag).annotated(freeText).at(freeText)
      val createVar  = CreateVariable.of(freeText)
      val updateVar  = UpdateVariable.of(freeText).movedTo(sampleVar)
      val diffPatch  = ApplyDiffPatch
        .of(freeText)
        .withMessage(freeText)
        .authoredBy(GitAuthor(freeText, freeText))
        .committedBy(GitAuthor(freeText, freeText))
      val pushMirror =
        CreatePushMirror.to("https://codeberg.org/worxbend/codeberg4s.git").every(freeText).onlyBranches(freeText)
      val diffJson   = DiffPatchOptionsDto.render(diffPatch)

      assertStringFields(
        RepositoryOptionDto.renderCreate(createRepo),
        "description" -> freeText,
        "readme"      -> freeText
      ) &&
      assertStringFields(RepositoryOptionDto.renderEdit(editRepo), "description" -> freeText, "website" -> freeText) &&
      assertStringFields(HookOptionDto.renderCreate(createHook), "branch_filter" -> freeText) &&
      assertStringFields(HookOptionDto.renderEdit(editHook), "branch_filter" -> freeText) &&
      assertStringFields(HookOptionDto.renderEditGit(editGit), "content" -> freeText) &&
      assertStringFields(
        CreateBranchProtectionOptionDto.render(createBp),
        "protected_file_patterns"   -> freeText,
        "unprotected_file_patterns" -> freeText,
      ) &&
      assertStringFields(
        EditBranchProtectionOptionDto.render(editBp),
        "protected_file_patterns"   -> freeText,
        "unprotected_file_patterns" -> freeText,
      ) &&
      assertStringFields(TagProtectionOptionDto.renderCreate(createTp), "name_pattern" -> samplePattern.value) &&
      assertStringFields(TagProtectionOptionDto.renderEdit(editTp), "name_pattern" -> samplePattern.value) &&
      assertStringFields(CreateReleaseOptionDto.render(createRel), "name" -> freeText, "body" -> freeText) &&
      assertStringFields(EditReleaseOptionDto.render(editRel), "name" -> freeText, "body" -> freeText) &&
      assertStringFields(CreateTagOptionDto.render(createTag), "message" -> freeText, "target" -> freeText) &&
      assertStringFields(VariableOptionDto.renderCreate(createVar), "value" -> freeText) &&
      assertStringFields(VariableOptionDto.renderUpdate(updateVar), "value" -> freeText, "name" -> sampleVar.value) &&
      assertStringFields(NoteOptionsDto.render(freeText), "message" -> freeText) &&
      assertStringFields(diffJson, "content" -> freeText, "message" -> freeText) &&
      assertNestedStringFields(diffJson, "author", "name" -> freeText, "email" -> freeText) &&
      assertNestedStringFields(diffJson, "committer", "name" -> freeText, "email" -> freeText) &&
      assertStringFields(PushMirrorOptionDto.render(pushMirror), "interval" -> freeText, "branch_filter" -> freeText)
    }

  property("organization and user option renderers produce valid JSON and preserve escaped text".tag(Property)):
    forAll(safeTitle, nonBlankBody, PropertyBase.escapingText) { (titleText, requiredText, freeText) =>
      val createOrg  = CreateOrganization
        .named(sampleOrg)
        .displayedAs(freeText)
        .describedAs(freeText)
        .contactableAt(freeText)
        .linkingTo(freeText)
        .locatedAt(freeText)
      val editOrg    = EditOrganization.Empty
        .displayedAs(freeText)
        .describedAs(freeText)
        .contactableAt(freeText)
        .linkingTo(freeText)
        .locatedAt(freeText)
      val createTeam = CreateTeam.named(sampleTeam).describedAs(freeText)
      val editTeam   = EditTeam.named(sampleTeam).describedAs(freeText)
      val appDef = OAuth2ApplicationDefinition.named(titleText).getOrElse(sys.error("valid app")).redirectingTo(freeText)
      val settings  = UpdateUserSettings.Empty
        .named(freeText)
        .linkingTo(freeText)
        .locatedIn(freeText)
        .describedAs(freeText)
        .withPronouns(freeText)
        .inLanguage(freeText)
        .themed(freeText)
        .viewingDiffsAs(freeText)
      val userRepo  = UserCreateRepository
        .named(sampleRepo)
        .describedAs(freeText)
        .withReadme(freeText)
      val sshKey    = CreateSshKey.of(titleText, titleText).getOrElse(sys.error("valid ssh key"))
      val sig       = ArmoredSignature.from(requiredText).getOrElse(sys.error("non-empty signature"))
      val gpgKey    = CreateGpgKey.of(requiredText).getOrElse(sys.error("non-empty gpg key")).provingPossession(sig)
      val verifyGpg = sampleGpgToken.signedWith(sampleOpenPgp, sig)
      val tokenName = titleText.replace('/', '_')
      val tokenCmd  = CreateAccessToken.named(tokenName).getOrElse(sys.error("valid token name"))
      val followCmd = RemoteFollowTarget.from(titleText).getOrElse(sys.error("valid follow target"))

      assertStringFields(
        OrganizationOptionDto.renderCreate(createOrg),
        "username"    -> sampleOrg.value,
        "full_name"   -> freeText,
        "description" -> freeText,
        "email"       -> freeText,
        "website"     -> freeText,
        "location"    -> freeText,
      ) &&
      assertStringFields(
        OrganizationOptionDto.renderEdit(editOrg),
        "full_name"   -> freeText,
        "description" -> freeText,
        "email"       -> freeText,
        "website"     -> freeText,
        "location"    -> freeText,
      ) &&
      assertStringFields(TeamOptionDto.renderCreate(createTeam), "description" -> freeText) &&
      assertStringFields(TeamOptionDto.renderEdit(editTeam), "description" -> freeText) &&
      assertStringFields(AcceptTeamInviteOptionDto.render(AcceptTeamInvite.Empty)) &&
      Prop.propBoolean(
        parseObject(AcceptTeamInviteOptionDto.render(AcceptTeamInvite.Empty.hidingMembership))
          .equals(Right(Map("hide_membership" -> JsonValue.True)))
      ) &&
      Prop.propBoolean(
        parseObject(AcceptTeamInviteOptionDto.render(AcceptTeamInvite.Empty.showingMembership))
          .equals(Right(Map("hide_membership" -> JsonValue.False)))
      ) &&
      assertStringFields(AccountOptionDto.renderApplication(appDef), "name" -> appDef.name) &&
      assertStringFields(
        AccountOptionDto.renderSettings(settings),
        "full_name"       -> freeText,
        "website"         -> freeText,
        "location"        -> freeText,
        "description"     -> freeText,
        "pronouns"        -> freeText,
        "language"        -> freeText,
        "theme"           -> freeText,
        "diff_view_style" -> freeText,
      ) &&
      assertStringFields(
        AccountOptionDto.renderRepository(userRepo),
        "description" -> freeText,
        "readme"      -> freeText,
      ) &&
      assertStringFields(UserCreateKeyOptionDto.render(sshKey), "title" -> sshKey.title, "key" -> sshKey.key) &&
      assertStringFields(
        CreateGpgKeyOptionDto.render(gpgKey),
        "armored_public_key" -> requiredText,
        "armored_signature"  -> requiredText,
      ) &&
      assertStringFields(
        VerifyGpgKeyOptionDto.render(verifyGpg),
        "key_id"            -> sampleOpenPgp.value,
        "armored_signature" -> requiredText,
      ) &&
      assertStringFields(CreateAccessTokenOptionDto.render(tokenCmd), "name" -> tokenCmd.name.value) &&
      assertStringFields(RemoteFollowOptionDto.render(followCmd), "target" -> followCmd.value)
    }

  property("misc repository option renderers produce valid JSON and preserve escaped text".tag(Property)):
    forAll(safeTitle, nonBlankBody, PropertyBase.escapingText) { (titleText, requiredText, freeText) =>
      val createWiki = CreateWikiPage.ofText(sampleWikiPage, freeText).withMessage(freeText)
      val editWiki   = EditWikiPage.ofText(freeText).withMessage(freeText)
      val editAsset  = EditAsset.Empty.renamedTo(freeText).pointingAt(freeText)
      val genRepo    = GenerateRepository.of(sampleOwner, sampleRepo).describedAs(freeText)
      val createFork = CreateFork.Empty.named(sampleRepo).into(sampleOwner)
      val cred       = RemoteCredential.from(requiredText).getOrElse(sys.error("non-empty credential"))
      val migrate    = MigrateRepository
        .from(requiredText, sampleRepo)
        .describedAs(freeText)
        .authenticatedAs(freeText, cred)
        .every(freeText)
        .withLfsFrom(freeText)
      val commitOpts = CommitOptions.Default
        .describedAs(freeText)
        .authoredBy(CommitIdentity(Some(freeText), Some(freeText)))
        .committedBy(CommitIdentity(Some(freeText), Some(freeText)))
      val createFile = CreateFile.of(FileBytes.ofText(freeText)).committing(commitOpts)
      val updateFile = UpdateFile.of(FileBytes.ofText(freeText), sampleSha).movedFrom(samplePath).committing(commitOpts)
      val deleteFile = DeleteFile.of(sampleSha).committing(commitOpts)
      val changeFiles  = ChangeFiles
        .of(FileOperation.Create(samplePath, FileBytes.ofText(freeText)))
        .and(FileOperation.Update(samplePath, FileBytes.ofText(freeText), sampleSha, Some(samplePath)))
        .and(FileOperation.Delete(samplePath, sampleSha))
        .committing(commitOpts)
      val createBranch = CreateBranch.named(sampleBranch).startingAt(freeText)
      val renameBranch = RenameBranch(sampleBranch)
      val transferRepo = TransferRepository.to(sampleOwner).grantedTo(sampleTeamId)
      val markdownOpt  = MarkdownOptionDto.fromDomain(MarkdownRenderRequest.of(freeText))
      val markupOpt    = MarkupOptionDto.fromDomain(MarkupRenderRequest.ofFile(freeText, freeText).onBranch(freeText))
      val createJson   = FileOptionsDto.renderCreate(createFile)
      val updateJson   = FileOptionsDto.renderUpdate(updateFile)
      val deleteJson   = FileOptionsDto.renderDelete(deleteFile)
      val changeJson   = FileOptionsDto.renderChange(changeFiles)
      val secretVal    = SecretValue.from(requiredText).getOrElse(sys.error("non-empty secret"))
      val regRunner    = RegisterRunner.named(titleText).getOrElse(sys.error("valid runner")).describedAs(freeText)
      val dispatch     = DispatchWorkflow.on(titleText).getOrElse(sys.error("valid ref")).withInput("k", freeText)
      val deployKey    = CreateDeployKey.of(titleText, titleText).getOrElse(sys.error("valid deploy key"))

      assertStringFields(WikiPageOptionsDto.renderCreate(createWiki), "message" -> freeText) &&
      assertStringFields(WikiPageOptionsDto.renderEdit(editWiki), "message" -> freeText) &&
      assertStringFields(
        EditAttachmentOptionsDto.render(editAsset),
        "name"                 -> freeText,
        "browser_download_url" -> freeText,
      ) &&
      assertStringFields(GenerateRepoOptionDto.render(genRepo), "description" -> freeText) &&
      assertStringFields(
        CreateForkOptionDto.render(createFork),
        "name"         -> sampleRepo.value,
        "organization" -> sampleOwner.value,
      ) &&
      assertStringFields(
        MigrateRepoOptionsDto.render(migrate),
        "clone_addr"      -> requiredText,
        "description"     -> freeText,
        "auth_username"   -> freeText,
        "auth_password"   -> requiredText,
        "mirror_interval" -> freeText,
        "lfs_endpoint"    -> freeText,
      ) &&
      assertStringFields(createJson, "message" -> freeText) &&
      assertNestedStringFields(createJson, "author", "name" -> freeText, "email" -> freeText) &&
      assertNestedStringFields(createJson, "committer", "name" -> freeText, "email" -> freeText) &&
      assertStringFields(
        updateJson,
        "sha"       -> sampleSha.value,
        "from_path" -> samplePath.value,
        "message"   -> freeText,
      ) &&
      assertNestedStringFields(updateJson, "author", "name" -> freeText, "email" -> freeText) &&
      assertStringFields(deleteJson, "sha" -> sampleSha.value, "message" -> freeText) &&
      assertNestedStringFields(deleteJson, "committer", "name" -> freeText, "email" -> freeText) &&
      assertStringFields(changeJson, "message" -> freeText) &&
      assertStringFields(
        BranchOptionDto.renderCreate(createBranch),
        "new_branch_name" -> sampleBranch.value,
        "old_ref_name"    -> freeText,
      ) &&
      assertStringFields(BranchOptionDto.renderRename(renameBranch), "name" -> sampleBranch.value) &&
      assertStringFields(TransferRepoOptionDto.render(transferRepo), "new_owner" -> sampleOwner.value) &&
      Prop.propBoolean(
        parseObject(TransferRepoOptionDto.render(transferRepo))
          .exists(_.get("team_ids").equals(Some(JsonValue.Arr(JsonValue.Int64(42L)))))
      ) &&
      assertStringFields(markdownOpt.toJson, "Text" -> freeText, "Mode" -> "markdown") &&
      assertStringFields(
        markupOpt.toJson,
        "Text"       -> freeText,
        "Mode"       -> "file",
        "FilePath"   -> freeText,
        "BranchPath" -> freeText,
      ) &&
      assertStringFields(SecretOptionDto.render(secretVal), "data" -> requiredText) &&
      assertStringFields(
        RegisterRunnerOptionDto.render(regRunner),
        "name"        -> regRunner.name,
        "description" -> freeText,
      ) &&
      assertStringFields(DispatchWorkflowOptionDto.render(dispatch), "ref" -> dispatch.ref) &&
      assertStringFields(CreateKeyOptionDto.render(deployKey), "title" -> deployKey.title, "key" -> deployKey.key)
    }

  private val safeSegmentGen: Gen[String] =
    Gen.nonEmptyListOf(Gen.oneOf(('a' to 'z') ++ ('0' to '9') ++ Seq('-', '_'))).map(chars => s"s${chars.mkString}")

  private val topicGen: Gen[Topic] =
    safeSegmentGen.map(name => Topic.from(name).getOrElse(sys.error(s"valid topic: $name")))

  private val orgNameGen: Gen[OrgName] =
    safeSegmentGen.map(name => OrgName.from(name).getOrElse(sys.error(s"valid org: $name")))

  private val emailGen: Gen[EmailAddress] =
    for
      local  <- safeSegmentGen
      domain <- safeSegmentGen
    yield EmailAddress.from(s"$local@$domain.example").getOrElse(sys.error("valid email"))

  private val avatarBytesGen: Gen[Array[Byte]] =
    Gen.listOf(Gen.choose(Byte.MinValue, Byte.MaxValue)).map(_.toArray)

  property(
    "AddTimeOptionDto, EditReactionOptionDto, AddCollaboratorOptionDto, and RepoTopicOptionsDto render valid JSON".tag(Property)
  ):
    forAll(
      Gen.choose(1L, 86400L * 365L),
      PropertyBase.escapingText,
      safeTitle,
      Gen.oneOf(CollaboratorPermission.values.toSeq),
      Gen.choose(0, 5).flatMap(n => Gen.listOfN(n, topicGen).map(_.toVector)),
    ) { (seconds, userNameText, reactionText, permission, topics) =>
      val minimalTime = AddTrackedTime.of(seconds.seconds).getOrElse(sys.error("valid tracked time"))
      val fullTime    = minimalTime.attributedTo(userNameText).recordedAt(sampleInstant)
      val reaction    = ReactionContent.from(reactionText).getOrElse(sys.error(s"valid reaction: $reactionText"))

      val minimalTimeCheck =
        parseObject(AddTimeOptionDto.render(minimalTime)) ?= Right(Map("time" -> JsonValue.Int64(seconds)))
      val fullTimeCheck    =
        parseObject(AddTimeOptionDto.render(fullTime)) ?= Right(
          Map(
            "time"      -> JsonValue.Int64(seconds),
            "user_name" -> JsonValue.Str(userNameText),
            "created"   -> JsonValue.Str(Timestamps.render(sampleInstant)),
          )
        )
      val reactionCheck    =
        parseObject(EditReactionOptionDto.render(reaction)) ?= Right(Map("content" -> JsonValue.Str(reaction.value)))
      val collabCheck      =
        parseObject(AddCollaboratorOptionDto.render(permission)) ?=
          Right(Map("permission" -> JsonValue.Str(permission.wireName)))
      val topicsCheck      =
        parseObject(RepoTopicOptionsDto.render(topics)) ?=
          Right(Map("topics" -> JsonValue.Arr(topics.map(t => JsonValue.Str(t.value)))))

      minimalTimeCheck && fullTimeCheck && reactionCheck && collabCheck && topicsCheck
    }

  property(
    "avatar, email, and org-rename option renderers produce valid JSON and share the avatar encoding".tag(Property)
  ):
    forAll(
      avatarBytesGen,
      Gen.choose(0, 5).flatMap(n => Gen.listOfN(n, emailGen).map(_.toVector)),
      orgNameGen,
    ) { (bytes, emails, newOrgName) =>
      val image       = AvatarImage.ofBytes(bytes)
      val accountImg  = AccountOptionDto.renderAvatar(image)
      val orgImg      = OrganizationOptionDto.renderAvatar(image)
      val repoImg     = AvatarOptionDto.render(image)
      val expectedImg = Right(Map("image" -> JsonValue.Str(image.base64)))

      (parseObject(accountImg) ?= expectedImg) &&
      (orgImg ?= accountImg) &&
      (repoImg ?= accountImg) &&
      (parseObject(AccountOptionDto.renderEmails(emails)) ?=
        Right(Map("emails" -> JsonValue.Arr(emails.map(e => JsonValue.Str(e.value)))))) &&
      (parseObject(OrganizationOptionDto.renderRename(newOrgName)) ?=
        Right(Map("new_name" -> JsonValue.Str(newOrgName.value))))
    }

  private val jobAttemptGen: Gen[JobAttempt] =
    Gen.choose(1L, 1000L).map(n => JobAttempt.from(n).getOrElse(sys.error("valid attempt")))

  private val jobStepGen: Gen[JobStepNumber] =
    Gen.choose(0L, 1000L).map(n => JobStepNumber.from(n).getOrElse(sys.error("valid step")))

  private val jobLogQueryGen: Gen[JobLogQuery] =
    for
      attempt         <- Gen.option(jobAttemptGen)
      step            <- Gen.option(jobStepGen)
      query           <- Gen.option(PropertyBase.escapingText)
      caseInsensitive <- Gen.option(Gen.oneOf(true, false))
      format          <- Gen.option(Gen.oneOf(JobLogFormat.Text, JobLogFormat.Ndjson))
    yield JobLogQuery(attempt, step, query, caseInsensitive, format)

  property("ActionQueries.jobLogsQuery emits only present parameters in canonical wire order".tag(Property)):
    forAll(jobLogQueryGen) { query =>
      val rendered = ActionQueries.jobLogsQuery(query)
      val expected = List(
        query.attempt.map(value        => "attempt" -> value.value.toString),
        query.step.map(value           => "step" -> value.value.toString),
        query.query.map(text           => "q" -> text),
        query.caseInsensitive.map(flag => "qi" -> flag.toString),
        query.format.map(fmt           => "format" -> fmt.wireValue),
      ).flatten

      (rendered ?= expected) &&
      (ActionQueries.jobLogs(query.attempt) ?= ActionQueries.jobLogsQuery(JobLogQuery.forAttempt(query.attempt))) &&
      (ActionQueries.jobLogsQuery(JobLogQuery.Empty) ?= Nil)
    }

  private val commitIncludeGen: Gen[CommitInclude] =
    for
      stat         <- Gen.option(Gen.oneOf(true, false))
      verification <- Gen.option(Gen.oneOf(true, false))
      files        <- Gen.option(Gen.oneOf(true, false))
    yield CommitInclude(stat, verification, files)

  private val richPathSegmentGen: Gen[String] =
    Gen
      .listOf(Gen.oneOf("a", "z", "0", "-", "_", " ", "\"", "\\", "é", "中", "\uD83D\uDE00"))
      .map(parts => s"s${parts.mkString}e")

  private val richOwnerGen: Gen[Owner] =
    richPathSegmentGen.map(value => Owner.from(value).getOrElse(sys.error(s"valid owner: $value")))

  private val richRepoGen: Gen[RepoName] =
    richPathSegmentGen.map(value => RepoName.from(value).getOrElse(sys.error(s"valid repo: $value")))

  private val issueNumberGen: Gen[IssueNumber] =
    Gen
      .frequency(
        4 -> Gen.choose(1L, 200L),
        2 -> Gen.choose(1L, Long.MaxValue),
        1 -> Gen.oneOf(1L, 127L, 128L, 9007199254740993L, Long.MaxValue),
      )
      .map(number => IssueNumber.from(number).getOrElse(sys.error(s"valid issue number: $number")))

  private val repositoryFlagGen: Gen[RepositoryFlag] =
    richPathSegmentGen.map(value => RepositoryFlag.from(value).getOrElse(sys.error(s"valid flag: $value")))

  property(
    "IssueMetaDto.render and RepositoryFlagWire.renderReplace round-trip escaped and empty payloads".tag(Property)
  ):
    forAll(
      richOwnerGen,
      richRepoGen,
      issueNumberGen,
      Gen.choose(0, 5).flatMap(n => Gen.listOfN(n, repositoryFlagGen).map(_.toVector)),
    ) { (owner, repo, number, flags) =>
      val ref          = IssueRef(owner, repo, number)
      val metaJson     = IssueMetaDto.render(ref)
      val flagsJson    = RepositoryFlagWire.renderReplace(flags)
      val emptyJson    = RepositoryFlagWire.renderReplace(Vector.empty)
      val roundTripped =
        Json.parse(flagsJson).flatMap:
          case obj: JsonValue.Obj => RepositoryFlagWire.toDomainAll(JsonPath.Root, JsonFields.from(obj).texts("flags"))
          case other              => Left(DecodeFailure(JsonPath.Root, other.kind))

      (parseObject(metaJson) ?= Right(
        Map(
          "owner" -> JsonValue.Str(owner.value),
          "repo"  -> JsonValue.Str(repo.value),
          "index" -> JsonValue.Int64(number.value),
        )
      )) &&
      (parseObject(flagsJson) ?= Right(Map("flags" -> JsonValue.Arr(flags.map(flag => JsonValue.Str(flag.value)))))) &&
      (roundTripped ?= Right(flags)) &&
      (emptyJson ?= """{"flags":[]}""") &&
      (parseObject(emptyJson) ?= Right(Map("flags" -> JsonValue.EmptyArr)))
    }

  property(
    "GitDataQueries commitInclude, noteInclude, and compareInclude preserve stat omission and ordering".tag(Property)
  ):
    forAll(commitIncludeGen) { include =>
      val note    = GitDataQueries.noteInclude(include)
      val compare = GitDataQueries.compareInclude(include)
      val commit  = GitDataQueries.commitInclude(include)

      val expectedNote   = List(
        include.verification.map(flag => "verification" -> flag.toString),
        include.files.map(flag        => "files" -> flag.toString),
      ).flatten
      val expectedCommit = include.stat.map(flag => "stat" -> flag.toString).toList ++ expectedNote

      (note ?= expectedNote) &&
      (compare ?= note) &&
      (commit ?= expectedCommit) &&
      Prop.propBoolean(!note.exists((k, _) => k.contentEquals("stat"))).label("noteInclude must omit stat") &&
      Prop.propBoolean(!compare.exists((k, _) => k.contentEquals("stat"))).label("compareInclude must omit stat")
    }
