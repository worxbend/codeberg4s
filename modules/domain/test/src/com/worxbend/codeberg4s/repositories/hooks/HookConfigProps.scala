package com.worxbend.codeberg4s.repositories.hooks

import com.worxbend.codeberg4s.BaseUri
import com.worxbend.codeberg4s.PropertyBase

import org.scalacheck.Arbitrary.arbitrary
import org.scalacheck.Gen
import org.scalacheck.Prop.forAll
import org.scalacheck.Prop.propBoolean

import java.util.Locale

/** What the class note of [[HookConfig]] promises through both entry doors, [[HookConfig.from]] and
  * [[HookConfig.withEntry]]: no redacted key and no `url` carrying user information gets in, and the two doors agree.
  * Keys mix the credential keys, `url`, `content_type` and arbitrary alphanumerics, in random case and padding.
  * `HookSecrecySuite` pins the named cases.
  */
final class HookConfigProps extends PropertyBase:

  private val padding: Gen[String] = Gen.listOf(Gen.const(' ')).map(_.mkString)

  private def randomCase(word: String): Gen[String] =
    Gen
      .listOfN(word.length, arbitrary[Boolean])
      .map(upper => word.zip(upper).map((char, flip) => if flip then char.toUpper else char).mkString)

  private val key: Gen[String] =
    for
      word   <- Gen.oneOf(
                  Gen.oneOf(
                    HookConfig.SecretKey,
                    HookConfig.AuthorizationHeaderKey,
                    HookConfig.UrlKey,
                    HookConfig.ContentTypeKey
                  ),
                  Gen.alphaNumStr,
                )
      cased  <- randomCase(word)
      before <- padding
      after  <- padding
    yield before + cased + after

  private val value: Gen[String] =
    Gen.oneOf(
      arbitrary[String],
      Gen.oneOf("https://user:token@host/x", "HTTPS://u@h/", "https://host/a@b"),
    )

  /** Distinct keys by construction, so the fold's keep-previous-url semantics cannot diverge from `filterNot`. */
  private val entries: Gen[Map[String, String]] =
    Gen.mapOf(Gen.zip(key, value))

  private def normalized(key: String): String =
    key.trim.toLowerCase(Locale.ROOT)

  property("from never keeps a redacted key"):
    forAll(entries) { raw =>
      val leaked = HookConfig.from(raw).entries.keys.filter(k => HookConfig.RedactedKeys.contains(normalized(k)))
      leaked.isEmpty :| s"redacted keys kept: ${leaked.mkString(", ")}"
    }

  property("from never keeps a url carrying user information"):
    forAll(entries) { raw =>
      val leaked = HookConfig
        .from(raw)
        .entries
        .filter((k, v) => normalized(k).equals(HookConfig.UrlKey) && BaseUri.carriesUserInfo(v.toLowerCase(Locale.ROOT)))
      leaked.isEmpty :| s"user-info urls kept under: ${leaked.keys.mkString(", ")}"
    }

  property("withEntry folded over distinct keys agrees with from"):
    forAll(entries) { raw =>
      val folded = raw.foldLeft(HookConfig.Empty)((config, entry) => config.withEntry(entry._1, entry._2))
      folded.entries.equals(HookConfig.from(raw).entries) :| "withEntry and from disagree"
    }
