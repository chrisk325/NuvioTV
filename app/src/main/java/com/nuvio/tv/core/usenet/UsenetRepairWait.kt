package com.nuvio.tv.core.usenet

import android.content.Context
import com.nuvio.tv.R
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Where a PAR2 repair the engine runs for a release has got to, as GET /repairs/{key} reports it. */
data class UsenetRepairProgress(
    val stage: String,
    val done: Long,
    val total: Long,
    val queued: Boolean,
    val finished: Boolean,
    val ok: Boolean
) {
    /** How far the current stage is, from 0 to 1, or null before it knows its size. */
    val fraction: Float? get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null

    fun message(context: Context): String {
        val percent = ((fraction ?: 0f) * 100).toInt()
        return when {
            queued -> context.getString(R.string.usenet_repair_queued)
            stage == "checking" -> context.getString(R.string.usenet_repair_checking, percent)
            stage == "recovery" -> context.getString(R.string.usenet_repair_recovery, percent)
            stage == "reading" -> context.getString(R.string.usenet_repair_reading, percent)
            else -> context.getString(R.string.usenet_repair_rebuilding, percent)
        }
    }

    companion object {
        fun parse(text: String): UsenetRepairProgress? = runCatching {
            val json = JSONObject(text)
            val progress = json.optJSONObject("progress")
            UsenetRepairProgress(
                stage = progress?.optString("stage").orEmpty(),
                done = progress?.optLong("done") ?: 0L,
                total = progress?.optLong("total") ?: 0L,
                queued = json.optBoolean("queued"),
                finished = json.optBoolean("finished"),
                ok = json.optBoolean("ok")
            )
        }.getOrNull()
    }
}

/**
 * Runs [block] for at most [timeoutMs], except that time spent waiting for a PAR2 repair does not
 * count: a release whose missing articles are being rebuilt waits for them however long that takes,
 * then gets the whole allowance again. Returns null when it ran out of time.
 */
suspend fun <T : Any> withUsenetPreparationTimeout(timeoutMs: Long, block: suspend () -> T): T? = coroutineScope {
    val work = async { block() }
    var result: T? = withTimeoutOrNull(timeoutMs) { work.await() }
    // Out of time while a repair is being waited for: its end starts the clock again.
    while (result == null && UsenetSidecar.peek()?.repairProgress?.value != null) {
        while (result == null && UsenetSidecar.peek()?.repairProgress?.value != null) {
            result = withTimeoutOrNull(1_000L) { work.await() }
        }
        if (result == null) result = withTimeoutOrNull(timeoutMs) { work.await() }
    }
    if (result == null) work.cancel()
    result
}
