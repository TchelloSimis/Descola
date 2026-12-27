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
    for (int y = 0; y < 512; ++y) {
        const uint8_t *alpha = pixels + y * info.stride + 3;
        int x = 0;
        while (x < 512 && !alpha[x * 4]) ++x;
        if (x == 512) continue;
        if (x < x0) x0 = x;
        if (y < y0) y0 = y;
        y1 = y + 1;
        x = 511;
        while (!alpha[x * 4]) --x;
        if (x >= x1) x1 = x + 1;
    }
    if (y1 == 0) { x0 = y0 = 0; x1 = y1 = 2; }
    x0 &= ~1; y0 &= ~1;
    origin[0] = x0 / 2; origin[1] = y0 / 2;
    pic->width = x1 - x0; pic->height = y1 - y0;
    uint8_t *rgba = malloc(4 * pic->width * pic->height);
    if (rgba) {
        for (int y = y0; y < y1; ++y) {
            const uint8_t *src = pixels + y * info.stride + x0 * 4;
            uint8_t *dst = rgba + (y - y0) * pic->width * 4;
            memcpy(dst, src, pic->width * 4);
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
    if (!WebPEncode(&config, &pic) || out.size < 20 || out.size > 2097152) goto done;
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
