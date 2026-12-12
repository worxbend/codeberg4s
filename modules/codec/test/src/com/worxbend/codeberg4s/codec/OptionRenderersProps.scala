package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.RepoName
import com.worxbend.codeberg4s.issues.*
import com.worxbend.codeberg4s.issues.wire.*
import com.worxbend.codeberg4s.pulls.*
import com.worxbend.codeberg4s.pulls.wire.*
import com.worxbend.codeberg4s.repositories.BranchName
import com.worxbend.codeberg4s.repositories.TagName
import com.worxbend.codeberg4s.repositories.access.*
import com.worxbend.codeberg4s.repositories.access.wire.*
import com.worxbend.codeberg4s.repositories.actions.*
import com.worxbend.codeberg4s.repositories.actions.wire.*
import com.worxbend.codeberg4s.repositories.admin.*
import com.worxbend.codeberg4s.repositories.admin.wire.*
import com.worxbend.codeberg4s.repositories.gitdata.ApplyDiffPatch
import com.worxbend.codeberg4s.repositories.gitdata.wire.DiffPatchOptionsDto
import com.worxbend.codeberg4s.repositories.gitdata.wire.NoteOptionsDto
import com.worxbend.codeberg4s.repositories.hooks.*
import com.worxbend.codeberg4s.repositories.hooks.wire.*
import com.worxbend.codeberg4s.repositories.publishing.*
import com.worxbend.codeberg4s.repositories.publishing.wire.*

import org.scalacheck.Gen
import org.scalacheck.Prop
import org.scalacheck.Prop.forAll

/** Escaping and valid-JSON round-trip properties for wire option renderers.
  *
  * Every option renderer emits a request body from caller-supplied text. Feeding adversarial strings with quotes,
  * backslashes, newlines, C0 control characters, DEL, JavaScript line terminators, and supplementary-plane emoji must
  * always yield valid JSON objects whose parsed string fields match the input verbatim.
  */
final class OptionRenderersProps extends PropertyBase:

  private val sampleRepo: RepoName          = RepoName.from("codeberg4s").getOrElse(sys.error("valid repo"))
  private val sampleBranch: BranchName      = BranchName.from("main").getOrElse(sys.error("valid branch"))
  private val sampleTag: TagName            = TagName.from("v1.0.0").getOrElse(sys.error("valid tag"))
  private val sampleRule: BranchRuleName    = BranchRuleName.from("main").getOrElse(sys.error("valid rule"))
  private val samplePattern: TagNamePattern = TagNamePattern.from("v*").getOrElse(sys.error("valid pattern"))
  private val sampleLabel: LabelName        = LabelName.from("bug").getOrElse(sys.error("valid label"))
  private val sampleColor: LabelColor       = LabelColor.from("ee0701").getOrElse(sys.error("valid color"))
  private val sampleHead: PullRequestHead   = PullRequestHead.branch(sampleBranch)
  private val sampleVar: VariableName       = VariableName.from("MY_VAR").getOrElse(sys.error("valid variable"))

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
      )
    }

  property("pull request option renderers produce valid JSON and preserve escaped text".tag(Property)):
    forAll(safeTitle, nonBlankBody, PropertyBase.escapingText) { (titleText, bodyText, freeText) =>
      val createPr = CreatePullRequest
        .of(titleText, sampleHead, sampleBranch)
        .getOrElse(sys.error(s"valid PR: $titleText"))
        .withBody(freeText)
      val editPr   = EditPullRequest.Empty.withTitle(freeText).withBody(freeText)
      val mergePr  = MergePullRequest
        .using(MergeStyle.Merge)
        .getOrElse(sys.error("valid style"))
        .withTitle(freeText)
        .withMessage(freeText)
      val createRv = CreateReview.Empty.withBody(freeText)
      val dismiss  = DismissReview.Empty.withMessage(freeText)
      val submit   = SubmitReview.saying(ReviewState.Comment).withBody(freeText)
      val comment  = NewReviewComment.onFile("src/Main.scala", bodyText).getOrElse(sys.error("valid comment"))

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
      assertStringFields(NewReviewCommentDto.render(comment), "body" -> comment.body, "path" -> "src/Main.scala")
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
      val diffPatch  = ApplyDiffPatch.of(freeText).withMessage(freeText)
      val pushMirror =
        CreatePushMirror.to("https://codeberg.org/worxbend/codeberg4s.git").every(freeText).onlyBranches(freeText)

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
      assertStringFields(DiffPatchOptionsDto.render(diffPatch), "content" -> freeText, "message" -> freeText) &&
      assertStringFields(PushMirrorOptionDto.render(pushMirror), "interval" -> freeText, "branch_filter" -> freeText)
    }
