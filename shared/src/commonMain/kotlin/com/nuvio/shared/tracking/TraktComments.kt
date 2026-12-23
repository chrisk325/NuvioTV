package com.nuvio.shared.tracking

import com.nuvio.shared.data.AddonJson
import com.nuvio.shared.data.bool
import com.nuvio.shared.data.int
import com.nuvio.shared.data.long
import com.nuvio.shared.data.nonBlank
import com.nuvio.shared.data.obj
import com.nuvio.shared.data.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** Someone's comment or review on Trakt (Android TraktCommentReview). */
data class TraktComment(
    val id: Long,
    val author: String,
    val username: String?,
    val text: String,
    /** Marked as a spoiler, or holding a [spoiler] passage: hidden until asked for. */
    val isSpoiler: Boolean,
    val isReview: Boolean,
    val likes: Int,
    /** The author's own score out of ten; 0 when they gave none. */
    val rating: Int,
    val createdAt: String?
)

data class TraktCommentsPage(val items: List<TraktComment>, val page: Int, val pageCount: Int) {
    val hasMore: Boolean get() = page < pageCount
}

private val SPOILER_PASSAGE = Regex("""\[spoiler\][\s\S]*?\[/spoiler\]""", RegexOption.IGNORE_CASE)
private val SPOILER_TAG = Regex("""\[/?spoiler\]""", RegexOption.IGNORE_CASE)
private val BLANKS = Regex("""[\t ]+""")

internal fun parseTraktComments(json: String): List<TraktComment> =
    (AddonJson.parseToJsonElement(json) as? JsonArray).orEmpty().mapNotNull { element ->
        val body = element as? JsonObject ?: return@mapNotNull null
        val raw = body.str("comment")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val user = body.obj("user")
        val username = user?.nonBlank("username")
        TraktComment(
            id = body.long("id") ?: return@mapNotNull null,
            author = user?.nonBlank("name") ?: username ?: "Trakt user",
            username = username,
            text = raw.replace(SPOILER_TAG, "").replace(BLANKS, " ").trim(),
            isSpoiler = body.bool("spoiler") == true || SPOILER_PASSAGE.containsMatchIn(raw),
            isReview = body.bool("review") == true,
            likes = body.int("likes") ?: 0,
            rating = body.obj("user_stats")?.int("rating") ?: 0,
            createdAt = body.nonBlank("created_at") ?: body.nonBlank("updated_at")
        )
    }
