package com.gwgs.akkaagentic.activities.application

import scala.jdk.CollectionConverters.*

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.{DeserializationContext, JsonDeserializer, JsonNode}
import org.slf4j.LoggerFactory

/** CAPTURE PASS (not the final fix): qwen3:8b sometimes emits `consultedSpecialists` as a JSON
  * object instead of a `["name", ...]` array, which blows up strict `List<String>` deserialization
  * at read time. This logs the raw node so we can see the exact shapes the model produces, and never
  * throws — a well-formed array deserializes normally, anything else degrades to empty (for now).
  */
class LenientStringListDeserializer extends JsonDeserializer[java.util.List[String]]:
  import LenientStringListDeserializer.log

  override def deserialize(p: JsonParser, ctxt: DeserializationContext): java.util.List[String] =
    val node: JsonNode = p.getCodec.readTree(p)
    log.warn(s"[consultedSpecialists] raw node type=${node.getNodeType} value=$node")
    val salvaged: List[String] =
      if node.isArray then node.elements().asScala.filter(_.isTextual).map(_.asText).toList
      else List.empty // capture phase: see the shape in the log before deciding how to salvage
    salvaged.asJava

object LenientStringListDeserializer:
  private val log = LoggerFactory.getLogger(classOf[LenientStringListDeserializer])
