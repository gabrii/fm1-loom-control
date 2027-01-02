/* SPDX-License-Identifier: MPL-2.0 */
/* wcore.h for Java (Android, and the app's tests on a computer): ../../shared's NativeWasm */
#include <jni.h>
#include "wcore.h"
#define FN(type, name) JNIEXPORT type JNICALL Java_com_gabrii_spool8_mirror_NativeWasm_##name
#define CORE(at) ((wcore_t *)(intptr_t)(at))

FN(jlong, open)(JNIEnv *e, jclass c, jbyteArray file)
{
    const jsize n = (*e)->GetArrayLength(e, file);
    jbyte *const b = (*e)->GetByteArrayElements(e, file, 0);
    wcore_t *const w = b ? wcore_open((const uint8_t *)b, (size_t)n) : 0;
    if (b)
        (*e)->ReleaseByteArrayElements(e, file, b, JNI_ABORT);
    return (void)c, (jlong)(intptr_t)w;
}
FN(void, close)(JNIEnv *e, jclass c, jlong at) { (void)e, (void)c, wcore_close(CORE(at)); }
FN(void, reset)(JNIEnv *e, jclass c, jlong at) { (void)e, (void)c, wcore_reset(CORE(at)); }
FN(jint, feed)(JNIEnv *e, jclass c, jlong at, jint msg, jbyteArray body)
{
    jbyte b[256];
    jsize n = (*e)->GetArrayLength(e, body);
    n = n < (jsize)sizeof b ? n : (jsize)sizeof b;
    (*e)->GetByteArrayRegion(e, body, 0, n, b);
    return (void)c, wcore_feed(CORE(at), msg, (const uint8_t *)b, n);
}
FN(jint, frame)(JNIEnv *e, jclass c, jlong at, jint ms, jshortArray list)
{
    const int16_t *words = 0;
    const jint n = wcore_frame(CORE(at), (uint32_t)ms, &words);
    if (n > 0 && n <= (*e)->GetArrayLength(e, list))
        (*e)->SetShortArrayRegion(e, list, 0, n, words);
    return (void)c, n;
}
FN(jint, ask)(JNIEnv *e, jclass c, jlong at, jbyteArray out)
{
    uint8_t b[16];
    const jint n = wcore_ask(CORE(at), b);
    if (n > 0)
        (*e)->SetByteArrayRegion(e, out, 0, n, (const jbyte *)b);
    return (void)c, n;
}
FN(jint, waits)(JNIEnv *e, jclass c, jlong at) { return (void)e, (void)c, wcore_waits(CORE(at)); }
