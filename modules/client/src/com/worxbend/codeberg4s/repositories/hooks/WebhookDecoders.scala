package com.worxbend.codeberg4s.repositories.hooks

import com.worxbend.codeberg4s.client.WireDecode
import com.worxbend.codeberg4s.codec.Json
import com.worxbend.codeberg4s.core.Decode
import com.worxbend.codeberg4s.repositories.hooks.wire.WebhookDto

/** The two decoders for Forgejo's one `Hook` payload, shared by the repository, organisation and account hook routes.
  *
  * Both are marked [[com.worxbend.codeberg4s.core.Decode.sensitive]]: the `Hook` payload carries
  * `authorization_header`, a bearer credential replayed on every delivery, so a body that does not decode must not be
  * quoted into [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]] or handed to a telemetry sink. Holding them in
  * one place keeps that decision true on every surface at once, rather than in copies that could be changed one at a
  * time.
  */
private[codeberg4s] object WebhookDecoders:

  /** One webhook object. */
  val webhook: Decode[Webhook] =
    Decode.sensitive(WireDecode.single(Json.decoder[WebhookDto])(_.toDomain))

  /** A bare array of webhook objects, as every hook listing returns it. */
  val webhooks: Decode[Vector[Webhook]] =
    Decode.sensitive(WireDecode.vector(Json.decoder[Vector[WebhookDto]]))
