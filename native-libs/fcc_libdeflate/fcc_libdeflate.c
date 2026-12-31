#include <jni.h>
#include <string.h>
#include "libdeflate.h"

JNIEXPORT jlong JNICALL Java_com_aschers_fastchunkcodec_LibDeflateBridge_allocCompressor(JNIEnv *env, jclass cls, jint level) {
    (void)env; (void)cls;
    struct libdeflate_compressor *c = libdeflate_alloc_compressor((int)level);
    return (jlong)(intptr_t)c;
}

JNIEXPORT void JNICALL Java_com_aschers_fastchunkcodec_LibDeflateBridge_freeCompressor(JNIEnv *env, jclass cls, jlong ptr) {
    (void)env; (void)cls;
    if (ptr) libdeflate_free_compressor((struct libdeflate_compressor *)(intptr_t)ptr);
}

JNIEXPORT jint JNICALL Java_com_aschers_fastchunkcodec_LibDeflateBridge_zlibCompressBound(JNIEnv *env, jclass cls, jlong ptr, jint inLen) {
    (void)env; (void)cls;
    if (!ptr) return 0;
    return (jint)libdeflate_zlib_compress_bound((struct libdeflate_compressor *)(intptr_t)ptr, (size_t)inLen);
}

JNIEXPORT jint JNICALL Java_com_aschers_fastchunkcodec_LibDeflateBridge_zlibCompress(JNIEnv *env, jclass cls, jlong ptr, jbyteArray in, jint off, jint inLen, jbyteArray out, jint outOff, jint outAvail) {
    (void)cls;
    if (!ptr || !in || !out) return 0;
    jbyte *src = (*env)->GetPrimitiveArrayCritical(env, in, NULL);
    jbyte *dst = (*env)->GetPrimitiveArrayCritical(env, out, NULL);
    size_t ret = 0;
    if (src && dst) {
        ret = libdeflate_zlib_compress((struct libdeflate_compressor *)(intptr_t)ptr, src + off, (size_t)inLen, dst + outOff, (size_t)outAvail);
    }
    if (dst) (*env)->ReleasePrimitiveArrayCritical(env, out, dst, 0);
    if (src) (*env)->ReleasePrimitiveArrayCritical(env, in, src, JNI_ABORT);
    return (jint)ret;
}
