package dev.moku.mobile.extension

import dev.moku.mobile.extension.repo.RepoIndexParser
import dev.moku.mobile.repository.repoFolder
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class RepoIndexParserTest {
    private fun ByteArrayOutputStream.varint(v: Long) {
        var x = v
        while (x >= 0x80) {
            write(((x and 0x7F) or 0x80).toInt())
            x = x ushr 7
        }
        write(x.toInt())
    }

    private fun bytes(field: Int, value: ByteArray) = ByteArrayOutputStream().apply {
        varint((field shl 3 or 2).toLong())
        varint(value.size.toLong())
        write(value)
    }.toByteArray()

    private fun number(field: Int, value: Long) = ByteArrayOutputStream().apply {
        varint((field shl 3).toLong())
        varint(value)
    }.toByteArray()

    private fun ext(name: String, warning: Long, sourcesField: Int, vararg langs: String): ByteArray {
        var b = bytes(1, name.toByteArray()) + bytes(2, "eu.kanade.tachiyomi.extension.$name".toByteArray()) +
            bytes(3, bytes(1, "https://e/$name.apk".toByteArray())) + number(7, warning)
        if (sourcesField == 9) b += number(8, 1)
        langs.forEach { b += bytes(sourcesField, bytes(3, it.toByteArray())) }
        return b
    }

    @Test
    fun readsMihonAndAniyomiLayoutsAndOnlyNsfwIsAdult() {
        val list = bytes(1, ext("mangadex", 2, 8, "en", "ja")) + bytes(1, ext("anime", 1, 9, "en")) + bytes(1, ext("adult", 3, 8, "en"))
        val parsed = RepoIndexParser.parse(bytes(1, "Repo".toByteArray()) + bytes(101, list))
        assertEquals(listOf("all", "en", "en"), parsed.map { it.lang })
        assertEquals(listOf(false, false, true), parsed.map { it.isNsfw })
    }

    @Test
    fun linksToOneRepoShareAFolder() {
        val base = "https://raw.githubusercontent.com/keiyoushi/extensions/repo"
        listOf(base, "$base/", "$base/index.json", "$base/index.pb", "$base/repo.json").forEach { assertEquals(it, base, repoFolder(it)) }
    }
}
