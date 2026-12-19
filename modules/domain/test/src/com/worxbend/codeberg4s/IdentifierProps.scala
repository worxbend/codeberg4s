package com.worxbend.codeberg4s

import com.worxbend.codeberg4s.issues.AttachmentId
import com.worxbend.codeberg4s.issues.CommentId
import com.worxbend.codeberg4s.issues.IssueNumber
import com.worxbend.codeberg4s.issues.LabelColor
import com.worxbend.codeberg4s.issues.LabelId
import com.worxbend.codeberg4s.issues.LabelName
import com.worxbend.codeberg4s.issues.MilestoneId
import com.worxbend.codeberg4s.issues.MilestoneTitle
import com.worxbend.codeberg4s.issues.PinPosition
import com.worxbend.codeberg4s.issues.ReactionContent
import com.worxbend.codeberg4s.issues.TrackedTimeId
import com.worxbend.codeberg4s.miscellaneous.MarkdownContext
import com.worxbend.codeberg4s.miscellaneous.TemplateName
import com.worxbend.codeberg4s.notifications.NotificationThreadId
import com.worxbend.codeberg4s.notifications.UnreadCount
import com.worxbend.codeberg4s.organizations.OrgName
import com.worxbend.codeberg4s.organizations.TeamId
import com.worxbend.codeberg4s.organizations.TeamInviteId
import com.worxbend.codeberg4s.organizations.TeamName
import com.worxbend.codeberg4s.pulls.PullRequestHead
import com.worxbend.codeberg4s.pulls.PullRequestNumber
import com.worxbend.codeberg4s.pulls.ReviewCommentId
import com.worxbend.codeberg4s.pulls.ReviewId
import com.worxbend.codeberg4s.quota.QuotaSubject
import com.worxbend.codeberg4s.repositories.BranchName
import com.worxbend.codeberg4s.repositories.CommitSha
import com.worxbend.codeberg4s.repositories.ContentPath
import com.worxbend.codeberg4s.repositories.ReleaseId
import com.worxbend.codeberg4s.repositories.RepositoryId
import com.worxbend.codeberg4s.repositories.TagName
import com.worxbend.codeberg4s.repositories.access.ApprovalCount
import com.worxbend.codeberg4s.repositories.access.BranchRuleName
import com.worxbend.codeberg4s.repositories.access.DeployKeyId
import com.worxbend.codeberg4s.repositories.access.TagNamePattern
import com.worxbend.codeberg4s.repositories.access.TagProtectionId
import com.worxbend.codeberg4s.repositories.access.TeamSlug
import com.worxbend.codeberg4s.repositories.actions.ArtifactId
import com.worxbend.codeberg4s.repositories.actions.JobAttempt
import com.worxbend.codeberg4s.repositories.actions.JobId
import com.worxbend.codeberg4s.repositories.actions.JobStepNumber
import com.worxbend.codeberg4s.repositories.actions.RunId
import com.worxbend.codeberg4s.repositories.actions.RunnerId
import com.worxbend.codeberg4s.repositories.actions.RunnerLabel
import com.worxbend.codeberg4s.repositories.actions.SecretName
import com.worxbend.codeberg4s.repositories.actions.TaskId
import com.worxbend.codeberg4s.repositories.actions.VariableName
import com.worxbend.codeberg4s.repositories.actions.WorkflowFileName
import com.worxbend.codeberg4s.repositories.admin.ActivityId
import com.worxbend.codeberg4s.repositories.admin.MirrorName
import com.worxbend.codeberg4s.repositories.admin.TopicId
import com.worxbend.codeberg4s.repositories.gitdata.CompareRange
import com.worxbend.codeberg4s.repositories.gitdata.RefName
import com.worxbend.codeberg4s.repositories.hooks.GitHookName
import com.worxbend.codeberg4s.repositories.hooks.HookId
import com.worxbend.codeberg4s.repositories.hooks.RepositoryFlag
import com.worxbend.codeberg4s.repositories.hooks.WikiPageName
import com.worxbend.codeberg4s.repositories.publishing.AssetId
import com.worxbend.codeberg4s.repositories.publishing.Topic
import com.worxbend.codeberg4s.users.Username
import com.worxbend.codeberg4s.users.account.EmailAddress
import com.worxbend.codeberg4s.users.account.OAuth2ApplicationId
import com.worxbend.codeberg4s.users.social.AccessTokenId
import com.worxbend.codeberg4s.users.social.AccessTokenName
import com.worxbend.codeberg4s.users.social.ArmoredSignature
import com.worxbend.codeberg4s.users.social.BlockId
import com.worxbend.codeberg4s.users.social.GpgKeyId
import com.worxbend.codeberg4s.users.social.GpgKeyToken
import com.worxbend.codeberg4s.users.social.OpenPgpKeyId
import com.worxbend.codeberg4s.users.social.RemoteFollowTarget
import com.worxbend.codeberg4s.users.social.SshKeyId

import org.scalacheck.Gen
import org.scalacheck.Prop
import org.scalacheck.Prop.AnyOperators
import org.scalacheck.Prop.forAll

import scala.annotation.tailrec
import scala.util.Try

import java.util.Base64
import java.util.Locale

