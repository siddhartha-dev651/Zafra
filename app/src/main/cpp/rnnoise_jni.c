#include <jni.h>
#include <stddef.h>
#include <stdint.h>
#include "rnnoise.h"

JNIEXPORT jlong JNICALL Java_com_family_zafra_RNNoise_create(JNIEnv *env, jobject self) {
    return (jlong)(intptr_t)rnnoise_create(NULL);
}
JNIEXPORT void JNICALL Java_com_family_zafra_RNNoise_destroy(JNIEnv *env, jobject self, jlong handle) {
    rnnoise_destroy((DenoiseState *)(intptr_t)handle);
}
JNIEXPORT jfloat JNICALL Java_com_family_zafra_RNNoise_process(JNIEnv *env, jobject self, jlong handle, jfloatArray frame) {
    float buffer[480];
    (*env)->GetFloatArrayRegion(env, frame, 0, 480, buffer);
    float vad = rnnoise_process_frame((DenoiseState *)(intptr_t)handle, buffer, buffer);
    (*env)->SetFloatArrayRegion(env, frame, 0, 480, buffer);
    return vad;
}
