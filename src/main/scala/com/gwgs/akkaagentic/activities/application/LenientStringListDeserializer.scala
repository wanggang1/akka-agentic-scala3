package com.gwgs.akkaagentic.activities.application

import scala.jdk.CollectionConverters.*

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.{DeserializationContext, JsonDeserializer, JsonNode}
import org.slf4j.LoggerFactory

/** Crash-floor for the `consultedSpecialists` completion field.
  *
  * Small local models (qwen3:8b) occasionally emit a JSON *schema* fragment, e.g.
  * `{"items":{"type":"string"},"type":"array"}`, in place of a value for a `complete_task` field.
  * A strict `List<String>` binding throws `MismatchedInputException` on that, which — because the
  * result is deserialized at READ time — makes an already-COMPLETED task permanently unreadable.
  *
  * This deserializer makes a well-formed string array bind normally and degrades anything else to an
  * empty list instead of throwing. The real mitigation is the coordinator's instruction example plus
  * a low temperature (see [[ActivityCoordinator]] / `application.conf`), which brought the schema-echo
  * rate to 0 of 17 live runs; this stays as defense in depth for the rare miss. Non-array shapes are
  * logged at DEBUG so the residual rate can be observed without noise.
  */
class LenientStringListDeserializer extends JsonDeserializer[java.util.List[String]]:
  import LenientStringListDeserializer.log

  override def deserialize(p: JsonParser, ctxt: DeserializationContext): java.util.List[String] =
    val node: JsonNode = p.getCodec.readTree(p)
    val salvaged: List[String] =
      if node.isArray then node.elements().asScala.filter(_.isTextual).map(_.asText).toList
      else
        log.debug(s"[consultedSpecialists] non-array completion degraded to empty: type=${node.getNodeType} value=$node")
        List.empty
    salvaged.asJava

  /** An explicit JSON `null` goes through here, not `deserialize` — degrade it to empty too. */
  override def getNullValue(ctxt: DeserializationContext): java.util.List[String] =
    java.util.Collections.emptyList()

object LenientStringListDeserializer:
  private val log = LoggerFactory.getLogger(classOf[LenientStringListDeserializer])
