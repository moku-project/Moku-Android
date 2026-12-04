package dev.moku.mobile.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LruMapTest {
    @Test
    fun dropsTheLeastRecentlyUsedPastTheLimit() {
        val map = LruMap<Int>(2)
        map["a"] = 1
        map["b"] = 2
        map["a"] // a is now the most recently used
        map["c"] = 3
        assertEquals(2, map.size())
        assertNull(map["b"])
        assertEquals(1, map["a"])
        assertEquals(3, map["c"])
    }
}
