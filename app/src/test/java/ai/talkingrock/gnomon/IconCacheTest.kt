package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** Runs under Robolectric because the cache is built on the platform's LruCache, which the plain unit-test jar stubs out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IconCacheTest {
    /** An executor that holds every task until the test runs it, so "off the caller's thread" is observable. */
    private class Queue : Executor {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { tasks.addLast(command) }
        fun drain() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }
    }

    private fun key(pkg: String, cls: String = "$pkg.Main", updated: Long = 1L, density: Int = 420) = IconKey(pkg, cls, updated, density)

    @Test
    fun keyCarriesComponentAndVersion() {
        val base = key("p.a")
        assertEquals(base, key("p.a"))
        assertNotEquals(base, key("p.a", cls = "p.a.Other"))
        assertNotEquals(base, key("p.a", updated = 2L))
        assertNotEquals(base, key("p.a", density = 320))
        assertNotEquals(base, key("p.b"))
    }

    @Test
    fun cacheIsBounded() {
        val q = Queue()
        val cache = IconCache<ByteArray>(1000, { it.size }, q, { ByteArray(400) })
        val keys = (1..10).map { key("p.k$it") }
        for (k in keys) cache.request(k) {}
        q.drain()
        assertTrue("held ${cache.bytes()} bytes of 1000", cache.bytes() <= 1000)
        assertTrue(cache.bytes() > 0)
        // The newest picture is still there; the oldest was pushed out.
        assertTrue(cache.peek(keys.last()) != null)
        assertNull(cache.peek(keys.first()))
    }

    @Test
    fun missingIconIsAPlaceholderNeverAnotherAppsIcon() {
        val q = Queue()
        val calls = ArrayList<IconKey>()
        val cache = IconCache<String>(1000, { 10 }, q, { k -> calls += k; if (k.packageName == "p.has") "picture of p.has" else null })
        var ready = 0
        cache.request(key("p.has")) { ready++ }
        cache.request(key("p.none")) { ready++ }
        q.drain()
        assertEquals("picture of p.has", cache.peek(key("p.has")))
        assertNull("an app without a picture must not show another app's", cache.peek(key("p.none")))
        // Only the app that has a picture is announced as ready, and a known-missing one is not asked for again.
        assertEquals(1, ready)
        cache.request(key("p.none")) { ready++ }
        q.drain()
        assertEquals(1, calls.count { it.packageName == "p.none" })
        // A different version of the same app is a new question.
        assertNull(cache.peek(key("p.has", updated = 9L)))
    }

    @Test
    fun loadsRunOnTheGivenExecutorNotTheCaller() {
        val q = Queue()
        var loadedOn: Thread? = null
        val cache = IconCache<String>(1000, { 10 }, q, { loadedOn = Thread.currentThread(); "x" })
        cache.request(key("p.a")) {}
        assertNull("the load ran before the executor was asked", loadedOn)
        assertEquals(1, q.tasks.size)
        assertNull(cache.peek(key("p.a")))
        q.drain()
        assertTrue(loadedOn != null)
        assertEquals("x", cache.peek(key("p.a")))
        // Two requests for one key make one load.
        var loads = 0
        val c2 = IconCache<String>(1000, { 10 }, q, { loads++; "y" })
        c2.request(key("p.b")) {}
        c2.request(key("p.b")) {}
        q.drain()
        assertEquals(1, loads)
    }
}
