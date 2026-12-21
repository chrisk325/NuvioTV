package com.nuvio.tv.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Sidebar icons drawn for this app: one 1.75 px round-capped line style, with a solid version of
 * each for the page you are on.
 */
object CinemaIcons {
    /** [line] while resting, [solid] for the current page. */
    class Pair internal constructor(val line: ImageVector, val solid: ImageVector)

    private const val STROKE = 1.75f

    private const val HOUSE =
        "M4 10.6 L10.9 4.7 Q12 3.8 13.1 4.7 L20 10.6 V18.2 Q20 20 18.2 20 H5.8 Q4 20 4 18.2 Z"
    private const val DOOR = "M9.6 20 V15.2 Q9.6 14 10.8 14 H13.2 Q14.4 14 14.4 15.2 V20"
    private const val LENS = "M4 10.5 A6.5 6.5 0 1 0 17 10.5 A6.5 6.5 0 1 0 4 10.5 Z"
    private const val HANDLE = "M15.3 15.3 L20 20"
    private const val DISC = "M3.5 12 A8.5 8.5 0 1 0 20.5 12 A8.5 8.5 0 1 0 3.5 12 Z"
    private const val NEEDLE = "M15.8 8.2 L13.7 13.7 L8.2 15.8 L10.3 10.3 Z"
    private const val SHELF =
        "M5.6 8.5 H18.4 Q20.5 8.5 20.5 10.6 V17.9 Q20.5 20 18.4 20 H5.600 Q3.5 20 3.5 17.9 V10.6 Q3.5 8.5 5.6 8.5 Z"
    private const val SHELF_LIDS = "M5.6 5.800 H18.4 M7.6 3.2 H16.4"
    private const val PLAY = "M10.3 11.700 V16.8 L14.700 14.25 Z"
    private const val CALENDAR =
        "M6.1 5.5 H17.900 Q20 5.5 20 7.6 V17.900 Q20 20 17.900 20 H6.1 Q4 20 4 17.900 V7.6 Q4 5.5 6.1 5.5 Z"
    private const val CALENDAR_RINGS = "M8.3 3.500 V6.900 M15.7 3.500 V6.900"
    private const val HUB = "M9 12 A3 3 0 1 0 15 12 A3 3 0 1 0 9 12 Z"

    val Home = pair("Home", line = listOf(HOUSE, DOOR), solid = listOf(HOUSE), cut = DOOR + " Z")
    val Search = Pair(
        line = build("Search", lines = listOf(LENS, HANDLE)),
        solid = build("SearchBold", lines = listOf(LENS, HANDLE), stroke = 2.6f)
    )
    val Discover = pair("Discover", line = listOf(DISC, NEEDLE), solid = listOf(DISC), cut = NEEDLE)
    val Library = pair(
        "Library",
        line = listOf(SHELF, SHELF_LIDS, PLAY),
        solid = listOf(SHELF),
        cut = PLAY,
        extraLines = listOf(SHELF_LIDS)
    )
    val Calendar = pair(
        "Calendar",
        line = listOf(CALENDAR, CALENDAR_RINGS, "M4 9.900 H20"),
        solid = listOf(CALENDAR),
        cut = "M6.2 9.2 H17.8 V10.7 H6.2 Z",
        extraLines = listOf(CALENDAR_RINGS)
    )
    val Settings = gear().let { gear ->
        pair("Settings", line = listOf(gear, HUB), solid = listOf(gear), cut = HUB)
    }

