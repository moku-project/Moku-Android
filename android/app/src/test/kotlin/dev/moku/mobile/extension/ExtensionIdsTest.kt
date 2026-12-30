package dev.moku.mobile.extension

import org.junit.Assert.assertEquals
import org.junit.Test

class ExtensionIdsTest {
    private data class Src(val lang: String, val id: Long)

    private fun ids(vararg sources: Src) = sources.toList().byExtensionId("eu.kanade.x", { it.lang }, { it.id })

    @Test
    fun englishGetsThePackageWhereverItSits() {
        val out = ids(Src("es", 2), Src("en", 1), Src("fr", 3))
        assertEquals(Src("en", 1), out["eu.kanade.x"])
        assertEquals(setOf("eu.kanade.x", "eu.kanade.x#2", "eu.kanade.x#3"), out.keys)
    }

    @Test
    fun withoutEnglishTheFirstGetsThePackage() {
        val out = ids(Src("ja", 7), Src("ko", 8))
        assertEquals(Src("ja", 7), out["eu.kanade.x"])
        assertEquals(Src("ko", 8), out["eu.kanade.x#8"])
    }

    @Test
    fun anyLanguageIdLeadsBackToItsPackage() {
        assertEquals("eu.kanade.x", extensionPackage("eu.kanade.x#8"))
        assertEquals("eu.kanade.x", extensionPackage("eu.kanade.x"))
    }
}
