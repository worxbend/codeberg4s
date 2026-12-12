package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.CallContext
import com.worxbend.codeberg4s.HttpMethod
import com.worxbend.codeberg4s.ValidationError

import munit.FunSuite

final class TelemetrySuite extends FunSuite:

  private val context: CallContext =
    CallContext("issues.list", HttpMethod.Get, "https://codeberg.org/api/v1/repos/owner/name/issues", None, 3L)

  private val telemetry: Telemetry[Exec.Result] = Telemetry.noOp[Exec.Result]

  test("the no-op sink succeeds on a request"):
    assertEquals(telemetry.onRequest(context), Right(()))

  test("the no-op sink succeeds on a response"):
    assertEquals(telemetry.onResponse(context, 200), Right(()))

  test("the no-op sink succeeds on an error"):
    val error = ValidationError("owner", "must not be blank")

    assertEquals(telemetry.onError(context, error), Right(()))

  test("isNoOp identifies Telemetry.noOp and rejects custom sinks"):
    val custom: Telemetry[Exec.Result] = new Telemetry[Exec.Result]:
      override def onRequest(ctx: CallContext): Exec.Result[Unit]               = Right(())
      override def onResponse(ctx: CallContext, status: Int): Exec.Result[Unit] = Right(())
      override def onError(ctx: CallContext, error: com.worxbend.codeberg4s.CodebergError): Exec.Result[Unit] =
        Right(())

    assert(Telemetry.isNoOp(telemetry))
    assert(!Telemetry.isNoOp(custom))
