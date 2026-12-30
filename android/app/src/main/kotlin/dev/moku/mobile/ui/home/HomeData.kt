package dev.moku.mobile.ui.home

import android.content.Context
import android.util.Log
import dev.moku.mobile.backend.MediaContentType
import dev.moku.mobile.library.LibraryMediaEntity
import dev.moku.mobile.remote.str
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import dev.moku.mobile.library.Libraries
import dev.moku.mobile.library.ReadingProgressEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

data class ContinueReadingItem(val media: LibraryMediaEntity, val progress: Float, val unitLabel: String, val started: Boolean)

const val HEATMAP_WEEKS = 26

data class HomeState(
    val loading: Boolean = true,
    val error: String? = null,
    val continueReading: List<ContinueReadingItem> = emptyList(),
    val streakDays: Int = 0,
    val totalChapters: Int = 0,
    val readTimeSeconds: Long = 0,
    val chaptersThisWeek: Int = 0,
    val seriesStarted: Int = 0,
    // Week-major, Sunday first, ending with the current week; -1 marks days after today.
    val heatmap: List<Int> = emptyList(),
    val recentlyAdded: List<LibraryMediaEntity> = emptyList(),
)

object HomeDataLoader {
    private val DAY_FORMAT = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getDefault() }

    suspend fun load(context: Context): HomeState = withContext(Dispatchers.IO) {
        try {
            val repo = Libraries.active(context)
            val library = repo.getLibrary()
            val allProgress = repo.getProgressSince(0L)

            val continueReading = library
                .filter { it.lastViewedAt != null }
                .sortedByDescending { it.lastViewedAt }
                .take(10)
                .map { media -> toContinueReadingItem(media, allProgress) }

            val completed = allProgress.filter { it.completed }
            val distinctDays = allProgress.map { DAY_FORMAT.format(it.updatedAt) }.toSet()

            val sevenDaysAgo = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
            val thisWeekCount = completed.count { it.updatedAt >= sevenDaysAgo }
            val readTimeSeconds = completed.sumOf { (it.durationSeconds ?: 0.0).toLong() }

            val recentlyAdded = library.filter { it.lastViewedAt == null }.sortedByDescending { it.addedAt }.take(12)

            val local = HomeState(
                loading = false,
                continueReading = continueReading,
                streakDays = currentStreak(distinctDays),
                totalChapters = completed.size,
                readTimeSeconds = readTimeSeconds,
                chaptersThisWeek = thisWeekCount,
                seriesStarted = library.count { it.lastViewedAt != null },
                heatmap = heatmap(allProgress.groupingBy { DAY_FORMAT.format(it.updatedAt) }.eachCount()),
                recentlyAdded = recentlyAdded,
            )
            // Tsunagu tracks real reading time and syncs it; progress records alone can't.
            runCatching { withStats(context, local) }.getOrDefault(local)
        } catch (t: Throwable) {
            Log.d("HomeDataLoader", "load failed: ${t.javaClass.simpleName}: ${t.message}", t)
            HomeState(loading = false, error = "Check your connection and try again.")
        }
    }

    private suspend fun withStats(context: Context, base: HomeState): HomeState {
        val zone = TimeZone.getDefault().id
        val stats = Libraries.query(
            context,
            "query Stats(\$tz: String) { readingStats(timeZone: \$tz) { totalChaptersRead totalTitlesRead totalMinutesRead chaptersThisWeek currentStreakDays days { date chapters } } }",
            buildJsonObject { put("tz", zone) },
        )["readingStats"]!!.jsonObject
        val days = stats["days"]!!.jsonArray.map { it.jsonObject }.associate { it.str("date") to it.str("chapters").toInt() }
        return base.copy(
            streakDays = stats.str("currentStreakDays").toInt(),
            totalChapters = stats.str("totalChaptersRead").toInt(),
            readTimeSeconds = stats.str("totalMinutesRead").toLong() * 60,
            chaptersThisWeek = stats.str("chaptersThisWeek").toInt(),
            seriesStarted = stats.str("totalTitlesRead").toInt(),
            heatmap = heatmap(days),
        )
    }

    private fun toContinueReadingItem(media: LibraryMediaEntity, allProgress: List<ReadingProgressEntity>): ContinueReadingItem {
        val records = allProgress.filter { it.originId == media.originId && it.mediaId == media.mediaId }
        val latest = records.maxByOrNull { it.updatedAt }
        val done = records.count { it.completed }
        val unit = if (media.contentType == MediaContentType.ANIME) "episode" else "chapter"
        return ContinueReadingItem(
            media = media,
            progress = latest?.progress ?: 0f,
            unitLabel = when {
                latest == null -> "Not started"
                done == 0 -> "Started"
                else -> "$done $unit${if (done == 1) "" else "s"} ${if (unit == "episode") "watched" else "read"}"
            },
            started = latest != null,
        )
    }
    private fun currentStreak(daysWithActivity: Set<String>): Int {
        val cal = Calendar.getInstance()
        var streak = 0
        while (daysWithActivity.contains(DAY_FORMAT.format(cal.time))) {
            streak++
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        return streak
    }

    private fun heatmap(countsByDay: Map<String, Int>): List<Int> {
        val today = DAY_FORMAT.format(Calendar.getInstance().time)
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -(cal.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY))
        cal.add(Calendar.WEEK_OF_YEAR, -(HEATMAP_WEEKS - 1))
        var future = false
        return List(HEATMAP_WEEKS * 7) {
            val key = DAY_FORMAT.format(cal.time)
            val count = if (future) -1 else countsByDay[key] ?: 0
            if (key == today) future = true
            cal.add(Calendar.DAY_OF_YEAR, 1)
            count
        }
    }
}
