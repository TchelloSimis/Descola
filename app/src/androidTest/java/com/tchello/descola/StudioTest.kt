package com.tchello.descola

import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Real codecs in an isolated library. */
class StudioTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val temp = File(instrumentation.targetContext.cacheDir, newId()).apply { mkdir() }
    private val app = object : ContextWrapper(instrumentation.targetContext) {
        override fun getApplicationContext() = this
        override fun getFilesDir() = File(temp, "files").apply { mkdirs() }
        override fun getCacheDir() = File(temp, "cache").apply { mkdirs() }
    }
    private val store = Store(app)
    @After fun clean() { temp.deleteRecursively() }
    private fun drawing(i: Int) = store.begin(null, false, false, 8f) { dst ->
        app.assets.open("drawings/$i.png").use { it.copyBounded(dst) }
    }

    @Test fun photoMaskSurvivesLocalCorrectionsAndReopening() {
        // Coffee by Rachel Michetti, CC0, scikit-image v0.24.0. Test-only JPEG.
        val p = store.begin(null, false, true, 8f) { dst ->
            instrumentation.context.assets.open("coffee.jpg").use { it.copyBounded(dst) }
        }
        val raw = Frames(p.work.source).use { it.frame(0) }
        val ml = Cutout.predict(app, raw)
        val pixels = IntArray(512 * 512); ml.getPixels(pixels,0,512,0,0,512,512)
        assertTrue(pixels.count { Color.alpha(it) > 128 } in 5000..158000)
        p.work.maskFile.outputStream().use { assertTrue(ml.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        val pen = Stroke(listOf(Pt(256f,256f)), 48f)
        val erase = Mask(auto = true, strokes = listOf(pen.copy(erase = true)))
        assertEquals(0, Color.alpha(Art.mask(raw, erase, ml).getPixel(256,256)))
        val edit = Edit(mask = erase.copy(strokes = erase.strokes + pen), texts = listOf(Caption("Café")),
            fx = listOf(FilterStep("fry", 48), FilterStep("jpeg", 81)))
        checkpoint(p.work, edit)
        val again = Store(app).recover(store.load().session!!)
        assertEquals(edit, again.work.initial)
        assertEquals(255, Color.alpha(Art.mask(raw, again.work.initial.mask, ml).getPixel(256,256)))
        val saved = store.save(again, edit, Pack(name="Café", author="Ana", animated=false)) {}.packs.single()
        val output = File(assetsFor(app, saved.stickers.single()), "sticker.webp")
        assertTrue(output.length() in 1..100000); assertNull(store.load().session)
        val archive = ByteArrayOutputStream().also { backup(app, saved, it) }.toByteArray()
        assertTrue(runCatching { restore(app, store, archive.copyOf(archive.size / 2).inputStream()) {} }.isFailure)
        val bytes = java.util.zip.ZipInputStream(archive.inputStream()).use { zip ->
            generateSequence { zip.nextEntry }.sumOf { zip.readBytes().size.toLong() }
        }
        assertTrue(runCatching { restore(app, store, archive.inputStream(), bytes - 1) {} }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(saved, store.load().packs.single())
        val fresh = drawing(2)
        assertEquals(fresh.session, store.discard(again.session.id).session)
        val (restored, id) = restore(app, store, archive.inputStream(), bytes) {
            // A second library window may start while the new revision is still unlisted.
            Store(app).clean(store.load())
        }
        val copy = restored.packs.first { it.id == id }.stickers.single()
        assertTrue(File(assetsFor(app, copy), "sticker.webp").isFile)
        assertNotEquals(saved.id, id); assertEquals(edit, copy.edit)
    }

    @Test fun intensitiesChangePixelsAndTemporalReadsAreRepeatable() {
        val raw = Frames(drawing(2).work.source).use { it.frame(0) }
        fun render(key: String, amount: Int, ms: Int = 440): Bitmap {
            val edit = Edit(motion = Motion("swing"), fx = listOf(FilterStep(key, amount)))
            return applyFilters(Art.render(raw, edit, null, ms), edit, ms) { Art.render(raw, edit, null, it) }
        }
        val base = render("jpeg", 0)
        assertFalse(base.sameAs(render("dither", 65))) // 3 px cells leave a partial row and column.
        val ramp = Edit(motion = Motion("swing", durationMs = 700, fps = 3), fx = listOf(FilterStep("jpeg", 0, 95)))
        val last = applyFilters(Art.render(raw, ramp, null, 350), ramp, 350) { error("Not temporal") }
        val full = ramp.copy(fx = listOf(FilterStep("jpeg", 95)))
        assertTrue(last.sameAs(applyFilters(Art.render(raw, full, null, 350), full, 350) { error("Not temporal") }))
        for (key in listOf("fry", "jpeg", "mosh")) {
            val weak = render(key, 25)
            val strong = render(key, 95)
            assertFalse(key, base.sameAs(weak)); assertFalse(key, weak.sameAs(strong))
            assertEquals(0, strong.getPixel(0, 0))
            if (key == "mosh") {
                render(key, 95, 900).recycle()
                assertTrue(strong.sameAs(render(key, 95)))
            }
            weak.recycle(); strong.recycle()
        }
    }

    @Test fun animatedStickerAndSoundDecode() {
        val p = drawing(1)
        val work = p.work.copy(animated = true)
        val wav = File(work.dir, "noise.wav")
        // 0.5 s of deterministic, low-level test noise.
        val b = ByteBuffer.allocate(48044).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(48036).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(48000).putInt(96000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(48000)
        val rng = java.util.Random(1); repeat(24000) { b.putShort((rng.nextInt(4096) - 2048).toShort()) }; wav.writeBytes(b.array())
        val edit = Edit(motion = Motion("swing", durationMs = 700), sound = Sound(wav.name, durationMs=400),
            fx = listOf(FilterStep("mosh", 92, end = 45)))
        val out = assetsFor(app, store.render(work, edit) {})
        val image = WhatsAsset.ANIMATED.checkedFile(out, "Teste"); assertTrue(image.length() in 1..500000)
        val decoded = ImageDecoder.decodeDrawable(ImageDecoder.createSource(image))
        assertTrue(decoded is AnimatedImageDrawable); assertEquals(512, decoded.intrinsicWidth)
        val clip = WhatsAsset.SOUND.checkedFile(out, "Teste"); assertTrue(clip.length() in 1..256000)
        val player = android.media.MediaPlayer()
        try { player.setDataSource(clip.path); player.prepare(); assertTrue(player.duration in 300..550) } finally { player.release() }
    }

    @Test fun onlyExplicitlyPublishedValidPacksAreAvailable() {
        var pack = Pack(name="Bichos", author="Ana", animated=false)
        for (i in 1..3) {
            val p = drawing(i); pack = store.save(p, p.work.initial, pack) {}.packs.single()
            if (i < 3) assertTrue(runCatching { store.publish(pack) }.isFailure)
        }
        assertTrue(published(app).isEmpty())
        val offer = store.stagePublication(pack)
        assertTrue(store.load().sent.isEmpty())
        val provider = StickerProvider().apply { attachInfo(app, app.packageManager.resolveContentProvider("${app.packageName}.stickers", 0)!!) }
        val base = "content://${app.packageName}.stickers"
        provider.query(Uri.parse("$base/stickers/${pack.id}"), null, null, null, null)!!.use { cursor ->
            assertEquals(3, cursor.count); cursor.getColumnIndexOrThrow("sticker_sound_file_name")
            assertTrue(cursor.moveToFirst()); val file = cursor.getString(cursor.getColumnIndexOrThrow("sticker_file_name"))
            provider.openAssetFile(Uri.parse("$base/stickers_asset/${pack.id}/$file"), "r")!!.use { handle ->
                assertTrue(handle.createInputStream().use { it.readBytes() }.size in 1..100000)
            }
        }
        val source = Uri.parse("$base/stickers_asset/${pack.id}/source")
        assertNull(runCatching { provider.openAssetFile(source, "r") }.getOrNull())
        val meta = Uri.parse("$base/metadata/${pack.id}")
        fun title() = provider.query(meta, null, null, null, null)!!.use {
            if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow("sticker_pack_name")) else null
        }
        store.cancelPublication(offer); assertNull(title())
        store.confirmPublication(store.stagePublication(pack))
        val revised = store.update(pack.copy(name="Outro")).packs.single()
        val update = store.stagePublication(revised); assertEquals("Outro", title())
        val request = WhatsRequest(update, android.content.Intent(), store)
        request.launch { throw android.content.ActivityNotFoundException() }
        assertEquals("Bichos", title())
        store.unpublish(pack.id); assertNull(title())
    }
}
