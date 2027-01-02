/* SPDX-License-Identifier: MPL-2.0 */
/* The mirror's core for Java (Android, and the app's tests on a computer): ../shared's NativeMirror.kt. Each edition is a
 * library of its own with these same functions, which go by the table they are given (api.h), so it does not matter
 * whose are found first */
#include <jni.h>
#include "core/api.h"
#define FN(type, name) JNIEXPORT type JNICALL Java_com_gabrii_spool8_mirror_NativeMirror_##name
#define CORE(at) ((const mir_core_t *)(intptr_t)(at))

#if FM1B_CARDS
FN(jlong, card)(JNIEnv *e, jclass c) { return (void)e, (void)c, (jlong)(intptr_t)&mir_card; }
#else
FN(jlong, standard)(JNIEnv *e, jclass c) { return (void)e, (void)c, (jlong)(intptr_t)&mir_std; }
#endif
FN(jint, build)(JNIEnv *e, jclass c, jlong at) { return (void)e, (void)c, CORE(at)->build; }
FN(void, reset)(JNIEnv *e, jclass c, jlong at) { (void)e, (void)c, CORE(at)->reset(); }
FN(jint, feed)(JNIEnv *e, jclass c, jlong at, jint msg, jbyteArray body)
{
    jbyte b[256];
    jsize n = (*e)->GetArrayLength(e, body);
    n = n < (jsize)sizeof b ? n : (jsize)sizeof b;
    (*e)->GetByteArrayRegion(e, body, 0, n, b);
    return (void)c, CORE(at)->feed(msg, (const uint8_t *)b, n);
}
FN(jint, frame)(JNIEnv *e, jclass c, jlong at, jint ms, jshortArray list)
{
    const jint n = CORE(at)->frame((uint32_t)ms);
    if (n > 0 && n <= (*e)->GetArrayLength(e, list))
        (*e)->SetShortArrayRegion(e, list, 0, n, CORE(at)->list());
    return (void)c, n;
}
FN(jint, ask)(JNIEnv *e, jclass c, jlong at, jbyteArray out)
{
    uint8_t b[16];
    const jint n = CORE(at)->ask(b);
    (*e)->SetByteArrayRegion(e, out, 0, n, (const jbyte *)b);
    return (void)c, n;
}
FN(jint, sample)(JNIEnv *e, jclass c, jlong at, jint page, jbyteArray theme)
{
    jbyte b[48] = {0};
    const jsize n = (*e)->GetArrayLength(e, theme);
    (*e)->GetByteArrayRegion(e, theme, 0, n < (jsize)sizeof b ? n : (jsize)sizeof b, b);
    return (void)c, CORE(at)->sample(page, (const uint8_t *)b);
}
FN(jint, waits)(JNIEnv *e, jclass c, jlong at) { return (void)e, (void)c, CORE(at)->waits(); }
