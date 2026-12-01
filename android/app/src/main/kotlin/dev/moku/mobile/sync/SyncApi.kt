package dev.moku.mobile.sync

import dev.moku.mobile.remote.GraphQLException
import java.util.concurrent.ConcurrentHashMap

/**
 * Tsunagu 0.8.2 added pairing with every address in one call (`addresses`), and `syncPort`/`listenProblem` on the
 * sync status. Older servers, the embedded one included until it's updated, reject those with a validation error,
 * so each server is tried with them once and remembered when it can't take them.
 */
object SyncApi {
    private val legacy = ConcurrentHashMap.newKeySet<String>()

    private val NEW_NAMES = listOf("addresses", "listenProblem", "syncPort")

    /** Whether [baseUrl] still might take the new fields; false once it refused them. */
    fun supportsNew(baseUrl: String): Boolean = baseUrl !in legacy

    /** Runs [new], or [old] when the server at [baseUrl] can't take the new fields, learning that on first refusal. */
    suspend fun <T> withFallback(baseUrl: String, new: suspend () -> T, old: suspend () -> T): T {
        if (!supportsNew(baseUrl)) return old()
        return try {
            new()
        } catch (e: GraphQLException) {
            if (!isUnsupported(e.message.orEmpty(), e.code)) throw e
            legacy += baseUrl
            old()
        }
    }

    /** A validation error about one of the fields or arguments newer servers added, such as `Unknown argument "addresses"`. */
    fun isUnsupported(message: String, code: String?): Boolean {
        val validation = code == "GRAPHQL_VALIDATION_FAILED" ||
            message.contains("Unknown argument", ignoreCase = true) ||
            message.contains("Cannot query field", ignoreCase = true)
        return validation && NEW_NAMES.any { message.contains("\"$it\"") }
    }

    /** Every address to try, [preferred] first, without blanks or repeats. */
    fun addressList(preferred: String?, all: List<String>): List<String> =
        (listOfNotNull(preferred) + all).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /**
     * What to tell the user when pairing fails. Tsunagu's own answers are shown as they are: newer servers already
     * name the address and port and say what to check. Only raw transport errors, from this app's own HTTP client
     * or from an older server passing Go's dial error through, become the generic message.
     */
    fun pairFailure(error: Throwable?, name: String?, address: String?): String {
        val message = error?.message.orEmpty().trim()
        if (error is GraphQLException && message.isNotEmpty() && !isRawDialError(message)) {
            return message.replaceFirstChar { it.uppercaseChar() }
        }
        if (error !is GraphQLException && error !is java.io.IOException && message.isNotEmpty()) return message
        val who = name ?: "that device"
        val port = address?.let(::portOf) ?: 6008
        return "Couldn't reach $who. Check it's on the same Wi-Fi and that its firewall lets in port $port."
    }

    // Go's net errors as older servers passed them on, like `dial tcp 10.0.0.2:6008: i/o timeout`.
    private fun isRawDialError(message: String): Boolean =
        listOf("dial tcp", "dial udp", "i/o timeout", "deadline exceeded", "connect: connection refused", "connect: no route to host", "connect: network is unreachable")
            .any { message.contains(it, ignoreCase = true) }

    internal fun portOf(address: String): Int? =
        Regex("""^(?:[a-z][a-z0-9+.-]*://)?(?:\[[^\]]+]|[^/:]+):(\d+)""", RegexOption.IGNORE_CASE)
            .find(address.trim())?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..65535 }
}
