package com.worxbend.codeberg4s.repositories.admin.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, Timestamps, WireValues}
import com.worxbend.codeberg4s.repositories.admin.{
  ChangeFiles,
  CommitDates,
  CommitIdentity,
  CommitOptions,
  CreateFile,
  DeleteFile,
  FileBytes,
  FileOperation,
  UpdateFile
}
import com.worxbend.codeberg4s.repositories.{CommitSha, ContentPath}
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** Forgejo's four contents-write request models — `CreateFileOptions`, `UpdateFileOptions`, `DeleteFileOptions` and
  * `ChangeFilesOptions`.
  *
  * One object for four models because they share eight properties, and each adds at most three of its own (`content`,
  * `sha`, `from_path` or `files`); rule 4 of [[com.worxbend.codeberg4s.codec.WireConventions]] says a wire spelling is
  * written exactly once. The shared part is [[appendCommitFields]], which renders
  * [[com.worxbend.codeberg4s.repositories.admin.CommitOptions]]; each `render*` adds only what its own model declares.
  *
  * ==Content is Base64 and the type says so==
  *
  * `content` is described by the spec as "content must be base64 encoded" on both the create and the update.
  * [[com.worxbend.codeberg4s.repositories.admin.FileBytes]] is what guarantees that here: the renderer emits
  * `FileBytes.base64` verbatim and has no way to be handed raw text by mistake.
  *
  * ==The sha guard is never omitted==
  *
  * `sha` is required by the spec on the update and the delete, and by
  * [[com.worxbend.codeberg4s.repositories.admin.UpdateFile]] and
  * [[com.worxbend.codeberg4s.repositories.admin.DeleteFile]] here, so it is always emitted. It is what makes a
  * concurrent edit a `409` instead of a silent overwrite; see those two types for the argument.
  */
