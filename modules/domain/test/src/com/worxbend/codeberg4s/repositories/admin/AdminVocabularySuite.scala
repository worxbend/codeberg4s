package com.worxbend.codeberg4s.repositories.admin

import munit.FunSuite

/** The four closed sets this group models, and the one rule they all share: every case round-trips through its own wire
  * spelling, and anything outside the set is `None` rather than a failure. The merge and update styles a repository
  * edit carries are `pulls.MergeStyle` and `pulls.UpdateStyle`, tested beside the merge command.
  *
  * The round trip is asserted over `values` rather than case by case, so a case added later whose `wireValue`
  * [[ActivityOperation.parse]] cannot read back fails this suite instead of silently decoding as absent.
  */
final class AdminVocabularySuite extends FunSuite:

  test("every object format round-trips through its wire spelling"):
    ObjectFormat.values.foreach(format => assertEquals(ObjectFormat.parse(format.wireValue), Some(format)))

  test("every trust model round-trips, including the unhyphenated compound one"):
    TrustModel.values.foreach(model => assertEquals(TrustModel.parse(model.wireValue), Some(model)))

  test("the compound trust model is one word on the wire, as Forgejo spells it"):
    assertEquals(TrustModel.CollaboratorCommitter.wireValue, "collaboratorcommitter")

  test("every migration service round-trips"):
    MigrationService.values.foreach(service => assertEquals(MigrationService.parse(service.wireValue), Some(service)))

  test("every activity operation round-trips through its snake_case wire spelling"):
    ActivityOperation.values.foreach(op => assertEquals(ActivityOperation.parse(op.wireValue), Some(op)))

  test("all twenty-seven activity operations the spec enumerates are modelled"):
    assertEquals(ActivityOperation.values.length, 27)

  test("activity operation WireValues aligns with enum ordinals and exact wire spellings"):
    assertEquals(ActivityOperation.WireValues.length, ActivityOperation.values.length)
    ActivityOperation.values.zipWithIndex.foreach: (op, index) =>
      assertEquals(op.ordinal, index)
    assertEquals(
      ActivityOperation.values.toVector.map(op => (op, op.wireValue)),
      AdminVocabularySuite.ActivityOperationWireTable,
    )
    AdminVocabularySuite.ActivityOperationWireTable.foreach: (op, wire) =>
      assertEquals(ActivityOperation.parse(wire), Some(op))

  test("parsing is case-insensitive, because only the spec promises the casing"):
    assertEquals(ObjectFormat.parse("  SHA256 "), Some(ObjectFormat.Sha256))
    assertEquals(TrustModel.parse(" CollaboratorCommitter "), Some(TrustModel.CollaboratorCommitter))
    assertEquals(MigrationService.parse(" GitHub "), Some(MigrationService.GitHub))
    assertEquals(ActivityOperation.parse(" Create_Repo "), Some(ActivityOperation.CreateRepo))

  test("parsing trims, because a value read from configuration often has not been"):
    assertEquals(MigrationService.parse("  gitlab \n"), Some(MigrationService.GitLab))

  test("a value outside the set is absent, not a failure, so one new case cannot cost a whole page"):
    assertEquals(ActivityOperation.parse("teleported_repo"), None)
    assertEquals(ObjectFormat.parse("sha512"), None)
    assertEquals(ObjectFormat.parse("sha3"), None)
    assertEquals(TrustModel.parse("anyone"), None)

  test("a trust model spelled the way a reader would guess is refused, since Forgejo spells it as one word"):
    assertEquals(TrustModel.parse("collaborator-committer"), None)
    assertEquals(TrustModel.parse("collaborator_committer"), None)
    assertEquals(TrustModel.parse(""), None)

  test("a forge Forgejo cannot migrate from is absent rather than a near miss of one it can"):
    assertEquals(MigrationService.parse("bitbucket"), None)
    assertEquals(MigrationService.parse("gitbucket"), Some(MigrationService.GitBucket))

  test("a push spells itself commit_repo, which is the one name a reader would not guess"):
    assertEquals(ActivityOperation.CommitRepo.wireValue, "commit_repo")

object AdminVocabularySuite:

  private val ActivityOperationWireTable: Vector[(ActivityOperation, String)] = Vector(
    ActivityOperation.CreateRepo                -> "create_repo",
    ActivityOperation.RenameRepo                -> "rename_repo",
    ActivityOperation.StarRepo                  -> "star_repo",
    ActivityOperation.WatchRepo                 -> "watch_repo",
    ActivityOperation.CommitRepo                -> "commit_repo",
    ActivityOperation.CreateIssue               -> "create_issue",
    ActivityOperation.CreatePullRequest         -> "create_pull_request",
    ActivityOperation.TransferRepo              -> "transfer_repo",
    ActivityOperation.PushTag                   -> "push_tag",
    ActivityOperation.CommentIssue              -> "comment_issue",
    ActivityOperation.MergePullRequest          -> "merge_pull_request",
    ActivityOperation.CloseIssue                -> "close_issue",
    ActivityOperation.ReopenIssue               -> "reopen_issue",
    ActivityOperation.ClosePullRequest          -> "close_pull_request",
    ActivityOperation.ReopenPullRequest         -> "reopen_pull_request",
    ActivityOperation.DeleteTag                 -> "delete_tag",
    ActivityOperation.DeleteBranch              -> "delete_branch",
    ActivityOperation.MirrorSyncPush            -> "mirror_sync_push",
    ActivityOperation.MirrorSyncCreate          -> "mirror_sync_create",
    ActivityOperation.MirrorSyncDelete          -> "mirror_sync_delete",
    ActivityOperation.ApprovePullRequest        -> "approve_pull_request",
    ActivityOperation.RejectPullRequest         -> "reject_pull_request",
    ActivityOperation.CommentPull               -> "comment_pull",
    ActivityOperation.PublishRelease            -> "publish_release",
    ActivityOperation.PullReviewDismissed       -> "pull_review_dismissed",
    ActivityOperation.PullRequestReadyForReview -> "pull_request_ready_for_review",
    ActivityOperation.AutoMergePullRequest      -> "auto_merge_pull_request",
  )
