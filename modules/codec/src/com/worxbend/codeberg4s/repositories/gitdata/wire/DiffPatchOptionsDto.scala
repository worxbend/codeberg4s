package com.worxbend.codeberg4s.repositories.gitdata.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue}
import com.worxbend.codeberg4s.repositories.admin.wire.FileOptionsDto
import com.worxbend.codeberg4s.repositories.admin.{CommitDates, CommitIdentity}
import com.worxbend.codeberg4s.repositories.gitdata.{ApplyDiffPatch, GitAuthor}

/** Forgejo's `UpdateFileOptions` request model, as `POST /repos/{owner}/{repo}/diffpatch` consumes it.
  *
  * An object rather than a case class with a `Writer`, for the reason
  * [[com.worxbend.codeberg4s.issues.wire.CreateIssueOptionDto]] gives.
  *
  * '''Only what the caller set is emitted.''' `branch`, `message`, `author` and the rest all mean "let the instance
  * decide" when absent, and sending `"message": ""` instead would suppress the generated commit message rather than
  * accept it. The two booleans are emitted only when `true`, since `false` is what the instance already assumes.
  *
  * `content` is emitted verbatim, without encoding — see
  * [[com.worxbend.codeberg4s.repositories.gitdata.ApplyDiffPatch]] for why this library refuses to guess whether the
  * diffpatch route wants base64. `from_path` is not emitted at all: it names the single file a rename moved, which a
  * patch spanning several files cannot answer, and the spec's own description ties it to the file-editing routes.
  *
  * Every key, the `author`/`committer` identity objects and the nested `dates` object (Forgejo's `CommitDateOptions`)
  * are rendered by [[com.worxbend.codeberg4s.repositories.admin.wire.FileOptionsDto]], which owns those spellings;
  * `dates` is still emitted only when the caller supplied both halves, because
  * [[com.worxbend.codeberg4s.repositories.gitdata.ApplyDiffPatch.dated]] is the only way to set either.
  */
private[codeberg4s] object DiffPatchOptionsDto:

  /** Renders `command` as the JSON body to `POST`. */
  def render(command: ApplyDiffPatch): String =
    Json.render(JsonValue.Obj.from(fields(command)))

  private def fields(command: ApplyDiffPatch): List[(String, JsonValue)] =
    List(
      Some(FileOptionsDto.ContentKey -> JsonValue.Str(command.content)),
      command.sha.map(value      => FileOptionsDto.ShaKey -> JsonValue.Str(value)),
      command.branch.map(target  => FileOptionsDto.BranchKey -> JsonValue.Str(target.value)),
      command.newBranch.map(name => FileOptionsDto.NewBranchKey -> JsonValue.Str(name.value)),
      command.message.map(text   => FileOptionsDto.MessageKey -> JsonValue.Str(text)),
      command.author.map(who     => FileOptionsDto.AuthorKey -> person(who)),
      command.committer.map(who  => FileOptionsDto.CommitterKey -> person(who)),
      command.authorDate
        .zip(command.committerDate)
        .flatMap((author, committer) => FileOptionsDto.dates(CommitDates(Some(author), Some(committer))))
        .map(FileOptionsDto.DatesKey -> _),
      Option.when(command.signoff)(FileOptionsDto.SignoffKey -> JsonValue.Bool(true)),
      Option.when(command.forceOverwriteNewBranch)(FileOptionsDto.ForceOverwriteNewBranchKey -> JsonValue.Bool(true)),
    ).flatten

  /** Adapts the diffpatch route's required-both identity to the shared renderer. */
  private def person(who: GitAuthor): JsonValue =
    FileOptionsDto.identityOf(CommitIdentity(Some(who.name), Some(who.email)))