private[codeberg4s] object FileOptionsDto:

  /** The wire key the Base64 file content travels under, on the create, the update and each batch operation. */
  val ContentKey: String = "content"

  /** The wire key the expected blob id travels under. */
  val ShaKey: String = "sha"

  /** The wire key the source path of a move travels under, on the update and each batch update operation. */
  val FromPathKey: String = "from_path"

  /** The wire key the batch's operation list travels under. */
  val FilesKey: String = "files"

  /** The wire key the target branch travels under. */
  val BranchKey: String = "branch"

  /** The wire key the branch to create for the commit travels under. */
  val NewBranchKey: String = "new_branch"

  /** The wire key the commit message travels under. */
  val MessageKey: String = "message"

  /** The wire key the commit author travels under, at the top level and inside `dates`. */
  val AuthorKey: String = "author"

  /** The wire key the committer travels under, at the top level and inside `dates`. */
  val CommitterKey: String = "committer"

  /** The wire key the nested `CommitDateOptions` object travels under. */
  val DatesKey: String = "dates"

  /** The wire key the sign-off flag travels under. */
  val SignoffKey: String = "signoff"

  /** The wire key the flag allowing an existing `new_branch` to be overwritten travels under. */
  val ForceOverwriteNewBranchKey: String = "force_overwrite_new_branch"

  /** The wire key an identity's name travels under. */
  val NameKey: String = "name"

  /** The wire key an identity's email travels under. */
  val EmailKey: String = "email"

  /** Renders `command` as the JSON body to `POST /repos/{owner}/{repo}/contents/{filepath}`. */
  def renderCreate(command: CreateFile): String =
    renderWithCommit(command.commit): builder =>
      builder.addOne(ContentKey -> JsonValue.Str(command.content.base64)).discard

  /** Renders `command` as the JSON body to `PUT /repos/{owner}/{repo}/contents/{filepath}`. */
  def renderUpdate(command: UpdateFile): String =
    renderWithCommit(command.commit): builder =>
      appendUpdateFields(builder, command.content, command.expectedSha, command.fromPath)

  /** Renders `command` as the JSON body to `DELETE /repos/{owner}/{repo}/contents/{filepath}`. */
  def renderDelete(command: DeleteFile): String =
    renderWithCommit(command.commit): builder =>
      builder.addOne(ShaKey -> JsonValue.Str(command.expectedSha.value)).discard

  /** Renders `command` as the JSON body to `POST /repos/{owner}/{repo}/contents`.
    *
    * The operations keep the order the caller put them in, because that is Forgejo's application order and a batch that
    * moves a file before editing it depends on it.
    */
  def renderChange(command: ChangeFiles): String =
    renderWithCommit(command.commit): builder =>
      builder.addOne(FilesKey -> JsonValue.Arr(command.operations.map(operation))).discard

  private def renderWithCommit(options: CommitOptions)(appendPrefix: VectorBuilder[(String, JsonValue)] => Unit)
      : String =
    val builder = VectorBuilder[(String, JsonValue)]()
    appendPrefix(builder)
    appendCommitFields(builder, options)
    Json.render(JsonValue.Obj(builder.result()))

  /** The update's own properties, shared by the single-file update and each batch update operation.
    *
    * `from_path` is emitted only when the update moves the file; an empty one would ask Forgejo to move the file from a
    * path called nothing.
    */
  private def appendUpdateFields(
      builder: VectorBuilder[(String, JsonValue)],
      content: FileBytes,
      sha: CommitSha,
      fromPath: Option[ContentPath],
  ): Unit =
    builder.addOne(ContentKey -> JsonValue.Str(content.base64)).discard
    builder.addOne(ShaKey -> JsonValue.Str(sha.value)).discard
    WireValues.appendStrOf(builder, FromPathKey, fromPath)(_.value)

  /** The eight properties every contents write shares, rendered once. */
  private def appendCommitFields(builder: VectorBuilder[(String, JsonValue)], options: CommitOptions): Unit =
    builder.addOne(SignoffKey -> WireValues.bool(options.signoff)).discard
    builder.addOne(ForceOverwriteNewBranchKey -> WireValues.bool(options.forceOverwriteNewBranch)).discard
    WireValues.appendStrOf(builder, BranchKey, options.branch)(_.value)
    WireValues.appendStrOf(builder, NewBranchKey, options.newBranch)(_.value)
    WireValues.appendStr(builder, MessageKey, options.message)
    WireValues.appendValue(builder, AuthorKey, options.author)(identityOf)
    WireValues.appendValue(builder, CommitterKey, options.committer)(identityOf)
    WireValues.appendValue(builder, DatesKey, dates(options.dates))(identity)

  /** A `name`/`email` identity object holding only the halves that were set; shared with the diffpatch renderer. */
  private[repositories] def identityOf(who: CommitIdentity): JsonValue =
    val builder = VectorBuilder[(String, JsonValue)]()
    WireValues.appendStr(builder, NameKey, who.name)
    WireValues.appendStr(builder, EmailKey, who.email)
    JsonValue.Obj(builder.result())

  /** The `dates` object, or nothing at all when neither date was set.
    *
    * Emitting `{}` would be a request to date the commit with an empty object, which Forgejo reads as the Go zero time.
    * Omitting the key entirely is what leaves it to date the commit itself.
    */
  private[repositories] def dates(when: CommitDates): Option[JsonValue] =
    val builder = VectorBuilder[(String, JsonValue)]()
    WireValues.appendStrOf(builder, AuthorKey, when.author)(Timestamps.render)
    WireValues.appendStrOf(builder, CommitterKey, when.committer)(Timestamps.render)
    val fields  = builder.result()
    Option.when(fields.nonEmpty)(JsonValue.Obj(fields))

  private def operation(change: FileOperation): JsonValue =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne("operation" -> JsonValue.Str(change.wireValue)).discard
    builder.addOne("path" -> JsonValue.Str(change.path.value)).discard
    appendOperationFields(builder, change)
    JsonValue.Obj(builder.result())

  private def appendOperationFields(builder: VectorBuilder[(String, JsonValue)], change: FileOperation): Unit =
    change match
      case FileOperation.Create(_, content)                =>
        builder.addOne(ContentKey -> JsonValue.Str(content.base64)).discard
      case FileOperation.Update(_, content, sha, fromPath) =>
        appendUpdateFields(builder, content, sha, fromPath)
      case FileOperation.Delete(_, sha)                    =>
        builder.addOne(ShaKey -> JsonValue.Str(sha.value)).discard
