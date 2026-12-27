package com.tchello.descola

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class UpdatesTest {
    @Test fun stableReleaseRequiresMatchingPublishedApk() {
        val repo = "https://github.com/TchelloSimis/Descola/releases"
        val doc = """{"tag_name":"v1.10.0","html_url":"$repo/tag/v1.10.0",
            "draft":false,"prerelease":false,"published_at":"2026-01-03T15:00:00Z",
            "assets":[{"name":"Descola-1.10.0.apk","size":100,"state":"uploaded",
            "browser_download_url":"$repo/download/v1.10.0/Descola-1.10.0.apk"}]}"""
        val tag = requireNotNull(parseRelease(doc.toByteArray()))
        assertTrue(newerRelease(tag, "1.9.1"))
        assertFalse(newerRelease(tag, "1.10.0"))
        assertEquals("$repo/tag/v1.10.0", releasePage(tag))
        assertNull(parseRelease(doc.replace("false", "true").toByteArray()))
        assertNull(parseRelease(doc.replace("/download/v1.10.0/", "/download/v1.9.0/").toByteArray()))
        assertNull(releaseResponse(304, 100, null, null, null, null, null).confirmed)
    }

    @Test fun manualCheckWorksWithAutomaticOffAndRetainsLastSuccessOnError() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val name = newId()
        val prefs = context.getSharedPreferences(name, 0)
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Main.immediate)
        try {
            instrumentation.runOnMainSync {
                var calls = 0
                val updates = AppUpdates(prefs, scope) { cache ->
                    calls++
                    if (cache == null) ReleaseResult(ReleaseCache("99.0.0", null, System.currentTimeMillis() / 1000), null, 0)
                    else releaseResponse(429, System.currentTimeMillis() / 1000, null, cache, null, "60", null)
                }
                updates.setAutomatic(false)
                updates.check(false)
                assertEquals(0, calls)
                updates.check(true)
                assertEquals("99.0.0", updates.state.available)
                updates.check(true)
                assertFalse(updates.state.checking)
                assertNotNull(updates.state.message)
                assertEquals("99.0.0", updates.state.available)
                val reopened = AppUpdates(prefs, scope) { error("Rate limit must survive reopening") }
                assertFalse(reopened.state.automatic)
                assertEquals("99.0.0", reopened.state.available)
                assertNotNull(reopened.state.message)
                reopened.check(true)
                updates.check(true)
                assertEquals(2, calls)
            }
        } finally {
            job.cancel()
            context.deleteSharedPreferences(name)
        }
    }
}
