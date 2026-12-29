package com.tchello.descola

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.*
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class IconFamilyTest {
    @Test fun dockUsesOneLinearArrivalUntilInterrupted() {
        val clock = BroadcastFrameClock()
        runBlocking(clock) {
            suspend fun frame(ms: Long) {
                clock.sendFrame(ms * 1_000_000L)
                yield()
            }
            assertEquals(listOf(560, 590, 470), DockTab.entries.map { it.durationMs })
            val arrival = DockArrival(this)
            val packs = DockTab.COLLECTION
            arrival.tap(packs, navigating = true)
            frame(1)
            frame(119)
            assertEquals(.2f, arrival.phase(packs), .001f)
            arrival.settled(packs)
            arrival.tap(packs, navigating = false)
            frame(296)
            assertEquals(.5f, arrival.phase(packs), .001f)
            frame(591)
            assertEquals(0f, arrival.phase(packs), 0f)
            arrival.tap(packs, navigating = false)
            frame(600)
            frame(718)
            assertEquals(.2f, arrival.phase(packs), .001f)
            arrival.interrupt()
        }
    }

    @Test fun backToCreateDoesNotPlayAnArrival() {
        val clock = BroadcastFrameClock()
        runBlocking(clock) {
            val nav = DockNavigation(this, DockTab.SETTINGS)
            nav.programmatic()
            nav.settle(DockTab.CREATE, reduced = false)
            clock.sendFrame(1_000_000L); yield()
            clock.sendFrame(281_000_000L); yield()
            assertEquals(0f, nav.arrival.phase(DockTab.CREATE), 0f)
            assertEquals(DockTab.CREATE, nav.confirmed)
            assertFalse(clock.hasAwaiters)
        }
    }

    @Test fun onlyTheCurrentStopCanPlayOnce() {
        val clock = BroadcastFrameClock()
        runBlocking(clock) {
            val nav = DockNavigation(this, DockTab.CREATE)
            val first = DragInteraction.Start()
            nav.drag(first)
            nav.drag(DragInteraction.Cancel(first))
            nav.settle(DockTab.SETTINGS, reduced = false)
            assertEquals(DockTab.CREATE, nav.confirmed)
            assertFalse(clock.hasAwaiters)
            val second = DragInteraction.Start()
            nav.drag(second)
            nav.drag(DragInteraction.Cancel(first))
            assertSame(second, nav.gesture)
            nav.drag(DragInteraction.Stop(second))
            nav.settle(DockTab.CREATE, reduced = false)
            assertFalse(clock.hasAwaiters)
            val third = DragInteraction.Start()
            nav.drag(third)
            nav.drag(DragInteraction.Stop(third))
            nav.settle(DockTab.SETTINGS, reduced = false)
            clock.sendFrame(300_000_000L); yield()
            clock.sendFrame(535_000_000L); yield()
            assertEquals(.5f, nav.arrival.phase(DockTab.SETTINGS), .001f)
            clock.sendFrame(770_000_000L); yield()
            nav.settle(DockTab.SETTINGS, reduced = false)
            assertFalse(clock.hasAwaiters)
            nav.arrival.interrupt()
        }
    }

    // Run at system animator scales 1x and 0x. No Compose test library required.
    @Test fun cancelLongSwipeRestoresPacksWithoutVisitingSettings() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var visits = 0
        var pager: PagerState? = null
        lateinit var nav: DockNavigation
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val state = rememberPagerState(initialPage = 1) { 3 }
                    pager = state
                    nav = rememberDockNavigation(state) { visits++ }
                    Box(Modifier.fillMaxSize()) {
                        HorizontalPager(state, Modifier.fillMaxSize(), pageSpacing = 12.dp,
                            flingBehavior = PagerDefaults.flingBehavior(state, snapPositionalThreshold = .30f)) { }
                        Dock(state, nav, Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
            fun await(condition: (PagerState) -> Boolean) {
                val deadline = SystemClock.uptimeMillis() + 5000
                do {
                    instrumentation.waitForIdleSync()
                    var ready = false
                    scenario.onActivity { ready = pager?.let(condition) == true }
                    if (ready) return
                } while (SystemClock.uptimeMillis() < deadline)
                fail("Pager did not reach expected state")
            }
            await { it.layoutInfo.pageSize > 0 && it.currentPage == 1 }
            val down = SystemClock.uptimeMillis()
            fun touch(action: Int, fraction: Float) = scenario.onActivity { activity ->
                val view = activity.window.decorView
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    view.width * fraction, view.height * .5f, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { view.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN, .90f)
            touch(MotionEvent.ACTION_MOVE, .80f)
            touch(MotionEvent.ACTION_MOVE, .16f)
            await { nav.gesture is DragInteraction.Start && it.currentPage + it.currentPageOffsetFraction >= 1.6f }
            touch(MotionEvent.ACTION_CANCEL, .16f)
            await { nav.gesture == null && !it.isScrollInProgress }
            scenario.onActivity {
                assertEquals(1, pager!!.settledPage)
                assertEquals(0f, pager!!.currentPageOffsetFraction, 0f)
                assertEquals(DockTab.COLLECTION, nav.confirmed)
                assertEquals(0, visits)
                assertTrue(DockTab.entries.all { nav.arrival.phase(it) == 0f })
            }
        }
    }

    @Test fun foldAndPencilKeepBothLayersAndOnlyLogicalDirectionsMirror() {
        assertTrue(AppGlyphs.ArrowBack.autoMirror && AppGlyphs.KeyboardArrowRight.autoMirror)
        assertTrue(AppGlyphs.VolumeUpRtl.autoMirror)
        assertFalse(AppGlyphs.VolumeUp.autoMirror || AppGlyphs.RotateRight.autoMirror)
        val page = FamilyGlyph(DockTab.COLLECTION.ordinal)
        val pencil = FamilyGlyph(DockTab.CREATE.ordinal)
        fun render(glyph: FamilyGlyph, phase: Float, rtl: Boolean = false) =
            Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also {
                glyph.draw(Canvas(it), 96f, Color.BLACK, phase, rtl)
            }
        val rest = render(page, 0f)
        val folded = render(page, .5f)
        assertEquals(Color.BLACK, rest.getPixel(44, 44))
        assertEquals(Color.TRANSPARENT, folded.getPixel(44, 44))
        assertEquals(Color.BLACK, folded.getPixel(64, 64))
        assertEquals(Color.TRANSPARENT, folded.getPixel(74, 74))
        assertEquals(Color.BLACK, render(page, .5f, rtl = true).getPixel(74, 74))
        assertTrue(rest.sameAs(render(page, 1f)))
        val writing = render(pencil, .5f)
        assertEquals(Color.BLACK, writing.getPixel(32, 82))
        assertEquals(Color.TRANSPARENT, writing.getPixel(21, 74))
        assertTrue(writing.sameAs(render(pencil, .5f, rtl = true)))
        assertTrue(render(pencil, 0f).sameAs(render(pencil, 1f)))
    }
}