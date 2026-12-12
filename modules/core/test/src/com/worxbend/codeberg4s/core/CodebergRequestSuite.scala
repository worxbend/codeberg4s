package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.HttpMethod

import munit.FunSuite

final class CodebergRequestSuite extends FunSuite:

  test("toString masks sensitive headers and query parameters while preserving operation, method, path and body"):
    val querySecrets  = List(
      "token"         -> "q-tok-value",
      "access_token"  -> "q-access-value",
      "private_token" -> "q-private-value",
      "password"      -> "q-pw-value",
      "sudo"          -> "q-sudo-value",
      "Token"         -> "q-mixed-tok",
    )
    val headerSecrets = List(
      "Set-Cookie"          -> "h-set-cookie",
      "Authorization"       -> "h-auth",
      "Proxy-Authorization" -> "h-proxy-auth",
      "Cookie"              -> "h-cookie",
      "Sudo"                -> "h-sudo",
      "X-Forgejo-OTP"       -> "h-forgejo-otp",
      "X-Gitea-OTP"         -> "h-gitea-otp",
    )
    val body          = RequestBody.Json("{\"secret\":\"body-secret-value\"}")
    val request       = CodebergRequest(
      operation = "repos.create",
      method    = HttpMethod.Post,
      path      = List("repos", "octo", "demo"),
      query     = querySecrets :+ ("page" -> "3"),
      headers   = headerSecrets :+ ("Accept" -> "application/json"),
      body      = Some(body),
    )

    val rendered = request.toString
    assert(rendered.startsWith("CodebergRequest(repos.create,Post,List(repos, octo, demo),"), rendered)
    assert(rendered.contains("(page,3)"), rendered)
    assert(rendered.contains("(Accept,application/json)"), rendered)
    assert(rendered.contains(s"Some(${body.toString})"), rendered)

    (querySecrets ++ headerSecrets).foreach: (name, secret) =>
      assert(!rendered.contains(secret), s"$name value leaked in: $rendered")
      assert(rendered.contains(s"($name,${Redaction.Mask})"), s"$name was not masked in: $rendered")
    assert(!rendered.contains("body-secret-value"), rendered)

  test("read builds a GET with Nil headers, no body, and preserved repeated query order"):
    val query   = List("labels" -> "bug", "labels" -> "docs", "page" -> "2", "limit" -> "50")
    val request = CodebergRequest.read("issues.list", List("repos", "octo", "demo", "issues"), query)

    assertEquals(request.operation, "issues.list")
    assertEquals(request.method, HttpMethod.Get)
    assertEquals(request.path, List("repos", "octo", "demo", "issues"))
    assertEquals(request.query, query)
    assertEquals(request.headers, Nil)
    assertEquals(request.body, None)

  test("write builds a JSON request with the supplied method, Nil query, and Nil headers"):
    val request = CodebergRequest.write("issues.create", HttpMethod.Post, List("repos", "octo", "demo", "issues"), "{}")

    assertEquals(request.operation, "issues.create")
    assertEquals(request.method, HttpMethod.Post)
    assertEquals(request.path, List("repos", "octo", "demo", "issues"))
    assertEquals(request.query, Nil)
    assertEquals(request.headers, Nil)
    assertEquals(request.body, Some(RequestBody.Json("{}")))

  test("bodiless 3-arg and 4-arg overloads omit the body while preserving query order and Nil headers"):
    val query    = List("style" -> "rebase", "style" -> "merge", "delete" -> "true")
    val withoutQ = CodebergRequest.bodiless("pulls.update", HttpMethod.Put, List("repos", "octo", "demo", "pulls", "1"))
    val withQuery =
      CodebergRequest.bodiless("pulls.update", HttpMethod.Put, List("repos", "octo", "demo", "pulls", "1"), query)

    assertEquals(withoutQ.method, HttpMethod.Put)
    assertEquals(withoutQ.query, Nil)
    assertEquals(withoutQ.headers, Nil)
    assertEquals(withoutQ.body, None)

    assertEquals(withQuery.method, HttpMethod.Put)
    assertEquals(withQuery.query, query)
    assertEquals(withQuery.headers, Nil)
    assertEquals(withQuery.body, None)

  test("empty carries Some(RequestBody.Empty) and stays distinct from bodiless"):
    val path     = List("repos", "octo", "demo", "subscription")
    val emptyReq = CodebergRequest.empty("repos.watch", HttpMethod.Put, path)
    val bareReq  = CodebergRequest.bodiless("repos.watch", HttpMethod.Put, path)

    assertEquals(emptyReq.method, HttpMethod.Put)
    assertEquals(emptyReq.query, Nil)
    assertEquals(emptyReq.headers, Nil)
    assertEquals(emptyReq.body, Some(RequestBody.Empty))
    assert(emptyReq != bareReq, "empty and bodiless must produce distinct requests")

  test("remove and removeWithBody both use Delete with Nil headers and differ only in body"):
    val path    = List("repos", "octo", "demo", "labels")
    val bare    = CodebergRequest.remove("labels.delete", path)
    val payload = """{"labels":[1,2]}"""
    val withBod = CodebergRequest.removeWithBody("labels.remove", path, payload)

    assertEquals(bare.method, HttpMethod.Delete)
    assertEquals(bare.query, Nil)
    assertEquals(bare.headers, Nil)
    assertEquals(bare.body, None)

    assertEquals(withBod.method, HttpMethod.Delete)
    assertEquals(withBod.query, Nil)
    assertEquals(withBod.headers, Nil)
    assertEquals(withBod.body, Some(RequestBody.Json(payload)))

  test("text builds a request carrying RequestBody.Text with the given media type and Nil headers"):
    val request = CodebergRequest.text(
      "markdown.raw",
      HttpMethod.Post,
      List("markdown", "raw"),
      "# Heading",
      RequestBody.TextMediaType,
    )

    assertEquals(request.method, HttpMethod.Post)
    assertEquals(request.path, List("markdown", "raw"))
    assertEquals(request.query, Nil)
    assertEquals(request.headers, Nil)
    assertEquals(request.body, Some(RequestBody.Text("# Heading", RequestBody.TextMediaType)))

  test("upload builds a POST with preserved repeated query order, Nil headers, and non-JSON body"):
    val query   = List("name" -> "a.bin", "name" -> "b.bin")
    val body    = RequestBody.Multipart("attachment", "a.bin", Array[Byte](1, 2, 3), RequestBody.BinaryMediaType)
    val request = CodebergRequest.upload(
      "releases.uploadAsset",
      List("repos", "octo", "demo", "releases", "1", "assets"),
      query,
      body
    )

    assertEquals(request.method, HttpMethod.Post)
    assertEquals(request.query, query)
    assertEquals(request.headers, Nil)
    assertEquals(request.body, Some(body))
