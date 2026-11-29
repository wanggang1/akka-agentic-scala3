package com.gwgs.akkaagentic.activities.application

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Regression guard for the cap-7 live failure: qwen3:8b sometimes emits a JSON *schema* fragment in
  * place of a value for `consultedSpecialists`, which made the strict `List<String>` binding throw at
  * read time and poisoned the completed task. The integration tests never caught it because they feed
  * a hand-built [[ActivitySuggestion]] (already a real `List`), so real-model JSON -> record was never
  * exercised.
  *
  * A plain `ObjectMapper` (no Scala module) mirrors the SDK's internal component mapper that
  * deserializes the stored completion, so it honors the same `@JsonCreator`/`@JsonProperty` and
  * `@JsonDeserialize` annotations.
  */
class ActivitySuggestionDeserializationTest:

  private val mapper = new ObjectMapper()

  @Test
  def arrayShapeBindsToList(): Unit =
    val json =
      """{"suggestion":"Walk the Esplanade","weatherConsidered":"clear 20C",
        |"consultedSpecialists":["weather-specialist","activity-specialist"]}""".stripMargin
    val s = mapper.readValue(json, classOf[ActivitySuggestion])
    assertThat(s.suggestion).isEqualTo("Walk the Esplanade")
    assertThat(s.consultedSpecialists).containsExactly("weather-specialist", "activity-specialist")

  @Test
  def schemaEchoObjectDegradesToEmptyInsteadOfThrowing(): Unit =
    // Exact shape captured from live qwen3:8b: the field's JSON schema, not a value.
    val json =
      """{"suggestion":"Walk the Esplanade","weatherConsidered":"clear 20C",
        |"consultedSpecialists":{"items":{"description":"","type":"string"},"type":"array"}}""".stripMargin
    val s = mapper.readValue(json, classOf[ActivitySuggestion])
    assertThat(s.suggestion).isEqualTo("Walk the Esplanade")
    assertThat(s.consultedSpecialists).isEmpty()

  @Test
  def missingFieldBindsToEmpty(): Unit =
    val json = """{"suggestion":"x","weatherConsidered":"y","consultedSpecialists":null}"""
    val s = mapper.readValue(json, classOf[ActivitySuggestion])
    assertThat(s.consultedSpecialists).isEmpty()
