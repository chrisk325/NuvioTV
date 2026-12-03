package com.nuvio.shared.usenet

/**
 * The custom formatter of built-in Usenet results: a name and a description template, written in
 * the same {field::op["then"||"else"]} syntax as Android's cloud formatter. A blank template keeps
 * the built-in text for that line.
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

    /** The fields as the editor's hint lists them: {stream.title}, {stream.filename}, … */
    val fieldsHint: String get() = FIELDS.joinToString(", ") { "{$it}" }

    private val engine = StreamTemplateEngine()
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

    /** The example template for the name, or for the description. */
    fun example(name: Boolean): String = if (name) NAME_TEMPLATE else DESCRIPTION_TEMPLATE

    /** [template] rendered for a sample release, for the editor's preview; empty when it renders to nothing. */
    fun preview(name: Boolean, template: String): String {
        val sample = mapOf<String, Any?>(
            "stream.title" to "Movie.2024.2160p.AMZN.WEB-DL.DDP5.1.Atmos.DV.HDR.H.265-GRP",
            "stream.filename" to "Movie.2024.2160p.AMZN.WEB-DL.DDP5.1.Atmos.DV.HDR.H.265-GRP",
            "stream.resolution" to "4K", "stream.quality" to "WEB-DL", "stream.service" to "Prime",
            "stream.network" to "Prime", "stream.visual" to "DV HDR", "stream.visualTags" to listOf("DV", "HDR"),
            "stream.encode" to "HEVC", "stream.tier" to null, "stream.audio" to "DD+ 5.1 Atmos",
            "stream.audioTags" to listOf("DD+ 5.1 Atmos"), "stream.languages" to listOf("EN", "DE"),
            "stream.size" to TemplateBytes(14_500_000_000), "stream.packSize" to null, "stream.sizeLabel" to "13.50 GB",
            "stream.bitrate" to "16 Mbps", "stream.age" to "3d", "stream.ageDays" to 3L, "stream.indexer" to "NZBgeek",
            "stream.releaseGroup" to "GRP", "stream.seasonPack" to false, "stream.available" to true,
            "stream.unavailable" to false, "stream.type" to "Usenet", "service.name" to "Usenet",
            "service.shortName" to "NZB", "addon.name" to "Built-in Usenet",
            "default.name" to "4K Prime WEB-DL • DV HDR • HEVC",
            "default.description" to "Movie.2024.2160p.AMZN.WEB-DL.DDP5.1.Atmos.DV.HDR.H.265-GRP\nDD+ 5.1 Atmos • EN+DE • 13.50 GB • 3d • NZBgeek",
        )
        return (if (name) name(template, sample) else description(template, sample)).orEmpty()
    }

    /** The template's first line, shortened, for a settings row; "Built-in" when it is blank. */
    fun label(template: String): String {
        val line = template.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return "Built-in"
        return if (line.length > 40) line.take(37) + "…" else line
    }
}
