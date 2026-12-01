package dev.moku.mobile.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupKindTest {
    private val sqlite = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    @Test
    fun sniffsByMagicBytes() {
        assertEquals(BackupKind.MIHON, BackupKind.sniff(byteArrayOf(0x1f, 0x8b.toByte(), 8, 0)))
        assertEquals(BackupKind.DESKTOP_SETTINGS, BackupKind.sniff("PK\u0003\u0004".toByteArray()))
        assertNull(BackupKind.sniff(sqlite))
        assertEquals(BackupKind.OTHER, BackupKind.sniff("hello world, not a backup".toByteArray()))
        assertEquals(BackupKind.OTHER, BackupKind.sniff(ByteArray(0)))
        // A truncated SQLite header isn't one.
        assertEquals(BackupKind.OTHER, BackupKind.sniff(sqlite.copyOf(10)))
    }

    @Test
    fun tsunaguSnapshotGoesToTheCore() {
        // The desktop snapshot that bricked phones: Tsunagu tables, some sharing names with the phone's, at version 0.
        val tables = setOf("schema_migrations", "media", "folders", "downloads", "repositories", "reading_progress", "content_filter_rules")
        assertEquals(BackupKind.TSUNAGU, BackupKind.ofSqlite(tables, 0, 0))
    }

    @Test
    fun phoneBackups() {
        val tables = setOf("library_media", "folders", "reading_progress")
        assertEquals(BackupKind.PHONE, BackupKind.ofSqlite(tables, 0, 3))
        assertEquals(BackupKind.PHONE, BackupKind.ofSqlite(tables, 0, LocalLibraryDatabase.VERSION))
        assertEquals(BackupKind.PHONE, BackupKind.ofSqlite(setOf("folders"), LocalLibraryDatabase.APPLICATION_ID.toLong(), 6))
        assertEquals(BackupKind.PHONE_NEWER, BackupKind.ofSqlite(tables, 0, LocalLibraryDatabase.VERSION + 1))
    }

    @Test
    fun otherDatabasesAreRefused() {
        assertEquals(BackupKind.OTHER, BackupKind.ofSqlite(setOf("notes"), 0, 3))
        assertEquals(BackupKind.OTHER, BackupKind.ofSqlite(emptySet(), 0, 0))
        assertEquals(BackupKind.OTHER, BackupKind.ofSqlite(setOf("library_media"), 0, 0))
    }
}
