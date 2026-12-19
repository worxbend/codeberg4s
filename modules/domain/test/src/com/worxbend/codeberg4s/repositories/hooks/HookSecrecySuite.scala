package com.worxbend.codeberg4s.repositories.hooks

import com.worxbend.codeberg4s.ValidationError

import munit.FunSuite

/** The redaction guarantee of the credential-bearing types in this group.
  *
  * This suite is the reason [[HookSecret]] is a final class rather than an opaque alias, and the reason [[HookConfig]]
  * has a private constructor. An `opaque type` over `String` has `Any` as its visible upper bound, so `toString` and
  * interpolation would dispatch to `String` outside the defining scope and print the material; and a `HookConfig` a
  * caller could build directly would be a map anyone could put a secret into. The assertions below are what make "a
  * webhook secret cannot reach a log" a property rather than a comment. It mirrors `ActionSecrecySuite`, deliberately.
  */
final class HookSecrecySuite extends FunSuite:

  private val Material: String = "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBg\n-----END PRIVATE KEY-----"

  private val UserInfoUrl: String = "https://bot:token@hooks.example/x"

  test("a hook secret keeps its material verbatim, newlines included"):
    assertEquals(secret(Material).reveal, Material)

  test("a hook secret is not trimmed, because whitespace in a signing key can be significant"):
    assertEquals(secret("  padded  ").reveal, "  padded  ")

  test("a hook secret accepts a control character, because it travels escaped inside a JSON body"):
    assert(HookSecret.from("line\r\nline").isRight, "a multi-line secret must be accepted")

  test("a hook secret rejects an empty value, because Forgejo reads that as no signing at all"):
    assertEquals(HookSecret.from("").swap.toOption.map(_.field), Some("hookSecret"))

  test("the rejection message is fixed and never echoes input"):
    assertEquals(HookSecret.from(""), Left(ValidationError("hookSecret", "must not be empty")))

  test("toString renders the mask, never the material"):
    assertEquals(secret(Material).toString, HookSecret.Redacted)

  test("string interpolation renders the mask, never the material"):
    val interpolated = s"${secret(Material)}"

    assert(!interpolated.contains("PRIVATE"), "interpolation leaked the secret")
    assertEquals(interpolated, HookSecret.Redacted)

  test("redacted renders the mask"):
    assertEquals(secret(Material).redacted, HookSecret.Redacted)

  test("hook secrets with the same material are equal"):
    assertEquals(secret(Material), secret(Material))
    assertEquals(secret(Material).hashCode(), secret(Material).hashCode())

  test("a hook secret's hash is not String.hashCode of the material"):
    assertNotEquals(secret(Material).hashCode(), Material.hashCode)

  test("hook secrets with different material are not equal"):
    assertNotEquals(secret(Material), secret("something else"))

  test("a hook secret is not equal to the bare string it wraps, so comparing one cannot unwrap it"):
    assert(!secret(Material).equals(Material), "a hook secret compared equal to its own material")
    assert(!secret(Material).equals(HookSecret.Redacted), "a hook secret compared equal to its mask")

  test("a create command holding a secret cannot print it through its generated toString"):
    val command = CreateHook.to(HookType.Forgejo, "https://ci.example/hook", HookContentType.Json).signedWith(
      secret(Material)
    )

    assert(!command.toString.contains("PRIVATE"), s"the generated toString leaked the secret: $command")

  test("an edit command holding an authorization header cannot print it either"):
    val command = EditHook.Empty.authorization(secret("token abc123"))

    assert(!command.toString.contains("abc123"), s"the generated toString leaked the header: $command")

  // --- the config is the other half of the guarantee -------------------------

  test("a config built from a payload drops a secret the instance sent back"):
    val config = HookConfig.from(Map("url" -> "https://ci.example", "secret" -> "hunter2"))

    assertEquals(config.valueOf(HookConfig.SecretKey), None)
    assert(!config.toString.contains("hunter2"), s"a secret survived into the config: $config")

  test("a config drops an authorization header the instance sent back"):
    val config = HookConfig.from(Map("authorization_header" -> "token abc123"))

    assertEquals(config.entries, Map.empty[String, String])

  test("the drop is case-insensitive, because a key is dropped on suspicion"):
    val config = HookConfig.from(Map("Secret" -> "hunter2", "AUTHORIZATION_HEADER" -> "token abc"))

    assert(!config.toString.contains("hunter2"), s"a differently-cased secret survived: $config")
    assertEquals(config.entries, Map.empty[String, String])

  test("a webhook url carrying user information is not stored, so toString cannot print the token"):
    val config = HookConfig.of(
      "https://bot:token@hooks.example/services/T/B/secret",
      HookContentType.Json,
    )

    assertEquals(config.url, None)
    assert(!config.toString.contains("token"), config.toString)
    assert(!config.toString.contains("bot:"), config.toString)

  test("a url carrying user information is dropped on read, the same way a secret key is"):
    val config = HookConfig.from(
      Map("url" -> "https://bot:token@hooks.example/hook", "content_type" -> "json")
    )

    assertEquals(config.url, None)
    assert(!config.toString.contains("token"), config.toString)

  test("replacing the url with one that carries user information keeps the previous url"):
    val config = HookConfig
      .of("https://ci.example", HookContentType.Json)
      .withEntry("url", "https://bot:token@hooks.example/hook")

    assertEquals(config.url, Some("https://ci.example"))
    assert(!config.toString.contains("token"), config.toString)

  test("a url carrying user information is dropped under a differently-cased or padded key"):
    val read    = HookConfig.from(Map("URL" -> UserInfoUrl))
    val written = HookConfig.Empty.withEntry(" Url ", UserInfoUrl)

    assertEquals(read.entries, Map.empty[String, String])
    assertEquals(written.entries, Map.empty[String, String])
    assert(!read.toString.contains("token"), read.toString)
    assert(!written.toString.contains("token"), written.toString)

  test("a url with an upper-case scheme carrying user information is not stored either"):
    val config = HookConfig.of("HTTPS://bot:token@hooks.example/x", HookContentType.Json)

    assertEquals(config.url, None)
    assert(!config.toString.contains("token"), config.toString)

  test("a url with an upper-case scheme and no user information is stored verbatim"):
    val url = "HTTPS://hooks.example/x"

    assertEquals(HookConfig.of(url, HookContentType.Json).url, Some(url))

  test("a padded or differently-cased secret key is dropped on write and on read"):
    val written = HookConfig.Empty.withEntry("Secret", "hunter2")
    val read    = HookConfig.from(Map(" secret " -> "hunter2"))

    assertEquals(written.entries, Map.empty[String, String])
    assertEquals(read.entries, Map.empty[String, String])

  test("Unicode-whitespace, ASCII/C1-control, space-separator, and BOM padded keys and URLs are still refused"):
    val paddedKeys = Vector(
      "\u2003secret\u3000"               -> "hunter2",
      "\u0000secret"                     -> "hunter2",
      "\u007fsecret\u007f"               -> "hunter2",
      "\u0085secret\u0085"               -> "hunter2",
      "\u00a0secret\u202f"               -> "hunter2",
      "\ufeffsecret\ufeff"               -> "hunter2",
      "\u3000AUTHORIZATION_HEADER\u2003" -> "token abc123",
      "\u0000authorization_header"       -> "token abc123",
      "\ufeff\u00a0authorization_header" -> "token abc123",
      "\u2003url\u3000"                  -> UserInfoUrl,
      "\u0000URL"                        -> UserInfoUrl,
      "\u007fURL"                        -> UserInfoUrl,
      "\u0085url"                        -> UserInfoUrl,
      "\u00a0url\u202f"                  -> UserInfoUrl,
      "\ufeffurl"                        -> UserInfoUrl,
    )
    paddedKeys.foreach: (key, value) =>
      val fromMap  = HookConfig.from(Map(key -> value))
      val viaEntry = HookConfig.Empty.withEntry(key, value)
      assertEquals(fromMap.entries, Map.empty[String, String], s"from kept refused key '$key'")
      assertEquals(viaEntry.entries, Map.empty[String, String], s"withEntry kept refused key '$key'")

    Vector(
      "\u2003https://bot:token@hooks.example/hook",
      "\u3000//bot:token@hooks.example/hook",
      "\u2003ssh://git:token@hooks.example/hook",
      "\u0000https://bot:token@hooks.example/hook",
      "\u0000//bot:token@hooks.example/hook",
      "\u007fhttps://bot:token@hooks.example/hook",
      "\u0085https://bot:token@hooks.example/hook",
      "\u00a0https://bot:token@hooks.example/hook",
      "\u202f//bot:token@hooks.example/hook",
      "\ufeffhttps://bot:token@hooks.example/hook",
      "https://bot:p?token@hooks.example/hook",
      "https://bot:p#token@hooks.example/hook",
    ).foreach: paddedUrl =>
      val ofConfig   = HookConfig.of(paddedUrl, HookContentType.Json)
      val fromConfig = HookConfig.from(Map("url" -> paddedUrl))
      assertEquals(ofConfig.url, None, s"HookConfig.of kept '$paddedUrl'")
      assertEquals(fromConfig.url, None, s"HookConfig.from kept '$paddedUrl'")
      assert(!ofConfig.toString.contains("token"), ofConfig.toString)
      assert(!fromConfig.toString.contains("token"), fromConfig.toString)

  test("an at sign in the webhook path is not user information"):
    val url = "https://hooks.example/services/@me"

    assertEquals(HookConfig.of(url, HookContentType.Json).url, Some(url))

  test("a caller cannot put a secret into a config either"):
    val config = HookConfig.of("https://ci.example", HookContentType.Json).withEntry("secret", "hunter2")

    assertEquals(config.valueOf(HookConfig.SecretKey), None)
    assertEquals(config.url, Some("https://ci.example"))

  test("an ordinary entry is kept, so the drop is targeted and not a blanket refusal"):
    val config = HookConfig.of("https://ci.example", HookContentType.Json).withEntry("channel", "#builds")

    assertEquals(config.valueOf("channel"), Some("#builds"))
    assertEquals(config.contentType, Some(HookContentType.Json))

  test("config entries render in key order, so a request body is reproducible"):
    val config = HookConfig.from(Map("url" -> "u", "content_type" -> "json", "channel" -> "c"))

    assertEquals(config.sortedEntries.map((key, _) => key), Vector("channel", "content_type", "url"))

  test("from returns Empty when given no entries or only refused entries, and keeps safe maps intact"):
    assert(HookConfig.from(Map.empty) eq HookConfig.Empty)
    assert(HookConfig.from(Map("secret" -> "hunter2")) eq HookConfig.Empty)
    val safe = Map("url" -> "https://ci.example", "content_type" -> "json")
    assert(HookConfig.from(safe).entries eq safe)

  test("a Webhook masks any user-information-bearing top-level url in toString"):
    val hook = Webhook(
      id            = orFail(HookId.from(7L)),
      hookType      = Some(HookType.Forgejo),
      configuration = HookConfig.Empty,
      events        = Vector(HookEvent.Push),
      url           = Some(UserInfoUrl),
      branchFilter  = None,
      isActive      = Some(true),
      createdAt     = None,
      updatedAt     = None,
    )

    assert(!hook.toString.contains("token"), hook.toString)
    assert(!hook.toString.contains("bot:"), hook.toString)
    assert(hook.toString.contains(HookSecret.Redacted), hook.toString)

  test("a Webhook keeps an ordinary top-level url visible in toString"):
    val pathAtUrl = "https://hooks.example/services/@me"
    val hook      = Webhook(
      id            = orFail(HookId.from(7L)),
      hookType      = Some(HookType.Forgejo),
      configuration = HookConfig.Empty,
      events        = Vector(HookEvent.Push),
      url           = Some(pathAtUrl),
      branchFilter  = None,
      isActive      = Some(true),
      createdAt     = None,
      updatedAt     = None,
    )

    assert(hook.toString.contains(pathAtUrl), hook.toString)

  private def secret(value: String): HookSecret =
    orFail(HookSecret.from(value))

  private def orFail[A](result: Either[ValidationError, A]): A =
    result match
      case Right(value) => value
      case Left(error)  => fail(s"invalid fixture: ${error.field} ${error.message}")
