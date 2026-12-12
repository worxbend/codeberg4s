package com.worxbend.codeberg4s.miscellaneous.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{Json, JsonFields}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.miscellaneous.{NodeInfo, NodeInfoServices, NodeInfoSoftware, NodeInfoUsage, NodeInfoUsers}

import munit.FunSuite

/** `GET /nodeinfo`, the one model in this module whose keys are camelCase because the schema is not Forgejo's own.
  *
  * '''Derived from `spec/swagger.v1.json`, not from a captured response.''' `golden/MANIFEST.md` records that the
  * endpoint answered `404` with a plain-text body on codeberg.org, so every payload here was written from the
  * `NodeInfo` definition and its four nested models.
  */
final class NodeInfoDtoSuite extends FunSuite:

  test("a full document decodes through every nested model"):
    domain(NodeInfoDtoSuite.FullBody) match
      case Right(info)   =>
        assertEquals(info.version, "2.1")
        assertEquals(info.software.name, "forgejo")
        assertEquals(info.software.version, Some("12.0.0"))
        assertEquals(info.software.repository, Some("https://codeberg.org/forgejo/forgejo"))
        assertEquals(info.software.homepage, Some("https://forgejo.org"))
        assertEquals(info.protocols, Vector("activitypub"))
        assertEquals(info.services, Some(NodeInfoServices(Vector("atom1.0"), Vector("rss2.0"))))
        assertEquals(info.usage.flatMap(_.users), Some(NodeInfoUsers(Some(1234L), Some(56L), Some(7L))))
        assertEquals(info.usage.flatMap(_.localPosts), Some(89L))
        assertEquals(info.usage.flatMap(_.localComments), Some(10L))
        assertEquals(info.hasOpenRegistrations, true)
      case Left(failure) => fail(s"did not convert: ${failure.path.render} ${failure.message}")

  test("the camelCase keys are read as camelCase, which snake_case spellings would not be"):
    domain("""{"version":"2.1","software":{"name":"forgejo"},"open_registrations":true,"local_posts":9}""") match
      case Right(info)   =>
        assertEquals(info.hasOpenRegistrations, false, "open_registrations is not the key this schema uses")
        assertEquals(info.usage, None)
      case Left(failure) => fail(s"did not convert: ${failure.path.render} ${failure.message}")

  test("an absent key and an explicit null decode identically"):
    assertEquals(
      Json.decode[NodeInfoDto]("""{}"""),
      Json.decode[NodeInfoDto](
        """{"version":null,"software":null,"protocols":null,"services":null,"usage":null,
          |"openRegistrations":null,"metadata":null}""".stripMargin.replace("\n", "")
      ),
    )

  test("a null protocols array is an empty vector, never a crash"):
    assertEquals(
      Json.decode[NodeInfoDto]("""{"protocols":null}""").map(_.protocols),
      Right(Vector.empty[String]),
    )

  test("a document naming no schema version fails at $.version"):
    domain("""{"software":{"name":"forgejo"}}""") match
      case Left(failure) => assertEquals(failure.path.render, "$.version")
      case Right(value)  => fail(s"expected a failure, converted $value")

  test("a document naming no software fails at $.software"):
    domain("""{"version":"2.1"}""") match
      case Left(failure) => assertEquals(failure.path.render, "$.software")
      case Right(value)  => fail(s"expected a failure, converted $value")

  test("software that will not identify itself fails at $.software.name, one level down"):
    domain("""{"version":"2.1","software":{"version":"12.0.0"}}""") match
      case Left(failure) => assertEquals(failure.path.render, "$.software.name")
      case Right(value)  => fail(s"expected a failure, converted $value")

  test("a deployment that publishes no usage counts still converts"):
    domain("""{"version":"2.1","software":{"name":"forgejo"},"usage":{"users":{}}}""") match
      case Right(info)   => assertEquals(info.usage.flatMap(_.users), Some(NodeInfoUsers(None, None, None)))
      case Left(failure) => fail(s"did not convert: ${failure.path.render} ${failure.message}")

  test("an absent openRegistrations is read as closed, not as open"):
    domain("""{"version":"2.1","software":{"name":"forgejo"}}""") match
      case Right(info)   => assertEquals(info.hasOpenRegistrations, false)
      case Left(failure) => fail(s"did not convert: ${failure.path.render} ${failure.message}")

  test("the free-form metadata object is read and discarded rather than breaking the decode"):
    domain("""{"version":"2.1","software":{"name":"forgejo"},"metadata":{"nodeName":"x","nested":{"a":1}}}""") match
      case Right(info)   => assertEquals(info.version, "2.1")
      case Left(failure) => fail(s"did not convert: ${failure.path.render} ${failure.message}")

  test("a body that is not JSON is a DecodeFailure, not an exception"):
    assert(Json.decode[NodeInfoDto]("404 page not found").isLeft)

  test("a wrong-kind software field fails at $.software"):
    Vector(""""forgejo"""", "123", "[]").foreach: bad =>
      domain(s"""{"version":"2.1","software":$bad}""") match
        case Left(failure) => assertEquals(failure.path.render, "$.software")
        case Right(value)  => fail(s"expected a failure for software=$bad, converted $value")

  test("non-root toDomainAt prefixes missing-field paths with the enclosing path"):
    val at = JsonPath.Root.field("nodeinfo")

    Json.decode[NodeInfoDto]("""{"software":{"name":"forgejo"}}""").flatMap(_.toDomainAt(at)) match
      case Left(failure) => assertEquals(failure.path.render, "$.nodeinfo.version")
      case Right(value)  => fail(s"expected a failure, converted $value")

    Json.decode[NodeInfoDto]("""{"version":"2.1","software":{"version":"12.0.0"}}""").flatMap(_.toDomainAt(at)) match
      case Left(failure) => assertEquals(failure.path.render, "$.nodeinfo.software.name")
      case Right(value)  => fail(s"expected a failure, converted $value")

  test("malformed string elements in protocols and services fail at their member path"):
    val badProtocol =
      Json.decode[NodeInfoDto]("""{"version":"2.1","software":{"name":"forgejo"},"protocols":["ap",7]}""")
    assertEquals(badProtocol.swap.toOption.map(_.path.render), Some("$.protocols[1]"))

    val badInbound =
      Json.decode[NodeInfoDto]("""{"version":"2.1","software":{"name":"forgejo"},"services":{"inbound":["atom",null]}}""")
    assertEquals(badInbound.swap.toOption.map(_.path.render), Some("$.services.inbound[1]"))

    val badOutbound =
      Json.decode[NodeInfoDto]("""{"version":"2.1","software":{"name":"forgejo"},"services":{"outbound":[{}]}}""")
    assertEquals(badOutbound.swap.toOption.map(_.path.render), Some("$.services.outbound[0]"))

    val lenient =
      domain("""{"version":"2.1","software":{"name":"forgejo"},"protocols":7,"services":{"inbound":"x","outbound":{}}}""")
    assertEquals(
      lenient.map(info => (info.protocols, info.services)),
      Right((Vector.empty, Some(NodeInfoServices(Vector.empty, Vector.empty))))
    )

  test("standalone nested DTO decoders read their own shapes and enforce their own checks"):
    val software = Json
      .decode[NodeInfoSoftwareDto]("""{"name":"forgejo","version":"12.0.0","repository":"https://codeberg.org/forgejo/forgejo","homepage":"https://forgejo.org"}""")
      .flatMap(_.toDomain)
    assertEquals(
      software,
      Right(NodeInfoSoftware(
        "forgejo",
        Some("12.0.0"),
        Some("https://codeberg.org/forgejo/forgejo"),
        Some("https://forgejo.org")
      )),
    )
    assertEquals(
      Json.decode[NodeInfoSoftwareDto](
        """{"version":"12.0.0"}"""
      ).flatMap(_.toDomainAt(JsonPath.Root.field("software"))).swap.toOption.map(_.path.render),
      Some("$.software.name"),
    )

    assertEquals(
      Json.decode[NodeInfoServicesDto]("""{"inbound":["atom1.0"],"outbound":["rss2.0"]}""").map(_.toDomainValue),
      Right(NodeInfoServices(Vector("atom1.0"), Vector("rss2.0"))),
    )
    assertEquals(
      Json.decode[NodeInfoServicesDto]("""{"inbound":["atom1.0",7]}""").swap.toOption.map(_.path.render),
      Some("$.inbound[1]"),
    )
    assertEquals(
      Json.decode[NodeInfoServicesDto]("""{"outbound":[null]}""").swap.toOption.map(_.path.render),
      Some("$.outbound[0]"),
    )

    assertEquals(
      Json.decode[NodeInfoUsageDto](
        """{"users":{"total":10,"activeHalfyear":5,"activeMonth":2},"localPosts":8,"localComments":3}"""
      ).map(_.toDomainValue),
      Right(NodeInfoUsage(Some(NodeInfoUsers(Some(10L), Some(5L), Some(2L))), Some(8L), Some(3L))),
    )
    assertEquals(
      Json.decode[NodeInfoUsersDto]("""{"total":10,"activeHalfyear":5,"activeMonth":2}""").map(_.toDomainValue),
      Right(NodeInfoUsers(Some(10L), Some(5L), Some(2L))),
    )

  test("NodeInfoDto.validateMembers and NodeInfoServicesDto.validateMembers reject non-string array members"):
    val at = JsonPath.Root.field("nodeinfo")

    def fieldsOf(body: String): JsonFields =
      Json.parse(body).toOption.flatMap(_.objOpt).map(JsonFields(_)).getOrElse(fail(s"expected object: $body"))

    assertEquals(
      NodeInfoDto.validateMembers(
        fieldsOf("""{"protocols":["activitypub",true]}"""),
        at
      ).swap.toOption.map(_.path.render),
      Some("$.nodeinfo.protocols[1]"),
    )
    assertEquals(
      NodeInfoDto
        .validateMembers(fieldsOf("""{"protocols":["activitypub"],"services":{"inbound":[1]}}"""), at)
        .swap
        .toOption
        .map(_.path.render),
      Some("$.nodeinfo.services.inbound[0]"),
    )
    assertEquals(
      NodeInfoDto
        .validateMembers(fieldsOf("""{"protocols":["activitypub"],"services":{"outbound":["rss",null]}}"""), at)
        .swap
        .toOption
        .map(_.path.render),
      Some("$.nodeinfo.services.outbound[1]"),
    )
    assertEquals(
      NodeInfoServicesDto.validateMembers(
        fieldsOf("""{"inbound":["atom",false]}"""),
        JsonPath.Root
      ).swap.toOption.map(_.path.render),
      Some("$.inbound[1]"),
    )
    assertEquals(
      NodeInfoServicesDto.validateMembers(
        fieldsOf("""{"outbound":["rss",{}]}"""),
        JsonPath.Root
      ).swap.toOption.map(_.path.render),
      Some("$.outbound[1]"),
    )
    assertEquals(
      NodeInfoDto.validateMembers(
        fieldsOf("""{"protocols":["activitypub"],"services":{"inbound":["atom"],"outbound":["rss"]}}"""),
        at
      ),
      Right(()),
    )

  private def domain(body: String): Either[DecodeFailure, NodeInfo] =
    Json.decode[NodeInfoDto](body).flatMap(_.toDomain)

object NodeInfoDtoSuite:

  private val FullBody: String =
    """{"version":"2.1","software":{"name":"forgejo","version":"12.0.0",
      |"repository":"https://codeberg.org/forgejo/forgejo","homepage":"https://forgejo.org"},
      |"protocols":["activitypub"],"services":{"inbound":["atom1.0"],"outbound":["rss2.0"]},"openRegistrations":true,
      |"usage":{"users":{"total":1234,"activeHalfyear":56,"activeMonth":7},"localPosts":89,"localComments":10},
      |"metadata":{}}""".stripMargin.replace("\n", "")