/** One opaque string type, reduced to what a property needs to talk about it.
  *
  * The opaque types are all distinct, so nothing can hold a heterogeneous list of them; what the properties below
  * actually need is the `String => Either[ValidationError, String]` each smart constructor induces, plus the promise
  * the accepted value makes. Erasing to that is what lets every string identifier in the tables below share seven
  * properties instead of each growing its own copy.
  *
  * @param name
  *   the type's own name, so a counterexample says which constructor broke
  * @param field
  *   the `ValidationError.field` this type blames, which callers branch on
  * @param valid
  *   values the constructor must accept unchanged
  * @param invariant
  *   what an accepted value promises — checked against every accepted value, however hostile the input
  * @param parse
  *   the smart constructor, followed by `value`
  */
private final case class StringIdentifier(
    name: String,
    field: String,
    valid: Gen[String],
    invariant: String => Boolean,
    parse: String => Either[ValidationError, String],
    controlMessage: String,
)

private object StringIdentifier:

  def apply(
      name: String,
      field: String,
      valid: Gen[String],
      invariant: String => Boolean,
      parse: String => Either[ValidationError, String],
  ): StringIdentifier =
    StringIdentifier(name, field, valid, invariant, parse, "must not contain a control character")

/** One opaque `Long` identifier, erased the same way.
  *
  * Unlike [[StringIdentifier]] the blamed field is not stated: every one of these types reports its own name
  * decapitalised, and deriving it rather than repeating it turns the convention itself into something the properties
  * check.
  *
  * @param minimum
  *   the smallest value the constructor accepts
  */
private final case class NumericIdentifier(
    name: String,
    field: String,
    minimum: Long,
    parse: Long => Either[ValidationError, Long],
)

private object NumericIdentifier:

  def apply(
      name: String,
      minimum: Long,
      parse: Long => Either[ValidationError, Long],
  ): NumericIdentifier =
    NumericIdentifier(name, s"${name.head.toLower}${name.tail}", minimum, parse)

/** One opaque `Int` identifier, erased the same way as [[NumericIdentifier]]. */
private final case class IntNumericIdentifier(
    name: String,
    field: String,
    minimum: Int,
    parse: Int => Either[ValidationError, Int],
)

private object IntNumericIdentifier:

  def apply(
      name: String,
      minimum: Int,
      parse: Int => Either[ValidationError, Int],
  ): IntNumericIdentifier =
    IntNumericIdentifier(name, s"${name.head.toLower}${name.tail}", minimum, parse)

/** The smart constructors of every opaque type in `domain`, checked as a family.
  *
  * Two questions are asked of each of them. The '''round trip''' — does a value the constructor accepts survive `from`
  * and `value` unchanged, is trimming the only normalisation, and is parsing an accepted value again a no-op? And the
  * '''security invariant''' — for arbitrary input, including deliberate traversal and header-splitting attempts, does
  * every value the constructor accepts still satisfy the promise the type's Scaladoc makes? The second is the one worth
  * having: `Owner`, `BranchName` and `ContentPath` are interpolated into request paths, and their constructors are the
  * only thing standing between a caller's string and a forged URI.
  */
