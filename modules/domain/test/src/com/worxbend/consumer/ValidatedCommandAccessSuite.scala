package com.worxbend.consumer

import com.worxbend.codeberg4s.issues.{CreateComment, CreateIssue}
import com.worxbend.codeberg4s.repositories.FileContent
import com.worxbend.codeberg4s.repositories.access.CreateDeployKey
import com.worxbend.codeberg4s.repositories.hooks.{CreateWikiPage, EditWikiPage, WikiContent, WikiPageName}

import munit.FunSuite

/** Pins, from outside `codeberg4s`, that the validated commands can only be built through their smart constructors.
  *
  * Their own suites live inside the `private[codeberg4s]` qualifier, so they would keep compiling if the modifier were
  * dropped from a constructor. This suite sits where a caller does, and checks both doors: the constructor and `copy`.
  */
final class ValidatedCommandAccessSuite extends FunSuite:

  /** What Scala 3 prints when the restricted `apply` is the only one in scope. */
  private val ApplyDenied = "does not take parameters"

  /** What Scala 3 prints for a restricted `copy`. */
  private val CopyDenied = "cannot be accessed"

  /** Content every wiki smart constructor rejects, so it may only reach a command through a bypass. */
  private val opaque: FileContent = FileContent.Opaque(None, "")

  private def assertApplyDenied(errors: String)(using munit.Location): Unit =
    assert(errors.contains(ApplyDenied), errors)

  private def assertCopyDenied(errors: String)(using munit.Location): Unit =
    assert(errors.contains(CopyDenied), errors)

  test("a caller cannot build or copy CreateIssue around CreateIssue.of"):
    assertApplyDenied(compileErrors("""CreateIssue("", None, Vector.empty, Vector.empty, None, None, None, false)"""))
    CreateIssue.of("the build is red") match
      case Right(valid) =>
        assertEquals(valid.title, "the build is red")
        assertCopyDenied(compileErrors("""valid.copy(title = "")"""))
      case other        => fail(s"CreateIssue.of did not build a command: $other")

  test("a caller cannot build or copy CreateComment around CreateComment.of"):
    assertApplyDenied(compileErrors("""CreateComment("")"""))
    CreateComment.of("looks good") match
      case Right(valid) =>
        assertEquals(valid.body, "looks good")
        assertCopyDenied(compileErrors("""valid.copy(body = "")"""))
      case other        => fail(s"CreateComment.of did not build a command: $other")

  test("a caller cannot build or copy CreateDeployKey around CreateDeployKey.of"):
    assertApplyDenied(compileErrors("""CreateDeployKey("", "", false)"""))
    CreateDeployKey.of("ci runner", "ssh-ed25519 AAAA deploy@ci") match
      case Right(valid) =>
        assertEquals(valid.title, "ci runner")
        assertCopyDenied(compileErrors("""valid.copy(title = "")"""))
        assertCopyDenied(compileErrors("""valid.copy(key = "")"""))
      case other        => fail(s"CreateDeployKey.of did not build a command: $other")

  test("a caller cannot build or copy CreateWikiPage around its smart constructors"):
    assert(CreateWikiPage.of(WikiPageName("Home"), opaque).isLeft)
    assertApplyDenied(
      compileErrors("""CreateWikiPage(WikiPageName("Home"), opaque, None)"""),
    )
    CreateWikiPage.of(WikiPageName("Home"), WikiContent.ofText("# Home")) match
      case Right(valid) =>
        assertEquals(valid.content, WikiContent.ofText("# Home"))
        assertCopyDenied(compileErrors("""valid.copy(content = opaque)"""))
      case other        => fail(s"CreateWikiPage.of did not build a command: $other")

  test("a caller cannot build or copy EditWikiPage around its smart constructors"):
    assert(EditWikiPage.of(opaque).isLeft)
    assertApplyDenied(compileErrors("""EditWikiPage(None, opaque, None)"""))
    EditWikiPage.of(WikiContent.ofText("# Home")) match
      case Right(valid) =>
        assertEquals(valid.content, WikiContent.ofText("# Home"))
        assertCopyDenied(compileErrors("""valid.copy(content = opaque)"""))
      case other        => fail(s"EditWikiPage.of did not build a command: $other")
