package com.nuvio.tv.core.usenet

import com.nuvio.tv.core.debrid.DebridStreamTemplateEngine

/**
 * The custom formatter of built-in Usenet results: a name and a description template, written in
 * the same {field::op["then"||"else"]} syntax as the cloud formatter. A blank template keeps the
 * built-in text for that line.
 */
object UsenetStreamFormat {
    /** A starting point for the name: the video, as the built-in name shows it. */
    const val NAME_TEMPLATE =
        "{stream.resolution::exists[\"{stream.resolution} \"||\"\"]}{stream.service::exists[\"{stream.service} \"||\"\"]}" +
            "{stream.quality::exists[\"{stream.quality} \"||\"\"]}{stream.visual::exists[\"{stream.visual} \"||\"\"]}" +
            "{stream.encode::exists[\"{stream.encode} \"||\"\"]}{stream.tier::exists[\"{stream.tier}\"||\"\"]}"

    /** A starting point for the description: release name, then audio and languages, then the listing. */
    const val DESCRIPTION_TEMPLATE =
        "{stream.filename}\n" +
            "{stream.audio::exists[\"{stream.audio} \"||\"\"]}{stream.languages::exists[\"{stream.languages::join(' | ')}\"||\"\"]}\n" +
            "{stream.size::>0[\"{stream.size::bytes} \"||\"\"]}{stream.bitrate::exists[\"| {stream.bitrate} \"||\"\"]}" +
            "{stream.age::exists[\"| {stream.age} \"||\"\"]}{stream.indexer::exists[\"| {stream.indexer}\"||\"\"]}"

    /** The fields a template can name, for the editor's hint. */
    val FIELDS = listOf(
        "stream.title", "stream.filename", "stream.resolution", "stream.quality", "stream.service", "stream.visual",
        "stream.visualTags", "stream.encode", "stream.tier", "stream.audio", "stream.languages", "stream.size",
        "stream.sizeLabel", "stream.bitrate", "stream.age", "stream.ageDays", "stream.indexer", "stream.releaseGroup",
        "stream.seasonPack", "stream.available", "stream.unavailable", "default.name", "default.description",
        "addon.name",
    )

    private val engine = DebridStreamTemplateEngine()
    private val whitespace = Regex("[ \\t]+")

    /** [template] rendered on one line; null when it is blank or renders to nothing. */
    fun name(template: String, values: Map<String, Any?>): String? {
        if (template.isBlank()) return null
        return engine.render(template, values)
            .lineSequence()
            .joinToString(" ") { it.trim() }
            .replace(whitespace, " ")
            .trim()
            .ifEmpty { null }
    }

    /** [template] rendered without blank lines; null when it is blank or renders to nothing. */
    fun description(template: String, values: Map<String, Any?>): String? {
        if (template.isBlank()) return null
        return engine.render(template, values)
            .lineSequence()
            .map { it.replace(whitespace, " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .ifEmpty { null }
    }
}