    /** The solid set the sidebar and the place label use. */
    val SideHome = build(
        "SideHome",
        lines = emptyList(),
        fills = listOf(
            "M10.75 3.35 A1.9 1.9 0 0 1 13.25 3.35 L20.55 9.75 Q21.2 10.32 21.2 11.17 V19.2 A1.9 1.9 0 0 1 19.3 21.1 H15.1 " +
                "V15.6 A1.1 1.1 0 0 0 14 14.5 H10 A1.1 1.1 0 0 0 8.9 15.6 V21.1 H4.7 A1.9 1.9 0 0 1 2.8 19.2 V11.17 " +
                "Q2.8 10.32 3.45 9.75 Z"
        )
    )
    val SideSearch = build(
        "SideSearch",
        lines = listOf("M3.7 10.6 A6.9 6.9 0 1 0 17.5 10.6 A6.9 6.9 0 1 0 3.7 10.6 Z", "M15.7 15.7 L20.6 20.6"),
        stroke = 2f
    )
    val SideLibrary = build(
        "SideLibrary",
        lines = listOf("M4.9 5.5 H19.1 M7.3 2.6 H16.7"),
        fills = listOf(
            "M5.6 8.2 H18.4 Q21.4 8.2 21.4 11.2 V18.6 Q21.4 21.6 18.4 21.6 H5.6 Q2.6 21.6 2.6 18.6 V11.2 Q2.6 8.2 5.6 8.2 Z"
        ),
        stroke = 1.5f
    )
    val SideDownloads = build(
        "SideDownloads",
        lines = listOf("M12 3.5 V15 M7 10.5 L12 15.5 L17 10.5 M4.5 19.5 H19.5"),
        stroke = 2f
    )
    val SideSettings = ImageVector.Builder("SideSettings", 24.dp, 24.dp, 24f, 24f).apply {
        fun line(path: String, width: Float) = addPath(
            addPathNodes(path), stroke = SolidColor(Color.White), strokeLineWidth = width, strokeLineCap = StrokeCap.Round
        )
        val teeth = (0 until 18).joinToString(" ") { tooth ->
            val angle = tooth * PI / 9
            fun at(radius: Double) = String.format(
                java.util.Locale.US, "%.2f %.2f", 12 + radius * sin(angle), 12 - radius * cos(angle)
            )
            "M${at(9.7)} L${at(7.4)}"
        }
        line(teeth, 1.9f)
        line("M4.7 12 A7.3 7.3 0 1 0 19.3 12 A7.3 7.3 0 1 0 4.7 12 Z", 1.7f)
        line("M10.3 12 A1.7 1.7 0 1 0 13.7 12 A1.7 1.7 0 1 0 10.3 12 Z", 1.3f)
        line("M13.7 12 H19 M11.15 10.53 L8.3 5.8 M11.15 13.47 L8.3 18.2", 1.5f)
    }.build()

    val Captions = build(
        "Captions",
        lines = listOf(
            "M6.5 5 H17.5 Q21 5 21 8.5 V15.5 Q21 19 17.5 19 H6.5 Q3 19 3 15.5 V8.5 Q3 5 6.5 5 Z",
            "M7 14.5 H11 M14 14.5 H17 M7 11 H9 M12 11 H17"
        )
    )
    val Play = build("Play", lines = emptyList(), fills = listOf("M6.2 4.300 Q6.2 2.5 7.8 3.4 L20.4 10.7 Q21.900 12 20.4 13.3 L7.8 20.6 Q6.2 21.5 6.2 19.7 Z"))
    val Info = build("Info", lines = listOf("M3 12 A9 9 0 1 0 21 12 A9 9 0 1 0 3 12 Z", "M12 11 V16.5 M12 7.500 V7.700"), stroke = 2f)
    /** A page with lines of text: opens the full description. */
    val Page = build(
        "Page",
        lines = listOf(
            "M7.500 3.500 H16.5 Q19 3.5 19 6 V18 Q19 20.5 16.5 20.5 H7.5 Q5 20.5 5 18 V6 Q5 3.5 7.5 3.5 Z",
            "M8.6 8 H15.4 M8.6 11.2 H15.4 M8.6 14.4 H12.6"
        ),
        stroke = 2f
    )
    val Lens = build("Lens", lines = listOf(LENS, HANDLE), stroke = 2.4f)
    val Mic = build(
        "Mic",
        lines = listOf("M5.5 11.500 A6.5 6.5 0 0 0 18.5 11.500 M12 18 V21 M8.8 21 H15.2"),
        fills = listOf("M12 2.8 A3.2 3.2 0 0 1 15.2 6 V11.300 A3.2 3.2 0 0 1 8.8 11.300 V6 A3.2 3.2 0 0 1 12 2.8 Z")
    )
    val Keyboard = build(
        "Keyboard",
        lines = listOf(
            "M5 6 H19 Q21.2 6 21.2 8.2 V15.8 Q21.2 18 19 18 H5 Q2.8 18 2.8 15.8 V8.2 Q2.8 6 5 6 Z",
            "M6.8 10 H6.81 M10.3 10 H10.31 M13.7 10 H13.71 M17.2 10 H17.21 M8.5 14.2 H15.5"
        )
    )
    val Delete = build(
        "Delete",
        lines = listOf("M8.5 5.5 H19 Q21 5.5 21 7.5 V16.5 Q21 18.5 19 18.5 H8.5 L2.8 12 Z M11.5 9.5 L16.5 14.5 M16.5 9.5 L11.5 14.5")
    )
    val Filter = build("Filter", lines = listOf("M3.5 6.5 H20.5 M7 12 H17 M10 17.5 H14"))
    val Sort = build("Sort", lines = listOf("M8 19.5 V4.5 M4.5 8 L8 4.5 L11.5 8 M16 4.5 V19.5 M12.5 16 L16 19.5 L19.5 16"))
    val Next = build("Next", lines = listOf("M9 5 L16 12 L9 19"), stroke = 2.8f)
    val Plus = build("Plus", lines = listOf("M12 4.500 V19.5 M4.5 12 H19.5"), stroke = 2.4f)
    val Tick = build("Tick", lines = listOf("M5 12.5 L10 17.5 L19.5 7"), stroke = 2.4f)
    val Replay = build("Replay", lines = listOf("M18.500 8.500 A7.5 7.5 0 1 0 19.5 12 M18.800 4.500 V8.700 H14.6"), stroke = 2.2f)
    val Person = build(
        "Person",
        lines = listOf("M2 12 A10 10 0 1 0 22 12 A10 10 0 1 0 2 12 Z"),
        fills = listOf(
            "M8.5 9.3 A3.5 3.5 0 1 0 15.5 9.3 A3.5 3.5 0 1 0 8.5 9.3 Z " +
                "M5.800 18.300 C6.800 15.3 9.2 13.8 12 13.8 C14.8 13.8 17.2 15.3 18.2 18.3 C14.6 21.4 9.4 21.4 5.800 18.3 Z"
        ),
        stroke = 2f
    )
    val Back = build("Back", lines = listOf("M15.5 3 L9.5 12 L15.5 21"), stroke = 3.2f)

