package com.worxbend.codeberg4s.organizations.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{Json, WireModel}
import com.worxbend.codeberg4s.organizations.Team
import com.worxbend.codeberg4s.organizations.TeamPermission

import munit.FunSuite

import scala.collection.immutable.TreeMap

/** [[TeamDto]] against hand-written bodies, because no golden capture of a team exists.
  *
  * `golden/MANIFEST.md` records `GET /orgs/{org}/teams` answering `401 token is required` anonymously, so the bodies
  * below are assembled from the pinned spec's `Team` definition and its own `units` / `units_map` examples. They are
  * shape-only evidence and never evidence of optionality — which is exactly why the DTO treats every field as
  * absent-able and the tests below check that it does.
  */
final class TeamDtoSuite extends FunSuite:

  private def decodeTeam(body: String): TeamDto =
    Json.decode[TeamDto](body) match
      case Right(dto)    => dto
      case Left(failure) => fail(s"the body did not decode: ${failure.path.render} ${failure.message}")

  private def domainTeam(body: String): Team =
    decodeTeam(body).toDomain match
      case Right(team)   => team
      case Left(failure) => fail(s"the body did not convert: ${failure.path.render} ${failure.message}")

  test("a full team body decodes field for field"):
    val dto = decodeTeam(TeamDtoSuite.FullTeam)

    assertEquals(dto.id, Some(42L))
    assertEquals(dto.name, Some("maintainers"))
    assertEquals(dto.description, Some("people who may merge"))
    assertEquals(dto.permission, Some("write"))
    assertEquals(dto.units, Vector("repo.code", "repo.issues", "repo.pulls"))
    assertEquals(dto.canCreateOrgRepo, Some(true))
    assertEquals(dto.includesAllRepositories, Some(false))
    assertEquals(dto.organization.flatMap(_.name), Some("forgejo"))

  test("a full team body converts to the domain"):
    val team = domainTeam(TeamDtoSuite.FullTeam)

    assertEquals(team.id.value, 42L)
    assertEquals(team.name, "maintainers")
    assertEquals(team.permission, Some(TeamPermission.Write))
    assertEquals(team.canCreateOrgRepo, true)
    assertEquals(team.includesAllRepositories, false)
    assertEquals(team.organization.map(_.name.value), Some("forgejo"))

  test("units_map becomes per-unit levels, which is the field a caller must read before deciding on a push"):
    val team = domainTeam(TeamDtoSuite.FullTeam)

    assertEquals(
      team.unitPermissions,
      Map(
        "repo.code"   -> TeamPermission.Read,
        "repo.issues" -> TeamPermission.Write,
        "repo.pulls"  -> TeamPermission.Owner,
      ),
    )

  test("the overall permission and the per-unit levels are different answers to different questions"):
    val team = domainTeam(TeamDtoSuite.FullTeam)

    assertEquals(team.permission, Some(TeamPermission.Write))
    assertEquals(team.unitPermissions.get("repo.code"), Some(TeamPermission.Read))

  test("a units_map entry whose level is unrecognised is dropped, not a failure"):
    val team = domainTeam("""{"id":1,"name":"t","units_map":{"repo.code":"read","repo.moon":"teleport"}}""")

    assertEquals(team.unitPermissions, Map("repo.code" -> TeamPermission.Read))

  test("parsed unitPermissions stays backed by a TreeMap even with more than four colliding keys"):
    val keys  = Vector("AaAa", "AaBB", "BBAa", "BBBB", "AaAaAa", "AaAaBB", "AaBBAa", "AaBBBB")
    val pairs = keys.map(key => s""""$key":"write"""").mkString(",")
    val team  = domainTeam(s"""{"id":1,"name":"t","units_map":{$pairs}}""")

    assert(team.unitPermissions.match
      case _: TreeMap[?, ?] => true
      case _                => false)
    assertEquals(team.unitPermissions.size, keys.size)

  test("a units_map entry whose value is not a string is dropped, matching the leniency elsewhere"):
    val dto = decodeTeam("""{"id":1,"name":"t","units_map":{"repo.code":"read","repo.wiki":7}}""")

    assertEquals(dto.unitsMap, Map("repo.code" -> "read"))

  test("a null units_map and a null units array are empty, never a crash"):
    val team = domainTeam("""{"id":1,"name":"t","units":null,"units_map":null}""")

    assertEquals(team.units, Vector.empty[String])
    assertEquals(team.unitPermissions, Map.empty[String, TeamPermission])

  test("malformed units elements fail at their member index while wrong-kind containers remain lenient"):
    Vector("null", "7", "true", "{}", "[]").foreach: bad =>
      val decoded = Json.decode[TeamDto](s"""{"id":1,"name":"t","units":["repo.code",$bad]}""")
      assertEquals(decoded.swap.toOption.map(_.path.render), Some("$.units[1]"))

    val nested = Json.decode[Vector[TeamDto]]("""[{"id":1,"name":"a"},{"id":2,"name":"b","units":[null]}]""")
    assertEquals(nested.swap.toOption.map(_.path.render), Some("$[1].units[0]"))

    assertEquals(domainTeam("""{"id":1,"name":"t","units":"repo.code"}""").units, Vector.empty[String])

  test("an absent field and an explicit null produce the same DTO"):
    val absent = Json.decode[TeamDto]("""{"id":1,"name":"t"}""")

    val explicitNull =
      Json.decode[TeamDto](
        """{"id":1,"name":"t","description":null,"organization":null,"permission":null,"units":null,
          |"units_map":null,"can_create_org_repo":null,"includes_all_repositories":null}""".stripMargin
      )

    assertEquals(absent, explicitNull)

  test("a team reduced to its two required fields still converts"):
    val team = domainTeam("""{"id":7,"name":"owners"}""")

    assertEquals(team.id.value, 7L)
    assertEquals(team.permission, None)
    assertEquals(team.organization, None)
    assertEquals(team.canCreateOrgRepo, false)
    assertEquals(team.includesAllRepositories, false)

  test("a team without an id cannot be converted"):
    Json.decode[TeamDto]("""{"name":"owners"}""").flatMap(_.toDomain) match
      case Left(failure) => assertEquals(failure.path.render, "$.id")
      case Right(team)   => fail(s"expected a failure, converted $team")

  test("a team whose id is zero or negative cannot be converted, because row ids start at 1"):
    Vector(0L, -1L).foreach: badId =>
      Json.decode[TeamDto](s"""{"id":$badId,"name":"owners"}""").flatMap(_.toDomain) match
        case Left(failure) =>
          assertEquals(failure.path.render, "$.id")
          assertEquals(failure.message, "must be at least 1")
        case Right(team)   => fail(s"expected a failure, converted $team")

  test("wrong-kind and overflowing ids decode as None and fail conversion at $.id"):
    Vector(
      """{"id":"42","name":"owners"}""",
      """{"id":true,"name":"owners"}""",
      """{"id":{},"name":"owners"}""",
      """{"id":[],"name":"owners"}""",
      """{"id":null,"name":"owners"}""",
      """{"id":9223372036854775808,"name":"owners"}""",
      """{"id":-9223372036854775809,"name":"owners"}""",
      """{"id":1e30,"name":"owners"}""",
    ).foreach: body =>
      val dto = decodeTeam(body)
      assertEquals(dto.id, None)
      assertEquals(dto.toDomain.swap.toOption.map(_.path.render), Some("$.id"))

  test("a team without a name or with a blank or wrong-kind name cannot be converted"):
    Vector(
      """{"id":7}""",
      """{"id":7,"name":null}""",
      """{"id":7,"name":""}""",
      """{"id":7,"name":"   "}""",
      """{"id":7,"name":42}""",
    ).foreach: body =>
      val dto = decodeTeam(body)
      assertEquals(dto.name, None)
      assertEquals(dto.toDomain.swap.toOption.map(_.path.render), Some("$.name"))

  test("toDomainAt roots both team and embedded organization failures at the provided path"):
    val nestedAt = JsonPath.Root.field("teams").index(2)

    val valid = decodeTeam(TeamDtoSuite.FullTeam).toDomainAt(nestedAt)
    assert(valid.isRight)

    assertEquals(
      decodeTeam("""{"name":"owners"}""").toDomainAt(nestedAt).swap.toOption.map(_.path.render),
      Some("$.teams[2].id"),
    )
    assertEquals(
      decodeTeam("""{"id":7,"name":"   "}""").toDomainAt(nestedAt).swap.toOption.map(_.path.render),
      Some("$.teams[2].name"),
    )
    assertEquals(
      decodeTeam("""{"id":7,"name":"owners","organization":{"name":"forgejo"}}""")
        .toDomainAt(nestedAt)
        .swap
        .toOption
        .map(_.path.render),
      Some("$.teams[2].organization.id"),
    )
    assertEquals(
      decodeTeam("""{"id":7,"name":"owners","organization":{"id":70422,"name":"   "}}""")
        .toDomainAt(nestedAt)
        .swap
        .toOption
        .map(_.path.render),
      Some("$.teams[2].organization.name"),
    )

  test("an unusable embedded organisation reports its failure at the nested path"):
    Json.decode[TeamDto]("""{"id":7,"name":"owners","organization":{"name":"forgejo"}}""").flatMap(_.toDomain) match
      case Left(failure) => assertEquals(failure.path.render, "$.organization.id")
      case Right(team)   => fail(s"expected a failure, converted $team")

  test("an unrecognised permission does not cost the rest of the team"):
    val team = domainTeam("""{"id":7,"name":"owners","permission":"superuser"}""")

    assertEquals(team.permission, None)
    assertEquals(team.name, "owners")

  test("a bad element of a team listing reports its own position"):
    Json.decode[Vector[TeamDto]]("""[{"id":1,"name":"a"},{"id":2}]""") match
      case Right(dtos)   =>
        WireModel.all(JsonPath.Root, dtos) match
          case Left(failure) => assertEquals(failure.path.render, "$[1].name")
          case Right(teams)  => fail(s"expected a failure, converted $teams")
      case Left(failure) => fail(s"the array did not decode: ${failure.message}")

  test("a truncated team body is a DecodeFailure, not an exception"):
    assert(Json.decode[TeamDto]("""{"id":1,"name":"own""").isLeft)
    assert(Json.decode[TeamDto]("<html>not json</html>").isLeft)

/** The bodies this suite decodes, assembled from the pinned spec's `Team` definition and its examples. */
object TeamDtoSuite:

  /** Every one of the spec's nine `Team` properties, with `units` and `units_map` deliberately disagreeing so that the
    * two are not accidentally read from one another.
    */
  private val FullTeam: String =
    """{
      |  "id": 42,
      |  "name": "maintainers",
      |  "description": "people who may merge",
      |  "permission": "write",
      |  "can_create_org_repo": true,
      |  "includes_all_repositories": false,
      |  "units": ["repo.code", "repo.issues", "repo.pulls"],
      |  "units_map": {"repo.code": "read", "repo.issues": "write", "repo.pulls": "owner"},
      |  "organization": {
      |    "id": 70422,
      |    "name": "forgejo",
      |    "full_name": "Forgejo",
      |    "visibility": "public"
      |  }
      |}""".stripMargin