final class IdentifierProps extends PropertyBase:

  private val hexText: Gen[String] =
    Gen.choose(4, 64).flatMap(length => Gen.listOfN(length, PropertyBase.hexDigit)).map(_.mkString)

  private val colourText: Gen[String] =
    Gen.oneOf(3, 6).flatMap(length => Gen.listOfN(length, PropertyBase.hexDigit)).map(_.mkString)

  private val segmentedText: Gen[String] =
    Gen.choose(1, 4).flatMap(count => Gen.listOfN(count, PropertyBase.plainSegment)).map(_.mkString("/"))

  private val hostSegment: Gen[String] =
    Gen.nonEmptyListOf(PropertyBase.segmentCharacter).map(_.mkString)

  private val compareRangeText: Gen[String] =
    for
      base <- segmentedText
      head <- segmentedText
    yield s"$base${CompareRange.Separator}$head"

  private val compareRangeCandidate: Gen[String] =
    Gen.frequency(
      2 ->
        (for
          base <- PropertyBase.hostileText
          head <- PropertyBase.hostileText
        yield s"$base${CompareRange.Separator}$head"),
      1 -> PropertyBase.hostileText,
    )

  private val headerHostileText: Gen[String] =
    Gen.frequency(
      3 -> PropertyBase.hostileText,
      1 -> Gen.oneOf(
        "\u2003",
        "\u3000",
        "\u00a0",
        "\u2007",
        "\u202f",
        " \u2003\u00a0\u2007\u202f\n",
        "codeberg4s/☃",
        "text/plain; charset=日",
        "codeberg4s/é",
      ),
      1 ->
        Gen
          .nonEmptyListOf(
            Gen.oneOf('a', 'Z', '0', ' ', '\t', '\n', '\u0000', '\u2003', '\u00a0', '\u2007', '\u202f', '☃', 'é')
          )
          .map(_.mkString),
    )

  private val base64Char: Gen[Char] =
    Gen.oneOf(
      (('A' to 'Z') ++ ('a' to 'z') ++ ('0' to '9') ++
        Vector('+', '/', '=', '-', '_', ' ', '\r', '\n', '\t', '!', '\u0000', '\u001b')).toVector
    )

  private val base64Bytes: Gen[Array[Byte]] =
    Gen.choose(1, 24).flatMap(length => Gen.listOfN(length, Gen.choose(Byte.MinValue, Byte.MaxValue))).map(_.toArray)

  private val base64Candidate: Gen[String] =
    val validPadded: Gen[String] =
      for
        bytes  <- base64Bytes
        before <- PropertyBase.padding
        after  <- PropertyBase.padding
      yield s"$before${Base64.getEncoder.encodeToString(bytes)}$after"
    val corrupted: Gen[String]   =
      for
        bytes  <- base64Bytes
        extra  <- Gen.oneOf("=", "==", "\n", "\r\n", " ", "!", "\u0000", "A")
        insert <- Gen.oneOf(0, 1, 2)
      yield
        val encoded = Base64.getEncoder.encodeToString(bytes)
        insert match
          case 0 => s"$extra$encoded"
          case 1 => s"${encoded.take(encoded.length / 2)}$extra${encoded.drop(encoded.length / 2)}"
          case _ => s"$encoded$extra"
    val edgeCases: Gen[String]   = Gen.oneOf(
      "",
      "   ",
      "YQ==",
      "YR==",
      "aGk=",
      "aGl=",
      "YQ",
      "aGk",
      "=AAA",
      "A===",
      "====",
      "AA=A",
      "AA==AAAA",
      "AAA=AAAA",
      "QUFB\r\nQUFB",
      "\u0000YWJj",
      "YWJj\u001b",
    )
    Gen.frequency(
      3 -> validPadded,
      2 -> corrupted,
      2 -> Gen.listOf(base64Char).map(_.mkString),
      1 -> edgeCases,
      1 -> PropertyBase.hostileText,
    )

  private def hasValidCompareSplit(value: String): Boolean =
    val sep                                = CompareRange.Separator
    def isValidHalf(half: String): Boolean =
      half.nonEmpty &&
      isTrimmed(half) &&
      !half.exists(_.isControl) &&
      !half.startsWith("/") &&
      !half.endsWith("/") &&
      half.split('/').forall(part => part.nonEmpty && !part.equals(".") && !part.equals(".."))
    @tailrec def loop(from: Int): Boolean  =
      val at = value.indexOf(sep, from)
      if at < 0 then false
      else if isValidHalf(value.substring(0, at)) && isValidHalf(value.substring(at + sep.length)) then true
      else loop(at + 1)
    loop(0)

  private def isCanonicalPaddedBase64(trimmed: String): Boolean =
    val aligned = (trimmed.length & 3) match
      case 0 => true
      case _ => false
    trimmed.nonEmpty &&
    aligned &&
    Try(Base64.getDecoder.decode(trimmed))
      .map(decoded => Base64.getEncoder.encodeToString(decoded).equals(trimmed))
      .getOrElse(false)

  private val emailText: Gen[String] =
    val part = Gen.nonEmptyListOf(PropertyBase.segmentCharacter).map(_.mkString)
    for
      local  <- part
      domain <- part
    yield s"$local${EmailAddress.At}$domain"

  private def isTrimmed(value: String): Boolean = value.trim.equals(value)

  private def isUriWhitespace(char: Char): Boolean =
    char.isWhitespace || Character.isSpaceChar(char)

  private def isUnicodeBlank(value: String): Boolean =
    !value.exists(c => c > ' ' && !isUriWhitespace(c))

  /** A scheme (sometimes one this client cannot speak, or none), hostile text, then sometimes a path, a query, a
    * fragment, Unicode space separators, or user information — so the base URI property reaches both its accepted and
    * its rejected branches.
    */
  private val baseUriCandidate: Gen[String] =
    for
      scheme <- Gen.oneOf("http://", "https://", "HTTP://", "ftp://", "")
      body   <- Gen.frequency(
                  4 -> PropertyBase.hostileText,
                  1 -> Gen.oneOf("\u00a0", "\u2007", "\u202f", "\u00a0:3000", "codeberg\u00a0.org", "codeberg\u202f.org"),
                )
      tail   <- Gen.oneOf("", "/api/v1", "/", "?q=1", "#f", "@h", "/api\u00a0v1", "/api\u2007v1", "/api\u202fv1")
    yield scheme + body + tail

  /** An `http` or `https` value whose authority is non-blank and does not start with a port. */
  private def hasSpeakableHost(value: String): Boolean =
    Vector("https://", "http://").find(value.startsWith).exists { scheme =>
      val authority = value.drop(scheme.length).takeWhile(char => !"/?#".contains(char))
      val stripped  = authority.dropWhile(isUriWhitespace)
      stripped.nonEmpty && !stripped.startsWith(":")
    }

  private def isHexadecimal(value: String): Boolean = value.forall(digit => "0123456789abcdef".contains(digit))

  /** Types that must occupy exactly one URI path segment: no slash and no dot segment gets through, at any cost. */
  private val singleSegment: Vector[StringIdentifier] =
    val promise: String => Boolean =
      value =>
        value.nonEmpty &&
        !value.contains('/') &&
        !value.exists(_.isControl) &&
        isTrimmed(value) &&
        !value.equals(".") &&
        !value.equals("..")
    Vector(
      StringIdentifier(
        "Owner",
        "owner",
        PropertyBase.plainSegment,
        value => promise(value) && !value.contains(':'),
        text  => Owner.from(text).map(_.value),
      ),
      StringIdentifier(
        "RepoName",
        "repoName",
        PropertyBase.plainSegment,
        promise,
        text  => RepoName.from(text).map(_.value),
      ),
      StringIdentifier(
        "Username",
        "username",
        PropertyBase.plainSegment,
        promise,
        text  => Username.from(text).map(_.value),
      ),
      StringIdentifier(
        "OrgName",
        "orgName",
        PropertyBase.plainSegment,
        promise,
        text  => OrgName.from(text).map(_.value),
      ),
      StringIdentifier(
        "AccessTokenName",
        "accessTokenName",
        PropertyBase.plainSegment,
        promise,
        text  => AccessTokenName.from(text).map(_.value),
      ),
      StringIdentifier(
        "TeamSlug",
        "teamSlug",
        PropertyBase.plainSegment,
        promise,
        text  => TeamSlug.from(text).map(_.value)
      ),
      StringIdentifier(
        "MirrorName",
        "mirrorName",
        PropertyBase.plainSegment,
        promise,
        text  => MirrorName.from(text).map(_.value)
      ),
      StringIdentifier(
        "GitHookName",
        "gitHookName",
        PropertyBase.plainSegment,
        promise,
        text  => GitHookName.from(text).map(_.value)
      ),
      StringIdentifier(
        "RepositoryFlag",
        "repositoryFlag",
        PropertyBase.plainSegment,
        promise,
        text  => RepositoryFlag.from(text).map(_.value)
      ),
      StringIdentifier(
        "SecretName",
        "secretName",
        PropertyBase.plainSegment,
        promise,
        text  => SecretName.from(text).map(_.value),
      ),
      StringIdentifier(
        "RunnerId",
        "runnerId",
        PropertyBase.plainSegment,
        promise,
        text  => RunnerId.from(text).map(_.value),
      ),
      StringIdentifier(
        "VariableName",
        "variableName",
        PropertyBase.plainSegment,
        promise,
        text  => VariableName.from(text).map(_.value)
      ),
      StringIdentifier(
        "WorkflowFileName",
        "workflowFileName",
        PropertyBase.plainSegment,
        promise,
        text  => WorkflowFileName.from(text).map(_.value)
      ),
      StringIdentifier("Topic", "topic", PropertyBase.plainSegment, promise, text => Topic.from(text).map(_.value)),
    )

  /** Types that legitimately span several segments, and therefore have to reject traversal themselves. */
  private val segmented: Vector[StringIdentifier] =
    val promise: String => Boolean = value =>
      value.nonEmpty &&
      !value.exists(_.isControl) &&
      !value.startsWith("/") &&
      !value.endsWith("/") &&
      isTrimmed(value) &&
      value.split('/').forall(part => part.nonEmpty && !part.equals(".") && !part.equals(".."))
    Vector(
      StringIdentifier(
        "BranchName",
        "branch",
        segmentedText,
        value                                                         => promise(value) && !value.contains(':'),
        text                                                          => BranchName.from(text).map(_.value),
      ),
      StringIdentifier("TagName", "tag", segmentedText, promise, text => TagName.from(text).map(_.value)),
      StringIdentifier("ContentPath", "filepath", segmentedText, promise, text => ContentPath.from(text).map(_.value)),
      StringIdentifier("RefName", "ref", segmentedText, promise, text          => RefName.from(text).map(_.value)),
      StringIdentifier("WikiPageName", "pageName", segmentedText, promise, text => WikiPageName.from(text).map(_.value)),
      StringIdentifier(
        "BranchRuleName",
        "branchRuleName",
        segmentedText,
        promise,
        text => BranchRuleName.from(text).map(_.value)
      ),
    )

  /** Types joined into a comma-separated query parameter, where a comma would silently become a second filter. */
  private val filterTokens: Vector[StringIdentifier] =
    val basePromise: String => Boolean =
      value => value.nonEmpty && !value.contains(',') && !value.exists(_.isControl) && isTrimmed(value)
    val traversalFree: String => Boolean =
      value => basePromise(value) && !PathSegment.hasTraversalSegment(value)
    Vector(
      StringIdentifier(
        "LabelName",
        "labelName",
        PropertyBase.plainSegment,
        traversalFree,
        text => LabelName.from(text).map(_.value),
      ),
      StringIdentifier(
        "MilestoneTitle",
        "milestoneTitle",
        PropertyBase.plainSegment,
        traversalFree,
        text => MilestoneTitle.from(text).map(_.value),
      ),
      StringIdentifier(
        "RunnerLabel",
        "runnerLabel",
        PropertyBase.plainSegment,
        basePromise,
        text => RunnerLabel.from(text).map(_.value),
      ),
    )

  /** Types that carry free text but still must not corrupt the request that carries them. */
  private val freeText: Vector[StringIdentifier] =
    val promise: String => Boolean =
      value => value.nonEmpty && !value.exists(_.isControl) && isTrimmed(value)
    Vector(
      StringIdentifier(
        "UserAgent",
        "userAgent",
        PropertyBase.plainSegment,
        value => promise(value) && !isUnicodeBlank(value) && !value.exists(_ > 0xFF),
        text  => UserAgent.from(text).map(_.value),
      ),
      StringIdentifier(
        "MarkdownContext",
        "markdownContext",
        PropertyBase.plainSegment,
        promise,
        text  => MarkdownContext.from(text).map(_.value),
      ),
      StringIdentifier(
        "QuotaSubject",
        "quotaSubject",
        PropertyBase.plainSegment,
        promise,
        text  => QuotaSubject.from(text).map(_.value),
      ),
      StringIdentifier(
        "TeamName",
        "teamName",
        PropertyBase.plainSegment,
        promise,
        text  => TeamName.from(text).map(_.value),
      ),
      StringIdentifier(
        "TagNamePattern",
        "tagNamePattern",
        PropertyBase.plainSegment,
        promise,
        text  => TagNamePattern.from(text).map(_.value),
      ),
      StringIdentifier(
        "OpenPgpKeyId",
        "openPgpKeyId",
        PropertyBase.plainSegment,
        promise,
        text  => OpenPgpKeyId.from(text).map(_.value),
      ),
      StringIdentifier(
        "RemoteFollowTarget",
        "remoteFollowTarget",
        PropertyBase.plainSegment,
        promise,
        text  => RemoteFollowTarget.from(text).map(_.value),
      ),
      StringIdentifier(
        "ReactionContent",
        "reaction",
        PropertyBase.plainSegment,
        promise,
        text  => ReactionContent.from(text).map(_.value),
      ),
    )

  /** Types that normalise as well as validate: case for a commit id, an optional `#` for a colour. */
  private val normalising: Vector[StringIdentifier] =
    Vector(
      StringIdentifier(
        "CommitSha",
        "commitSha",
        hexText,
        value => value.length >= 4 && value.length <= 64 && isHexadecimal(value),
        text  => CommitSha.from(text).map(_.value),
      ),
      StringIdentifier(
        "LabelColor",
        "labelColor",
        colourText,
        value => Vector(3, 6).contains(value.length) && isHexadecimal(value),
        text  => LabelColor.from(text).map(_.value),
      ),
    )

  private val structuredFreeText: Vector[StringIdentifier] =
    Vector(
      StringIdentifier(
        "TemplateName",
        "templateName",
        Gen.frequency(2 -> PropertyBase.plainSegment, 1 -> segmentedText),
        value =>
          value.nonEmpty &&
          !value.exists(_.isControl) &&
          isTrimmed(value) &&
          !PathSegment.hasTraversalSegment(value),
        text  => TemplateName.from(text).map(_.value),
      ),
      StringIdentifier(
        "EmailAddress",
        "emailAddress",
        emailText,
        value =>
          val first = value.indexOf(EmailAddress.At.toInt)
          val last  = value.lastIndexOf(EmailAddress.At.toInt)
          value.nonEmpty &&
          !value.exists(c => c.isWhitespace || Character.isSpaceChar(c)) &&
          !value.exists(_.isControl) &&
          isTrimmed(value) &&
          first > 0 &&
          last < value.length - 1 &&
          last <= first
        ,
        text  => EmailAddress.from(text).map(_.value),
        "must not contain whitespace or a control character",
      ),
      StringIdentifier(
        "CompareRange",
        "basehead",
        compareRangeText,
        value =>
          value.nonEmpty &&
          !value.exists(_.isControl) &&
          !value.startsWith("/") &&
          !value.endsWith("/") &&
          isTrimmed(value) &&
          value.split('/').forall(part => part.nonEmpty && !part.equals(".") && !part.equals("..")) &&
          hasValidCompareSplit(value),
        text  => CompareRange.from(text).map(_.value),
      ),
      StringIdentifier(
        "GpgKeyToken",
        "gpgKeyToken",
        PropertyBase.plainSegment,
        value => value.nonEmpty && !TrimmedText.hasHardControl(value) && isTrimmed(value),
        text  => GpgKeyToken.from(text).map(_.value),
      ),
    )

  private val allStringTypes: Vector[StringIdentifier] =
    singleSegment ++ segmented ++ filterTokens ++ freeText ++ structuredFreeText ++ normalising

  private val numericTypes: Vector[NumericIdentifier] = Vector(
    NumericIdentifier("IssueNumber", 1L, text          => IssueNumber.from(text).map(_.value)),
    NumericIdentifier("CommentId", 1L, text            => CommentId.from(text).map(_.value)),
    NumericIdentifier("LabelId", 1L, text              => LabelId.from(text).map(_.value)),
    NumericIdentifier("MilestoneId", 1L, text          => MilestoneId.from(text).map(_.value)),
    NumericIdentifier("AttachmentId", 1L, text         => AttachmentId.from(text).map(_.value)),
    NumericIdentifier("TrackedTimeId", 1L, text        => TrackedTimeId.from(text).map(_.value)),
    NumericIdentifier("ReleaseId", 1L, text            => ReleaseId.from(text).map(_.value)),
    NumericIdentifier("ReviewId", 1L, text             => ReviewId.from(text).map(_.value)),
    NumericIdentifier("ReviewCommentId", 1L, text      => ReviewCommentId.from(text).map(_.value)),
    NumericIdentifier("TeamId", 1L, text               => TeamId.from(text).map(_.value)),
    NumericIdentifier("TeamInviteId", 1L, text         => TeamInviteId.from(text).map(_.value)),
    NumericIdentifier("PullRequestNumber", 1L, text    => PullRequestNumber.from(text).map(_.value)),
    NumericIdentifier("NotificationThreadId", 1L, text => NotificationThreadId.from(text).map(_.value)),
    NumericIdentifier("UnreadCount", 0L, text          => UnreadCount.from(text).map(_.value)),
    NumericIdentifier("RepositoryId", 1L, text         => RepositoryId.from(text).map(_.value)),
    NumericIdentifier("RunId", 1L, text                => RunId.from(text).map(_.value)),
    NumericIdentifier("JobId", 1L, text                => JobId.from(text).map(_.value)),
    NumericIdentifier("JobStepNumber", 0L, text        => JobStepNumber.from(text).map(_.value)),
    NumericIdentifier("ArtifactId", 1L, text           => ArtifactId.from(text).map(_.value)),
    NumericIdentifier("TaskId", 1L, text               => TaskId.from(text).map(_.value)),
    NumericIdentifier("JobAttempt", 1L, text           => JobAttempt.from(text).map(_.value)),
    NumericIdentifier("TagProtectionId", 1L, text      => TagProtectionId.from(text).map(_.value)),
    NumericIdentifier(
      "ApprovalCount",
      "requiredApprovals",
      0L,
      text                                             => ApprovalCount.from(text).map(_.value),
    ),
    NumericIdentifier("DeployKeyId", 1L, text          => DeployKeyId.from(text).map(_.value)),
    NumericIdentifier("AssetId", 1L, text              => AssetId.from(text).map(_.value)),
    NumericIdentifier("TopicId", 1L, text              => TopicId.from(text).map(_.value)),
    NumericIdentifier("ActivityId", 1L, text           => ActivityId.from(text).map(_.value)),
    NumericIdentifier("HookId", 1L, text               => HookId.from(text).map(_.value)),
    NumericIdentifier("SshKeyId", 1L, text             => SshKeyId.from(text).map(_.value)),
    NumericIdentifier("GpgKeyId", 1L, text             => GpgKeyId.from(text).map(_.value)),
    NumericIdentifier("AccessTokenId", 1L, text        => AccessTokenId.from(text).map(_.value)),
    NumericIdentifier("BlockId", 1L, text              => BlockId.from(text).map(_.value)),
    NumericIdentifier(
      "OAuth2ApplicationId",
      "oauth2ApplicationId",
      1L,
      text                                             => OAuth2ApplicationId.from(text).map(_.value),
    ),
  )

  private val anyStringType: Gen[StringIdentifier] = Gen.oneOf(allStringTypes)

  /** Every string type trims, so every one must reject an edge hard control rather than trim it away. */
  private val anyTrimmingType: Gen[StringIdentifier] = anyStringType

  private val anyNumericType: Gen[NumericIdentifier] = Gen.oneOf(numericTypes)

  private val intNumericTypes: Vector[IntNumericIdentifier] = Vector(
    IntNumericIdentifier("PinPosition", 1, value => PinPosition.from(value).map(_.value)),
  )

  private val anyIntNumericType: Gen[IntNumericIdentifier] = Gen.oneOf(intNumericTypes)

  /** A type together with a value it must accept unchanged. */
  private val validValue: Gen[(StringIdentifier, String)] =
    for
      identifier <- anyStringType
      text       <- identifier.valid
    yield (identifier, text)

  /** A type, a value padded with whitespace, and the value the constructor must recover from it. */
  private val paddedValue: Gen[(StringIdentifier, String, String)] =
    for
      identifier <- anyStringType
      text       <- identifier.valid
      before     <- PropertyBase.padding
      after      <- PropertyBase.padding
    yield (identifier, s"$before$text$after", text)

  private val anyLong: Gen[Long] =
    Gen.frequency(
      3 -> Gen.choose(-4L, 4L),
      2 -> Gen.choose(Long.MinValue, Long.MaxValue),
      1 -> Gen.oneOf(0L, 1L, -1L, Long.MinValue, Long.MaxValue),
    )

  private val anyInt: Gen[Int] =
    Gen.frequency(
      3 -> Gen.choose(-4, 4),
      2 -> Gen.choose(Int.MinValue, Int.MaxValue),
      1 -> Gen.oneOf(0, 1, -1, Int.MinValue, Int.MaxValue),
    )

  property("a value the constructor accepts survives from and value unchanged".tag(Property)):
    forAll(validValue) {
      case (identifier, text) =>
        (identifier.parse(text) ?= Right(text)).label(identifier.name)
    }

  property("surrounding whitespace is trimmed and nothing else is rewritten".tag(Property)):
    forAll(paddedValue) {
      case (identifier, padded, expected) =>
        (identifier.parse(padded) ?= Right(expected)).label(s"${identifier.name} from '$padded'")
    }

  property("parsing an accepted value a second time is a no-op".tag(Property)):
    forAll(anyStringType, PropertyBase.hostileText) { (identifier, raw) =>
      val once = identifier.parse(raw)
      (once.flatMap(identifier.parse) ?= once).label(s"${identifier.name} from '$raw'")
    }

  property("a blank value is rejected, and blamed on the type's own field".tag(Property)):
    forAll(anyStringType, PropertyBase.blank) { (identifier, text) =>
      identifier.parse(text) match
        case Left(error)  => (error.field ?= identifier.field).label(identifier.name)
        case Right(value) => Prop.falsified.label(s"${identifier.name} accepted the blank value '$value'")
    }

  property("a hard control at either end is rejected, not trimmed away".tag(Property)):
    forAll(anyTrimmingType, PropertyBase.hardControl, Gen.oneOf(true, false)) { (identifier, control, prepend) =>
      forAll(identifier.valid) { text =>
        val raw = if prepend then s"$control$text" else s"$text$control"
        identifier.parse(raw) match
          case Left(error) =>
            ((error.field ?= identifier.field) && (error.message ?= identifier.controlMessage))
              .label(identifier.name)
          case Right(v)    => Prop.falsified.label(s"${identifier.name} trimmed a hard control into '$v'")
      }
    }

  property("no input, however hostile, produces a value that breaks the type's promise".tag(Property)):
    forAll(anyStringType, PropertyBase.hostileText) { (identifier, raw) =>
      identifier.parse(raw) match
        case Left(_)         => Prop.passed
        case Right(accepted) =>
          Prop
            .propBoolean(identifier.invariant(accepted))
            .label(s"${identifier.name} turned '$raw' into '$accepted'")
    }

  property("a rejection never echoes the value it rejected".tag(Property)):
    forAll(anyStringType, PropertyBase.marker, PropertyBase.hostileText) { (identifier, mark, raw) =>
      identifier.parse(s"$mark$raw$mark") match
        case Right(_)    => Prop.passed
        case Left(error) =>
          Prop
            .propBoolean(!error.message.contains(mark))
            .label(s"${identifier.name} said: ${error.message}")
    }

  property("a numeric identifier is accepted exactly when it reaches its minimum".tag(Property)):
    forAll(anyNumericType, anyLong) { (identifier, value) =>
      (identifier.parse(value).isRight ?= (value >= identifier.minimum))
        .label(s"${identifier.name} given $value")
    }

  property("an accepted numeric identifier keeps its value exactly".tag(Property)):
    forAll(anyNumericType, Gen.choose(1L, Long.MaxValue)) { (identifier, value) =>
      (identifier.parse(value) ?= Right(value)).label(identifier.name)
    }

  property("a rejected numeric identifier is blamed on its own field".tag(Property)):
    forAll(anyNumericType, Gen.choose(Long.MinValue, 0L)) { (identifier, value) =>
      identifier.parse(value) match
        case Left(error) => (error.field ?= identifier.field).label(s"${identifier.name} given $value")
        case Right(_)    =>
          Prop
            .propBoolean(value >= identifier.minimum)
            .label(s"${identifier.name} accepted $value below its minimum ${identifier.minimum}")
    }

  property("an Int numeric identifier is accepted exactly when it reaches its minimum".tag(Property)):
    forAll(anyIntNumericType, anyInt) { (identifier, value) =>
      (identifier.parse(value).isRight ?= (value >= identifier.minimum))
        .label(s"${identifier.name} given $value")
    }

  property("an accepted Int numeric identifier keeps its value exactly".tag(Property)):
    forAll(anyIntNumericType, Gen.choose(1, Int.MaxValue)) { (identifier, value) =>
      (identifier.parse(value) ?= Right(value)).label(identifier.name)
    }

  property("a rejected Int numeric identifier is blamed on its own field".tag(Property)):
    forAll(anyIntNumericType, Gen.choose(Int.MinValue, 0)) { (identifier, value) =>
      identifier.parse(value) match
        case Left(error) => (error.field ?= identifier.field).label(s"${identifier.name} given $value")
        case Right(_)    =>
          Prop
            .propBoolean(value >= identifier.minimum)
            .label(s"${identifier.name} accepted $value below its minimum ${identifier.minimum}")
    }

  property("a commit id is case-insensitive and normalises to lowercase".tag(Property)):
    forAll(hexText) { hex =>
      val upper = hex.toUpperCase(Locale.ROOT)
      (CommitSha.from(upper).map(_.value) ?= Right(hex)) && (CommitSha.from(upper) ?= CommitSha.from(hex))
    }

  property("a label colour is the same value whether or not the caller writes the '#'".tag(Property)):
    forAll(colourText) { digits =>
      (LabelColor.from(s"#$digits") ?= LabelColor.from(digits)) &&
      (LabelColor.from(digits).map(_.hashed) ?= Right(s"#$digits"))
    }

  property("a base URI keeps its scheme and loses every trailing slash".tag(Property)):
    forAll(hostSegment, Gen.oneOf("http://", "https://"), Gen.choose(0, 4)) { (host, scheme, slashes) =>
      val expected = s"$scheme$host"
      (BaseUri.from(expected + "/".repeat(slashes)).map(_.value) ?= Right(expected))
        .label(s"$expected with $slashes trailing slashes")
    }

  property("no input produces a base URI this client cannot speak".tag(Property)):
    forAll(baseUriCandidate) { raw =>
      val result = BaseUri.from(raw)
      Prop.classify(result.isRight, "accepted"):
        result match
          case Left(_)         => Prop.passed
          case Right(accepted) =>
            val value = accepted.value
            Prop
              .propBoolean(
                hasSpeakableHost(value) &&
                !value.endsWith("/") &&
                !value.exists(_.isControl) &&
                !value.exists(isUriWhitespace) &&
                isTrimmed(value) &&
                !BaseUri.carriesUserInfo(value) &&
                !value.contains('?') &&
                !value.contains('#')
              )
              .label(s"BaseUri turned '$raw' into '$value'")
    }

  property("header smart constructors accept exactly non-blank Latin-1 text free of control characters".tag(Property)):
    forAll(headerHostileText) { raw =>
      val trimmed  = raw.trim
      val accepted =
        !TrimmedText.hasHardControl(raw) &&
        !isUnicodeBlank(trimmed) &&
        !trimmed.exists(_.isControl) &&
        !trimmed.exists(_ > 0xFF)
      val ua       = UserAgent.from(raw)
      val ct       = ContentType.from("mediaType", raw)
      (ua.isRight ?= accepted).label(s"UserAgent from '$raw'") &&
      (ct.isRight ?= accepted).label(s"ContentType from '$raw'") &&
      ua.fold(_ => Prop.passed, _.value ?= trimmed) &&
      ct.fold(_ => Prop.passed, _ ?= trimmed)
    }

  property("CompareRange.between round-trips through CompareRange.from and segments".tag(Property)):
    val refWithOptionalDots = Gen.frequency(3 -> segmentedText, 1 -> segmentedText.map(s => s"$s...x"))
    forAll(refWithOptionalDots, refWithOptionalDots) { (baseText, headText) =>
      val built =
        for
          base <- RefName.from(baseText)
          head <- RefName.from(headText)
        yield CompareRange.between(base, head)
      built match
        case Left(error)  => Prop.falsified.label(s"unexpected RefName failure: ${error.message}")
        case Right(range) =>
          (CompareRange.from(range.value) ?= Right(range)) &&
          (range.value ?= s"$baseText${CompareRange.Separator}$headText") &&
          (range.segments ?= range.value.split('/').toList)
    }

  property("no hostile range input produces a CompareRange without traversal-free segments and a valid '...' split".tag(
    Property
  )):
    forAll(compareRangeCandidate) { raw =>
      val result = CompareRange.from(raw)
      Prop.classify(result.isRight, "accepted"):
        result match
          case Left(_)         => Prop.passed
          case Right(accepted) =>
            val value = accepted.value
            Prop
              .propBoolean(
                value.nonEmpty &&
                !value.exists(_.isControl) &&
                !value.startsWith("/") &&
                !value.endsWith("/") &&
                isTrimmed(value) &&
                value.split('/').forall(part => part.nonEmpty && !part.equals(".") && !part.equals("..")) &&
                hasValidCompareSplit(value)
              )
              .label(s"CompareRange turned '$raw' into '$value'")
    }

  property("GpgKeyToken accepts exactly trimmed non-blank input without hard controls".tag(Property)):
    forAll(PropertyBase.hostileText) { raw =>
      val trimmed  = raw.trim
      val accepted = !TrimmedText.hasHardControl(raw) && trimmed.nonEmpty
      val parsed   = GpgKeyToken.from(raw)
      (parsed.isRight ?= accepted).label(s"from '$raw'") &&
      parsed.fold(_ => Prop.passed, _.value ?= trimmed)
    }

  property("ArmoredSignature accepts every non-empty string verbatim and rejects only the empty string".tag(Property)):
    forAll(PropertyBase.hostileText) { raw =>
      val parsed = ArmoredSignature.from(raw)
      if raw.isEmpty then parsed ?= Left(ValidationError("armoredSignature", "must not be empty"))
      else parsed.map(_.value) ?= Right(raw)
    }

  property("PullRequestHead renders branch and cross-repository heads unambiguously without colons in components".tag(
    Property
  )):
    forAll(PropertyBase.plainSegment, segmentedText) { (ownerText, branchText) =>
      val built =
        for
          owner  <- Owner.from(ownerText)
          branch <- BranchName.from(branchText)
        yield (owner, branch)
      built match
        case Left(error)            => Prop.falsified.label(s"unexpected fixture failure: ${error.message}")
        case Right((owner, branch)) =>
          val sameRepo = PullRequestHead.branch(branch)
          val forkHead = PullRequestHead.crossRepository(owner, branch)
          val colonIdx = forkHead.value.indexOf(':')
          val lastIdx  = forkHead.value.lastIndexOf(':')
          (sameRepo.value ?= branch.value) &&
          Prop.propBoolean(!sameRepo.value.contains(':')).label(s"same-repo head had colon: ${sameRepo.value}") &&
          Prop.propBoolean(!sameRepo.value.exists(_.isControl)).label("same-repo head had control char") &&
          (forkHead.value ?= s"${owner.value}:${branch.value}") &&
          (colonIdx ?= lastIdx) &&
          (forkHead.value.substring(0, colonIdx) ?= owner.value) &&
          (forkHead.value.substring(colonIdx + 1) ?= branch.value) &&
          Prop.propBoolean(!forkHead.value.exists(_.isControl)).label("fork head had control char")
    }

  property("AvatarImage.ofBase64 agrees with canonical padded java.util.Base64 decoding, trimming, and hard-control rules"
    .tag(Property)):
    forAll(base64Candidate) { raw =>
      val trimmed  = raw.trim
      val expected = !TrimmedText.hasHardControl(raw) && isCanonicalPaddedBase64(trimmed)
      val result   = AvatarImage.ofBase64(raw)
      Prop.classify(result.isRight, "accepted"):
        (result.isRight ?= expected).label(s"AvatarImage.ofBase64('$raw')") &&
        result.fold(
          error => error.field ?= "avatarImage",
          image => image.base64 ?= trimmed,
        )
    }

  property("AvatarImage.ofBase64 trims surrounding padding, rejects edge hard controls, and never echoes rejected input"
    .tag(Property)):
    forAll(base64Bytes, PropertyBase.padding, PropertyBase.padding, PropertyBase.hardControl, PropertyBase.marker) {
      (bytes, before, after, control, mark) =>
        val encoded = Base64.getEncoder.encodeToString(bytes)
        val trimmed = AvatarImage.ofBase64(s"$before$encoded$after").map(_.base64)
        val leading = AvatarImage.ofBase64(s"$control$encoded")
        val echoed  = AvatarImage.ofBase64(s"$mark!$mark")
        (trimmed ?= Right(encoded)) &&
        (leading ?= Left(ValidationError("avatarImage", "must not contain a control character"))) &&
        echoed.fold(
          error => Prop.propBoolean(!error.message.contains(mark)).label(s"echoed marker: ${error.message}"),
          _     => Prop.falsified.label("expected non-base64 marker input to be rejected"),
        )
    }

  test("the base URI candidate shape includes values BaseUri accepts".tag(Property)):
    assert(BaseUri.from("https://" + "forge-example").isRight, "the property above must reach its accepted branch")
