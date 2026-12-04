package dev.moku.mobile.net

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Thrown for an answer that retrying won't change, such as a 404. */
class PermanentHttpException(val code: Int, message: String) : IOException(message)

/**
 * Saves a large response into a `.part` file and picks up where an earlier attempt stopped, with a Range request.
 * The URL is kept next to the part, so a part left by another URL is never continued.
 */
object PartDownload {
    data class Result(val contentType: String?, val bytes: Long)

    internal enum class Mode { APPEND, RESTART, ALREADY_DONE }

    /** How to treat the answer to a request that asked to resume at [offset]. */
    internal fun modeFor(code: Int, contentRange: String?, offset: Long): Mode = when {
        offset <= 0 -> Mode.RESTART
        code == 206 && contentRange?.trim()?.startsWith("bytes $offset-") == true -> Mode.APPEND
        // Asked past the end: the part already holds the whole file if the server says the total equals it.
        code == 416 && contentRange?.substringAfter('/', "")?.trim()?.toLongOrNull() == offset -> Mode.ALREADY_DONE
        else -> Mode.RESTART
    }

    fun fetch(
        client: OkHttpClient,
        request: Request,
        part: File,
        onProgress: (read: Long, total: Long) -> Unit = { _, _ -> },
    ): Result {
        val marker = File(part.path + ".url")
        val url = request.url.toString()
        if (!marker.isFile || runCatching { marker.readText() }.getOrNull() != url) {
            part.delete()
            part.parentFile?.mkdirs()
            marker.writeText(url)
        }
        val offset = if (part.isFile) part.length() else 0L
        val sent = if (offset > 0) request.newBuilder().header("Range", "bytes=$offset-").build() else request
        client.newCall(sent).execute().use { response ->
            val mode = modeFor(response.code, response.header("Content-Range"), offset)
            if (mode == Mode.ALREADY_DONE) {
                marker.delete()
                return Result(response.header("Content-Type"), offset)
            }
            if (!response.isSuccessful) {
                val message = "GET ${request.url.host} failed: HTTP ${response.code}"
                // A 416 means the part no longer fits the file; start over next time.
                if (response.code == 416) {
                    part.delete()
                    throw IOException(message)
                }
                throw httpFailure(response.code, message)
            }
            val append = mode == Mode.APPEND
            val start = if (append) offset else 0L
            val length = response.body.contentLength()
            val total = if (length > 0) start + length else -1L
            var read = start
            FileOutputStream(part, append).use { out ->
                response.body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        read += n
                        onProgress(read, total)
                    }
                }
            }
            if (total > 0 && read != total) throw IOException("The download was cut short")
            marker.delete()
            return Result(response.header("Content-Type"), read)
        }
    }
}

/** The failure for an unsuccessful [code]: permanent for a 4xx other than 408 and 429, retryable otherwise. */
fun httpFailure(code: Int, message: String): IOException =
    if (code in 400..499 && code != 408 && code != 429) PermanentHttpException(code, message) else IOException(message)
