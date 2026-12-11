package com.nuvio.tv.core.aiometadata

/** A streaming service AIOMetadata builds TMDB watch-provider catalogs for. */
data class AioStreamingService(
    val id: String,
    val name: String,
    /** TMDB watch provider id. */
    val providerId: Int,
    /** Watch region the catalog asks TMDB about; blank means the user's region. */
    val country: String,
)

/** AIOMetadata's catalog-types.json streaming table. */
object AioStreamingServices {
    val all: List<AioStreamingService> = listOf(
        AioStreamingService("nfx", "Netflix", 8, "GB"),
        AioStreamingService("nfk", "Netflix Kids", 175, "US"),
        AioStreamingService("hbm", "HBO Max", 1899, "NL"),
        AioStreamingService("dnp", "Disney+", 337, "GB"),
        AioStreamingService("amp", "Prime Video", 9, "US"),
        AioStreamingService("atp", "Apple TV+", 350, "GB"),
        AioStreamingService("pmp", "Paramount+", 2303, "US"),
        AioStreamingService("pcp", "Peacock Premium", 386, "US"),
        AioStreamingService("hlu", "Hulu", 15, "US"),
        AioStreamingService("cts", "Curiosity Stream", 190, "US"),
        AioStreamingService("mgl", "MagellanTV", 551, "US"),
        AioStreamingService("cru", "Crunchyroll", 283, "US"),
        AioStreamingService("hay", "Hayu", 223, "GB"),
        AioStreamingService("clv", "Clarovideo", 167, "BR"),
        AioStreamingService("gop", "Globoplay", 307, "BR"),
        AioStreamingService("hst", "JioHotstar", 2336, "IN"),
        AioStreamingService("slv", "Sony Liv", 237, "IN"),
        AioStreamingService("zee", "Zee5", 232, "IN"),
        AioStreamingService("nlz", "NLZIET", 472, "NL"),
        AioStreamingService("vil", "Videoland", 72, "NL"),
        AioStreamingService("sst", "SkyShowtime", 1773, "NL"),
        AioStreamingService("sky", "Sky Go", 29, ""),
        AioStreamingService("wow", "WOW", 30, "DE"),
        AioStreamingService("blv", "BluTV", 341, "TR"),
        AioStreamingService("cpd", "Canal+", 381, "FR"),
        AioStreamingService("crv", "Crave", 230, "CA"),
        AioStreamingService("dpe", "Discovery+", 584, "US"),
        AioStreamingService("bet", "Bet+", 343, "US"),
        AioStreamingService("mub", "MUBI", 11, "US"),
        AioStreamingService("sta", "Starz", 43, "US"),
        AioStreamingService("crc", "Criterion Channel", 258, "US"),
        AioStreamingService("hid", "HIDIVE", 2390, "US"),
    )

    const val CATALOG_PREFIX = "streaming."

    fun byId(id: String): AioStreamingService? = all.firstOrNull { it.id == id }
}
