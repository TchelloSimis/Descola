#include <android/bitmap.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <webp/encode.h>

// Compress an independent rectangle. The muxer clears the preceding frame so
// even a skipped or completely transparent sample leaves no stale pixels.
static int import(JNIEnv *env, jobject bitmap, WebPPicture *pic, uint8_t origin[2]) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != 0 ||
        info.width != 512 || info.height != 512 || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return 0;
    void *data;
    if (AndroidBitmap_lockPixels(env, bitmap, &data) != 0) return 0;
    const uint8_t *pixels = data;
    int x0 = 512, y0 = 512, x1 = 0, y1 = 0;
    uint8_t partial[512] = {0};
    int needs_copy = 0;
    for (int y = 0; y < 512; ++y) {
        const uint8_t *alpha = pixels + y * info.stride + 3;
        int left = 0, right = 511;
        while (left < 512 && !alpha[left * 4]) ++left;
        if (left == 512) continue;
        while (!alpha[right * 4]) --right;
        if (left < x0) x0 = left;
        if (right >= x1) x1 = right + 1;
        if (y < y0) y0 = y;
        y1 = y + 1;
        // Only fractional alpha needs unpremultiplication. Keep this scan branchless.
        int soft = 0;
        for (int x = left; x <= right; ++x) {
            int a = alpha[x * 4];
            soft |= (a != 0) & (a != 255);
        }
        partial[y] = soft;
        needs_copy |= soft;
    }
    if (y1 == 0) { x0 = y0 = 0; x1 = y1 = 2; }
    x0 &= ~1; y0 &= ~1;
    origin[0] = x0 / 2; origin[1] = y0 / 2;
    pic->width = x1 - x0; pic->height = y1 - y0;
    if (!needs_copy) {
        int ok = WebPPictureImportRGBA(pic, pixels + y0 * info.stride + x0 * 4, info.stride);
        AndroidBitmap_unlockPixels(env, bitmap);
        return ok;
    }
    uint8_t *rgba = malloc(4 * pic->width * pic->height);
    if (rgba) {
        for (int y = y0; y < y1; ++y) {
            const uint8_t *src = pixels + y * info.stride + x0 * 4;
            uint8_t *dst = rgba + (y - y0) * pic->width * 4;
            memcpy(dst, src, pic->width * 4);
            if (!partial[y]) continue;
            // Android software bitmaps are premultiplied; WebP expects straight RGB.
            for (int x = 0; x < pic->width; ++x, dst += 4) {
                int a = dst[3];
                if (a > 0 && a < 255) {
                    for (int c = 0; c < 3; ++c) dst[c] = (dst[c] * 255 + a / 2) / a;
                }
            }
        }
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    int ok = rgba && WebPPictureImportRGBA(pic, rgba, 4 * pic->width);
    free(rgba);
    return ok;
}

// In lossy WebP the ALPH stream is independent of VP8. With fixed filtering and
// compression, libwebp uses method and alpha_quality, not the colour quality.
// Check the complete alpha plane *after* rescaling. Each short-lived export
// worker holds at most one plane and one small RIFF/VP8X/ALPH prefix.
static int encode_frame(const WebPConfig *config, WebPPicture *pic, WebPMemoryWriter *out) {
    static _Thread_local struct {
        int width, height, method, quality;
        size_t size;
        uint8_t plane[512 * 512], prefix[8192];
    } last;
    const int w = pic->width, h = pic->height;
    if (!pic->a || pic->a_stride != w || w < 1 || w > 512 || h < 1 || h > 512)
        return WebPEncode(config, pic);
    const size_t pixels = (size_t)w * h;
    if (last.size && last.width == w && last.height == h && last.method == config->method &&
        last.quality == config->alpha_quality && !memcmp(last.plane, pic->a, pixels)) {
        // Preserve WebPEncode's YUV cleanup before detaching alpha. The allocation
        // still belongs to pic and is released by WebPPictureFree.
        WebPCleanupTransparentArea(pic);
        pic->a = NULL;
        pic->colorspace = WEBP_YUV420;
        // Reserve all but the 12 bytes the opaque encoder writes for RIFF/WEBP.
        if (!WebPMemoryWrite(last.prefix, last.size - 12, pic) || !WebPEncode(config, pic) ||
            out->size < last.size + 8 || memcmp(out->mem + last.size, "VP8 ", 4)) return 0;
        memcpy(out->mem, last.prefix, last.size);
        for (int i = 0; i < 4; ++i) out->mem[4 + i] = (out->size - 8) >> (8 * i);
        return 1;
    }
    if (!WebPEncode(config, pic)) return 0;
    // Cache only libwebp's standard VP8X (18 bytes), ALPH, VP8 layout.
    const uint8_t *data = out->mem;
    if (out->size >= 38 && !memcmp(data + 12, "VP8X", 4) && !memcmp(data + 30, "ALPH", 4)) {
        const size_t len = data[34] | (data[35] << 8) | (data[36] << 16) | ((size_t)data[37] << 24);
        if (len > sizeof(last.prefix) - 38) return 1;
        const size_t size = 38 + len + (len & 1);
        if (size + 8 <= out->size && !memcmp(data + size, "VP8 ", 4)) {
            last.width = w; last.height = h;
            last.method = config->method; last.quality = config->alpha_quality;
            memcpy(last.plane, pic->a, pixels);
            memcpy(last.prefix, data, size);
            last.size = size;
        }
    }
    return 1;
}

JNIEXPORT jbyteArray JNICALL
Java_com_tchello_descola_Webp_encodePatch(JNIEnv *env, jobject self, jobject bitmap,
                                          jint quality, jint detail, jint alphaQuality) {
    WebPConfig config;
    WebPPicture pic;
    if (!WebPConfigInit(&config) || !WebPPictureInit(&pic)) return NULL;
    config.quality = (float)quality;
    // Spend more search effort at low bit rates before reducing spatial detail.
    config.method = quality <= 15 ? 3 : 2;
    config.alpha_quality = alphaQuality;
    config.alpha_filtering = 0;
    if (!WebPValidateConfig(&config) || detail < 32 || detail > 512) return NULL;
    WebPMemoryWriter out;
    WebPMemoryWriterInit(&out);
    pic.writer = WebPMemoryWrite;
    pic.custom_ptr = &out;
    jbyteArray result = NULL;
    uint8_t header[6];
    if (!import(env, bitmap, &pic, header)) goto done;
    const int w = pic.width, h = pic.height;
    if (detail != 512 && (!WebPPictureRescale(&pic, (w * detail + 511) / 512, (h * detail + 511) / 512) ||
                          !WebPPictureRescale(&pic, w, h))) goto done;
    if (!encode_frame(&config, &pic, &out) || out.size < 20 || out.size > 2097152) goto done;
    header[2] = w & 255; header[3] = w >> 8;
    header[4] = h & 255; header[5] = h >> 8;
    // The RIFF wrapper is removed by the Kotlin muxer after it validates the chunks.
    result = (*env)->NewByteArray(env, (jsize)out.size + 6);
    if (result) {
        (*env)->SetByteArrayRegion(env, result, 0, 6, (const jbyte *)header);
        (*env)->SetByteArrayRegion(env, result, 6, (jsize)out.size, (const jbyte *)out.mem);
    }
done:
    WebPPictureFree(&pic);
    WebPMemoryWriterClear(&out);
    return result;
}
