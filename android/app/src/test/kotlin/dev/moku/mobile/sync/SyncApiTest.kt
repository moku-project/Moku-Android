package dev.moku.mobile.sync

import dev.moku.mobile.remote.GraphQLException
import dev.moku.mobile.remote.ServerUnreachableException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class SyncApiTest {
    private val validation = "GRAPHQL_VALIDATION_FAILED"

    @Test
    fun recognisesAnOlderServerRefusingTheNewFields() {
        assertTrue(SyncApi.isUnsupported("Unknown argument \"addresses\" on field \"Mutation.previewSyncPeer\".", validation))
        assertTrue(SyncApi.isUnsupported("Cannot query field \"listenProblem\" on type \"SyncStatus\".", validation))
        assertTrue(SyncApi.isUnsupported("Cannot query field \"syncPort\" on type \"SyncStatus\".", null))
        assertTrue(SyncApi.isUnsupported("Cannot query field \"addresses\" on type \"SyncNearbyDevice\".", validation))
    }

    @Test
    fun otherErrorsAreNotAFallback() {
        // A dial error that happens to name the addresses it tried isn't a validation error.
        assertFalse(SyncApi.isUnsupported("couldn't reach the device at 10.0.0.2:6008, 192.168.1.4:6008", null))
        assertFalse(SyncApi.isUnsupported("Cannot query field \"title\" on type \"Query\".", validation))
        assertFalse(SyncApi.isUnsupported("invalid pairing code", null))
    }

    @Test
    fun fallsBackOnceAndRemembersPerServer() = runBlocking {
        val base = "http://127.0.0.1:41234"
        var newCalls = 0
        val first = SyncApi.withFallback(base, {
            newCalls++
            throw GraphQLException("Unknown argument \"addresses\" on field \"Mutation.connectSyncPeer\".", validation)
        }, { "old" })
        assertEquals("old", first)
        assertFalse(SyncApi.supportsNew(base))
        val second = SyncApi.withFallback(base, { newCalls++; "new" }, { "old" })
        assertEquals("old", second)
        assertEquals(1, newCalls)
        // Another server still gets the new call.
        assertEquals("new", SyncApi.withFallback("http://127.0.0.1:50000", { "new" }, { "old" }))
    }

    @Test
    fun otherFailuresPassThrough() = runBlocking {
        val base = "http://127.0.0.1:41235"
        try {
            SyncApi.withFallback<String>(base, { throw GraphQLException("invalid pairing code", null) }, { "old" })
            fail("expected the error")
        } catch (e: GraphQLException) {
            assertEquals("invalid pairing code", e.message)
        }
        assertTrue(SyncApi.supportsNew(base))
    }

    @Test
    fun addressListPutsThePreferredFirstWithoutRepeats() {
        assertEquals(
            listOf("http://10.0.0.2:6008", "http://192.168.1.4:6008"),
            SyncApi.addressList("http://10.0.0.2:6008", listOf("http://192.168.1.4:6008", " ", "http://10.0.0.2:6008")),
        )
        assertEquals(listOf("a:1"), SyncApi.addressList(null, listOf("a:1")))
        assertEquals(emptyList<String>(), SyncApi.addressList("", emptyList()))
    }

    @Test
    fun serverDialErrorsReachTheUserVerbatim() {
        val msg = "no answer from 192.168.1.4:6008. Check both devices are on the same network, that Moku is open on the other one, " +
            "and that its firewall allows port 6008/TCP (and 5353/UDP for finding devices nearby)"
        assertEquals(msg.replaceFirstChar { it.uppercaseChar() }, SyncApi.pairFailure(GraphQLException(msg, null), "Desk", "http://192.168.1.4:6008"))
        assertEquals("Invalid pairing code", SyncApi.pairFailure(GraphQLException("invalid pairing code", null), "Desk", null))
    }

    @Test
    fun rawTransportErrorsGetTheGenericMessage() {
        val generic = "Couldn't reach Desk. Check it's on the same Wi-Fi and that its firewall lets in port 6010."
        // An older server passing Go's error through.
        assertEquals(generic, SyncApi.pairFailure(GraphQLException("dial tcp 192.168.1.4:6010: i/o timeout", null), "Desk", "http://192.168.1.4:6010"))
        // This app's own client failing to reach the core.
        assertEquals(generic, SyncApi.pairFailure(ServerUnreachableException("http://127.0.0.1:1", IOException("refused")), "Desk", "192.168.1.4:6010"))
        assertEquals(
            "Couldn't reach that device. Check it's on the same Wi-Fi and that its firewall lets in port 6008.",
            SyncApi.pairFailure(null, null, null),
        )
    }

    @Test
    fun portOfAddresses() {
        assertEquals(6010, SyncApi.portOf("http://192.168.1.4:6010"))
        assertEquals(6010, SyncApi.portOf("192.168.1.4:6010"))
        assertEquals(6008, SyncApi.portOf("http://[fe80::1]:6008/"))
        assertEquals(null, SyncApi.portOf("http://desk.local"))
    }
}
