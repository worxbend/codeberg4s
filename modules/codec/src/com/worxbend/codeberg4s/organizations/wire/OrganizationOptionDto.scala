package com.worxbend.codeberg4s.organizations.wire

import com.worxbend.codeberg4s.AvatarImage
import com.worxbend.codeberg4s.codec.{Json, JsonValue}
import com.worxbend.codeberg4s.organizations.{CreateOrganization, EditOrganization, OrgName}
import com.worxbend.codeberg4s.syntax.discard
import com.worxbend.codeberg4s.users.account.wire.AccountOptionDto

import scala.collection.immutable.VectorBuilder

/** Forgejo's `CreateOrgOption`, `EditOrgOption`, `RenameOrgOption` and `UpdateUserAvatarOption` request models.
  *
  * One object for four models because they are the four bodies the organisation resource itself accepts and they share
  * a vocabulary — `full_name`, `description`, `email`, `website`, `location`, `visibility`,
  * `repo_admin_change_team_access` — and rule 4 of [[com.worxbend.codeberg4s.codec.WireConventions]] says a wire
  * spelling is written exactly once. An object rather than a case class, for the reason
  * [[com.worxbend.codeberg4s.issues.wire.CreateIssueOptionDto]] gives: a request model is a rendering, not a value
  * anyone holds.
  *
  * '''Derived from `spec/swagger.v1.json`.''' No golden capture of any of these requests exists — every one of them
  * needs a token and `modules/codec/test/resources/golden` was harvested anonymously.
  *
  * ==The create emits only what it was told, unlike most creates in this library==
  *
  * [[com.worxbend.codeberg4s.repositories.admin.wire.RepositoryOptionDto.renderCreate]] emits every Boolean
  * unconditionally, so that what a created repository does is a property of the request rather than of the Forgejo
  * version answering it. This one does not, and the difference is in the models: `CreateRepoOption`'s booleans are
  * plain, while `CreateOrgOption.repo_admin_change_team_access` is a setting whose instance-wide default an operator
  * may have changed on purpose. Asserting `false` for a caller who said nothing would silently override that. It is
  * therefore an `Option[Boolean]` on
  * [[com.worxbend.codeberg4s.organizations.CreateOrganization.repoAdminChangeTeamAccess]] and is emitted only when set.
  *
  * ==`username` is the create's name key==
  *
  * Forgejo stores organisations in the user table, so `CreateOrgOption` spells the handle `username`. It is an
  * [[com.worxbend.codeberg4s.organizations.OrgName]] on the way in; see
  * [[com.worxbend.codeberg4s.organizations.CreateOrganization]] for why.
  */
private[codeberg4s] object OrganizationOptionDto:

  /** The wire key the create sends the organisation handle under. */
  val UsernameKey: String = "username"

  /** The wire key the rename sends the new handle under. */
  val NewNameKey: String = "new_name"

  /** MiMa 0.1.x compatibility forwarder to [[com.worxbend.codeberg4s.users.account.wire.AccountOptionDto.ImageKey]]:
    * the wire key the avatar upload sends its base64 payload under, since both endpoints take `UpdateUserAvatarOption`.
    */
  val ImageKey: String = AccountOptionDto.ImageKey

  /** The wire key of the display name, on both the create and the edit. */
  val FullNameKey: String = "full_name"

  /** The wire key of the organisation description. */
  val DescriptionKey: String = "description"

  /** The wire key of the organisation email address. */
  val EmailKey: String = "email"

  /** The wire key of the organisation website URL. */
  val WebsiteKey: String = "website"

  /** The wire key of the organisation location. */
  val LocationKey: String = "location"

  /** The wire key of the organisation visibility. */
  val VisibilityKey: String = "visibility"

  /** The wire key deciding whether repository administrators may change team access. */
  val RepoAdminChangeTeamAccessKey: String = "repo_admin_change_team_access"

  /** Renders `command` as the JSON body to `POST /orgs`.
    *
    * `username` is the model's only required property and is always emitted; everything else appears only when the
    * caller set it. See the object note for why the Boolean is not forced.
    */
  def renderCreate(command: CreateOrganization): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne(UsernameKey -> JsonValue.Str(command.name.value)).discard
    appendProfileFields(
      builder,
      EditOrganization(
        fullName                  = command.fullName,
        description               = command.description,
        email                     = command.email,
        website                   = command.website,
        location                  = command.location,
        visibility                = command.visibility,
        repoAdminChangeTeamAccess = command.repoAdminChangeTeamAccess,
      ),
    )
    Json.render(JsonValue.Obj(builder.result()))

  /** Renders `command` as the JSON body to `PATCH /orgs/{org}`.
    *
    * Emits only what the command set, so [[com.worxbend.codeberg4s.organizations.EditOrganization.Empty]] renders as
    * `{}` — a well-formed request that changes nothing.
    */
  def renderEdit(command: EditOrganization): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    appendProfileFields(builder, command)
    Json.render(JsonValue.Obj(builder.result()))

  /** Appends the seven optional properties `CreateOrgOption` and `EditOrgOption` share, in wire order. */
  private def appendProfileFields(
      builder: VectorBuilder[(String, JsonValue)],
      command: EditOrganization,
  ): Unit =
    command.fullName.foreach(text    => builder.addOne(FullNameKey -> JsonValue.Str(text)).discard)
    command.description.foreach(text => builder.addOne(DescriptionKey -> JsonValue.Str(text)).discard)
    command.email.foreach(address    => builder.addOne(EmailKey -> JsonValue.Str(address)).discard)
    command.website.foreach(url      => builder.addOne(WebsiteKey -> JsonValue.Str(url)).discard)
    command.location.foreach(place   => builder.addOne(LocationKey -> JsonValue.Str(place)).discard)
    command.visibility.foreach(level => builder.addOne(VisibilityKey -> JsonValue.Str(level.wireName)).discard)
    command.repoAdminChangeTeamAccess.foreach(flag =>
      builder.addOne(RepoAdminChangeTeamAccessKey -> JsonValue.Bool(flag)).discard
    )

  /** Renders `RenameOrgOption` — the body of `POST /orgs/{org}/rename`.
    *
    * One key, always emitted: the model declares `new_name` required, and there is no other property. The value is an
    * already-validated [[com.worxbend.codeberg4s.organizations.OrgName]], so what travels here can be a path segment
    * afterwards — which matters, because after this call it '''is''' the path segment every other operation uses.
    */
  def renderRename(newName: OrgName): String =
    Json.render(JsonValue.Obj(NewNameKey -> JsonValue.Str(newName.value)))

  /** Renders `UpdateUserAvatarOption` — the body of `POST /orgs/{org}/avatar`.
    *
    * One key, always emitted. The value is already base64 by construction; see [[com.worxbend.codeberg4s.AvatarImage]]
    * for why the encoding happens there and not here, and
    * [[com.worxbend.codeberg4s.organizations.OrganizationApi.updateAvatar]] for why that type and not a second one.
    * Delegates to [[com.worxbend.codeberg4s.users.account.wire.AccountOptionDto.renderAvatar]], the one renderer of
    * that model.
    */
  def renderAvatar(image: AvatarImage): String =
    AccountOptionDto.renderAvatar(image)
