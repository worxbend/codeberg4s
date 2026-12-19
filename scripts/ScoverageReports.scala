// scripts/ScoverageReports.scala — report loading shared by coverage-gate.sc and crap.sc.
// Pulled in with `//> using file`; the including script declares the scala-xml dependency.

import scala.util.Using
import scala.xml.{Elem, XML}

import java.nio.file.{Files, Path, Paths}

/** Locates and loads the scoverage XML report Mill writes for a module.
  *
  * Selectors are Mill module selectors ("modules.domain") or bare leaf names ("domain"). Set SCOVERAGE_OUT to point at
  * a different Mill output root (default "out").
  */
object ScoverageReports:

  /** The modules verify.sh measures; used when a script gets no arguments. */
  val DefaultSelectors: Seq[String] =
    Seq("modules.domain", "modules.core", "modules.codec", "modules.transport", "modules.client")

  val OutRoot: Path = Paths.get(sys.env.getOrElse("SCOVERAGE_OUT", "out"))

  /** "modules.domain" -> "domain"; "domain" -> "domain". */
  def leafOf(selector: String): String =
    selector.split('.').filter(_.nonEmpty).lastOption.getOrElse(selector)

  /** "domain" -> "modules.domain"; "modules.domain" -> "modules.domain". */
  def normalizeSelector(selector: String): String =
    if selector.contains('.') then selector else s"modules.$selector"

  /** "modules.domain" -> out/modules/domain/scoverage/xmlReport.dest/scoverage.xml */
  def reportPath(selector: String): Path =
    normalizeSelector(selector)
      .split('.')
      .filter(_.nonEmpty)
      .foldLeft(OutRoot)(_.resolve(_))
      .resolve("scoverage")
      .resolve("xmlReport.dest")
      .resolve("scoverage.xml")

  /** The report's root element, or a message saying the report is missing or unparseable. */
  def load(selector: String): Either[String, Elem] =
    val normalized = normalizeSelector(selector)
    val path       = reportPath(normalized)
    if !Files.isRegularFile(path) then
      Left(
        s"no scoverage report at $path\n" +
          s"    run: ./mill $normalized.scoverage.xmlReport  (after the test run that produced the measurements)"
      )
    else
      Using(Files.newInputStream(path))(XML.load).toEither.left
        .map(t => s"could not parse $path: ${t.getMessage}")