    val AudioRing = build(
        "AudioRing",
        lines = listOf("M3.2 12 A8.8 8.8 0 1 0 20.8 12 A8.8 8.8 0 1 0 3.2 12 Z", "M8 10.8 V13.2 M10.7 8.8 V15.2 M13.4 9.8 V14.2 M16 10.8 V13.2")
    )
    val PauseRing = build(
        "PauseRing",
        lines = listOf("M2.5 12 A9.5 9.5 0 1 0 21.5 12 A9.5 9.5 0 1 0 2.5 12 Z", "M9.8 9 V15 M14.2 9 V15"),
        stroke = 2.2f
    )
    val Layers = build(
        "Layers",
        lines = listOf("M12 3.8 L20.5 8.4 L12 13 L3.5 8.4 Z", "M4.2 12.4 L12 16.6 L19.800 12.4 M4.2 16 L12 20.2 L19.8 16")
    )
    val Episodes = build(
        "Episodes",
        lines = listOf("M6 8 H18 Q20.5 8 20.5 10.5 V17.5 Q20.5 20 18 20 H6 Q3.5 20 3.5 17.5 V10.5 Q3.5 8 6 8 Z", "M6 5 H18")
    )
    val AudioBars = build("AudioBars", lines = listOf("M4 10 V14 M8 7 V17 M12 4 V20 M16 8 V16 M20 10.5 V13.5"))
    val More = build("More", lines = listOf("M5.5 12 H5.51 M12 12 H12.01 M18.5 12 H18.51"), stroke = 2.9f)

    private fun pair(
        name: String,
        line: List<String>,
        solid: List<String>,
        cut: String,
        extraLines: List<String> = emptyList()
    ) = Pair(
        line = build(name, lines = line),
        solid = build("${name}Solid", lines = extraLines, fills = listOf(solid.joinToString(" ") + " " + cut))
    )

    private fun build(
        name: String,
        lines: List<String>,
        fills: List<String> = emptyList(),
        stroke: Float = STROKE
    ): ImageVector = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        val ink = SolidColor(Color.White)
        fills.forEach { addPath(addPathNodes(it), pathFillType = PathFillType.EvenOdd, fill = ink) }
        lines.forEach {
            addPath(
                addPathNodes(it),
                stroke = ink,
                strokeLineWidth = stroke,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            )
        }
    }.build()

    /** Eight soft teeth around a ring. */
    private fun gear(): String {
        val teeth = 8
        val step = 2 * PI / teeth
        fun point(radius: Double, angle: Double): String {
            val x = 12 + radius * cos(angle)
            val y = 12 + radius * sin(angle)
            return String.format(java.util.Locale.US, "%.2f %.2f", x, y)
        }
        return buildString {
            for (tooth in 0 until teeth) {
                val centre = tooth * step - PI / 2
                append(if (tooth == 0) "M" else "L").append(point(6.9, centre - 0.27))
                append(" L").append(point(8.9, centre - 0.17))
                append(" L").append(point(8.9, centre + 0.17))
                append(" L").append(point(6.9, centre + 0.27)).append(' ')
            }
            append('Z')
        }
    }
}
