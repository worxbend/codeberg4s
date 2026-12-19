package com.worxbend.codeberg4s.repositories.actions.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{Json, WireModel}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.repositories.actions.ActionRunner
import com.worxbend.codeberg4s.repositories.actions.RegisteredRunner
import com.worxbend.codeberg4s.repositories.actions.RunnerRegistrationToken
import com.worxbend.codeberg4s.repositories.actions.RunnerStatus

import munit.FunSuite

import scala.util.hashing.MurmurHash3

/** Decoding the two runner-shaped payloads: a runner and a registration result.
  *
  * '''Payloads written by hand from `spec/swagger.v1.json`, not captured'''; see [[ActionArtifactDto]].
  */
final class ActionRunnerDtoSuite extends FunSuite:

  test("a full runner decodes field for field"):
    val dto = decodeRunner(ActionRunnerDtoSuite.RunnerBody)

    assertEquals(dto.id, Some(37L))
    assertEquals(dto.uuid, Some("3f7c1a2e-0b44-4f11-9a76-1d2c3e4f5a6b"))
    assertEquals(dto.name, Some("build-box-3"))
    assertEquals(dto.status, Some("idle"))
    assertEquals(dto.labels, Vector("ubuntu-latest", "docker"))
    assertEquals(dto.ephemeral, Some(true))

  test("a runner's numeric id becomes the string identifier the path takes"):
    assertEquals(runner(ActionRunnerDtoSuite.RunnerBody).id.value, "37")

  test("a runner whose id is not a positive number cannot be converted, and the failure names the id"):
    assertEquals(runnerFailure("""{"id":0}"""), Some("$.id"))

  test("a runner's status becomes an enum"):
    assertEquals(runner(ActionRunnerDtoSuite.RunnerBody).status, Some(RunnerStatus.Idle))

  test("a status outside the enumerated set becomes absence rather than a failure"):
    assertEquals(runner("""{"id":37,"status":"draining"}""").status, None)

  test("labels are read as strings, because a label read back must not be dropped for its spelling"):
    assertEquals(runner("""{"id":37,"labels":["a,b"]}""").labels, Vector("a,b"))

  test("owner_id and repo_id are zero for the ownership that does not apply, which is absence"):
    val decoded = runner("""{"id":37,"owner_id":0,"repo_id":12}""")

    assertEquals(decoded.ownerId, None)
    assertEquals(decoded.repoId, Some(12L))

  test("a runner without an id cannot be converted"):
    assertEquals(runnerFailure("""{"name":"nameless"}"""), Some("$.id"))

  test("JSON null and an absent key decode identically for every runner field"):
    assertEquals(decodeRunner(ActionRunnerDtoSuite.NullRunnerBody), decodeRunner("""{"id":37}"""))

  test("a null labels array becomes an empty vector rather than aborting the read"):
    assertEquals(decodeRunner("""{"id":37,"labels":null}""").labels, Vector.empty[String])

  test("a bad element of a runner array reports its own position"):
    val dtos = Json.decode[Vector[ActionRunnerDto]]("""[{"id":1},{"name":"no id"}]""") match
      case Right(decoded) => decoded
      case Left(failure)  => fail(s"the array did not decode: ${failure.message}")

    assertEquals(WireModel.all(JsonPath.Root, dtos).swap.toOption.map(_.path.render), Some("$[1].id"))

  test("a registration result carries its token as a masked credential"):
    val result = registered("""{"id":37,"uuid":"abc","token":"QWERTY123"}""")

    assertEquals(result.id.map(_.value), Some("37"))
    assertEquals(result.uuid, Some("abc"))
    assertEquals(result.token.reveal, "QWERTY123")
    assertEquals(result.token.toString, RunnerRegistrationToken.Redacted)

  test("a registration DTO masks its token when rendered, yet keeps the clear value for conversion"):
    val dto = decodeRegistered("""{"id":1,"uuid":"u","token":"s3cr3t"}""")

    assert(!dto.toString.contains("s3cr3t"), dto.toString)
    assert(dto.toString.contains(RunnerRegistrationToken.Redacted), dto.toString)
    assertEquals(dto.token, Some("s3cr3t"))
    assertEquals(dto.toDomain.map(_.token.reveal), Right("s3cr3t"))

  test("RegisteredRunnerDto hashCode matches for equal DTOs and avoids raw String.hashCode on token"):
    val first   = decodeRegistered("""{"id":1,"uuid":"u","token":"s3cr3t"}""")
    val second  = decodeRegistered("""{"id":1,"uuid":"u","token":"s3cr3t"}""")
    val noToken = decodeRegistered("""{"id":1,"uuid":"u"}""")

    assertEquals(first, second)
    assertEquals(first.hashCode(), second.hashCode())
    assertNotEquals(first.hashCode(), MurmurHash3.caseClassHash(first))
    assertEquals(noToken.hashCode(), decodeRegistered("""{"id":1,"uuid":"u"}""").hashCode())

  test("a registration result without a token is a failure, not a runner nobody can start"):
    assertEquals(registeredFailure("""{"id":37,"uuid":"abc"}"""), Some("$.token"))

  test("a registration token the domain rejects is reported at $.token without echoing it"):
    val problem = registeredProblem("""{"token":"\u0001QWERTY123"}""")

    assertEquals(problem.path.render, "$.token")
    assert(!problem.message.contains("QWERTY123"), s"the rejected token reached the failure: ${problem.message}")

  test("a registration result without an id is still usable, because the token is the point"):
    assertEquals(registered("""{"token":"QWERTY123"}""").id, None)

  private def decodeRunner(body: String): ActionRunnerDto =
    Json.decode[ActionRunnerDto](body) match
      case Right(dto)    => dto
      case Left(failure) => fail(s"the payload did not decode: ${failure.path.render} ${failure.message}")

  private def runner(body: String): ActionRunner =
    decodeRunner(body).toDomain match
      case Right(value)  => value
      case Left(failure) => fail(s"the payload did not convert: ${failure.path.render} ${failure.message}")

  private def runnerFailure(body: String): Option[String] =
    decodeRunner(body).toDomain.swap.toOption.map(_.path.render)

  private def registered(body: String): RegisteredRunner =
    decodeRegistered(body).toDomain match
      case Right(value)  => value
      case Left(failure) => fail(s"the payload did not convert: ${failure.path.render} ${failure.message}")

  private def registeredFailure(body: String): Option[String] =
    decodeRegistered(body).toDomain.swap.toOption.map(_.path.render)

  private def registeredProblem(body: String): DecodeFailure =
    decodeRegistered(body).toDomain match
      case Left(problem) => problem
      case Right(value)  => fail(s"expected the conversion to fail, got $value")

  private def decodeRegistered(body: String): RegisteredRunnerDto =
    Json.decode[RegisteredRunnerDto](body) match
      case Right(dto)    => dto
      case Left(failure) => fail(s"the payload did not decode: ${failure.path.render} ${failure.message}")

/** The payloads this suite decodes, shaped to the spec's runner definitions. */
object ActionRunnerDtoSuite:

  private val RunnerBody: String =
    """{
      |  "id": 37,
      |  "uuid": "3f7c1a2e-0b44-4f11-9a76-1d2c3e4f5a6b",
      |  "name": "build-box-3",
      |  "description": "hetzner cx42",
      |  "status": "idle",
      |  "labels": ["ubuntu-latest", "docker"],
      |  "ephemeral": true,
      |  "owner_id": 0,
      |  "repo_id": 12
      |}""".stripMargin

  private val NullRunnerBody: String =
    """{
      |  "id": 37,
      |  "uuid": null,
      |  "name": null,
      |  "description": null,
      |  "status": null,
      |  "labels": null,
      |  "ephemeral": null,
      |  "owner_id": null,
      |  "repo_id": null
      |}""".stripMargin
