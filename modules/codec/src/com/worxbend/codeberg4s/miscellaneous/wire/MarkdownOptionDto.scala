package com.worxbend.codeberg4s.miscellaneous.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.miscellaneous.MarkdownRenderRequest
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** Forgejo's `MarkdownOption` model — the '''request''' body of `POST /markdown`.
  *
  * A request body, written rather than read, so two of the [[com.worxbend.codeberg4s.codec.WireConventions]] rules read
  * backwards here: there is no `Reader` and no `toDomain`, and instead a [[MarkdownOptionDto.fromDomain]] that narrows
  * a domain request into the wire shape and a [[toJson]] that renders it. Rule 4 still holds — each wire name is
  * spelled exactly once, in [[MarkdownOptionDto.fields]].
  *
  * '''The field names are capitalised, and that is not a typo.''' `MarkdownOption` is one of the few Forgejo structs
  * whose Go fields carry no JSON tag, so the marshaller uses the Go field names verbatim: `Text`, `Mode`, `Context`,
  * `Wiki`. The pinned spec declares them that way too. Go's unmarshaller happens to match field names
  * case-insensitively, so a lowercase body would also be accepted today — this sends what the spec documents rather
  * than what the implementation currently tolerates.
  *
  * @param text
  *   the markdown source
  * @param mode
  *   the lowercase mode token, from [[com.worxbend.codeberg4s.miscellaneous.MarkdownMode.wireName]]
  * @param context
  *   the repository references resolve against, omitted from the body entirely when absent
  * @param wiki
  *   whether the document is a wiki page
  */
final case class MarkdownOptionDto(
    text: String,
    mode: String,
    context: Option[String],
    wiki: Boolean,
):

  /** Renders the body Forgejo expects, with `Context` present only when there is one.
    *
    * Cannot fail: every field is already a plain JSON value, and the JSON parser escapes the strings.
    */
  def toJson: String =
    Json.render(JsonValue.Obj(MarkdownOptionDto.fields(text, mode, wiki, context)))

object MarkdownOptionDto:

  /** Narrows a domain request into the wire shape, collapsing both enums into what Forgejo reads. */
  def fromDomain(request: MarkdownRenderRequest): MarkdownOptionDto =
    MarkdownOptionDto(
      text    = request.text,
      mode    = request.mode.wireName,
      context = request.context.map(_.value),
      wiki    = request.page.isWiki,
    )

  /** Appends the four keys `MarkdownOption` and `MarkupOption` share (`Text`, `Mode`, `Wiki`, then `Context` only when
    * present) to `builder` in wire order so callers allocate a single `Vector`.
    */
  private[codeberg4s] def appendFields(
      builder: VectorBuilder[(String, JsonValue)],
      text: String,
      mode: String,
      wiki: Boolean,
      context: Option[String],
  ): Unit =
    builder.addOne("Text" -> JsonValue.Str(text)).discard
    builder.addOne("Mode" -> JsonValue.Str(mode)).discard
    builder.addOne("Wiki" -> WireValues.bool(wiki)).discard
    WireValues.appendStr(builder, "Context", context)

  /** The four keys `MarkdownOption` and `MarkupOption` share, in wire order: `Text`, `Mode`, `Wiki`, then `Context`
    * only when there is one. The one place those spellings are written; [[MarkupOptionDto]] appends its two paths via
    * [[appendFields]].
    */
  private[codeberg4s] def fields(
      text: String,
      mode: String,
      wiki: Boolean,
      context: Option[String],
  ): Vector[(String, JsonValue)] =
    val builder = VectorBuilder[(String, JsonValue)]()
    appendFields(builder, text, mode, wiki, context)
    builder.result()
