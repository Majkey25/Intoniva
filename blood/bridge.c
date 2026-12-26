#include <jni.h>
#include <stdlib.h>
#include "intoniva.h"

#define DSP(method) JNIEXPORT jboolean JNICALL Java_com_tuneitall_tuner_audio_BloodDsp_##method
#define LENGTH(a) (*env)->GetArrayLength(env, a)
#define FAILED() (*env)->ExceptionCheck(env)

// The cancellation callback observes the same in-place progress as the Kotlin FFT.
// Use regular JNI array access, never a critical region across a Java callback.
DSP(transform)(JNIEnv *env, jobject self, jdoubleArray real, jdoubleArray imaginary,
               jdoubleArray twiddles, jobject checkpoint) {
    (void)self;
    const jsize n = LENGTH(real), count = LENGTH(twiddles);
    if (n < 4 || n > 65536 || (n & (n - 1)) || n != LENGTH(imaginary) ||
        (*env)->IsSameObject(env, real, imaginary)) return JNI_FALSE;
    int first = n;
    while (first > 2) first >>= 2;
    if (count != 2 * (n - first)) return JNI_FALSE;
    jclass cls = (*env)->GetObjectClass(env, checkpoint);
    if (!cls) return JNI_FALSE;
    jmethodID run = (*env)->GetMethodID(env, cls, "run", "()V");
    if (!run) return JNI_FALSE;
    jboolean copiedRe, copiedIm, success = JNI_FALSE;
    jdouble *re = (*env)->GetDoubleArrayElements(env, real, &copiedRe);
    if (!re) return JNI_FALSE;
    jdouble *im = (*env)->GetDoubleArrayElements(env, imaginary, &copiedIm);
    jdouble *table = im ? (*env)->GetDoubleArrayElements(env, twiddles, NULL) : NULL;
    if (!table) goto done;

    int q = intoniva_prepare(re, n, im, n);
    if (q != first || blood_last_trap_code()) goto failed;
    int base = 0;
    for (; q < n; q *= 4) {
        for (int start = 0; start < n/4; start += 256) {
            if (copiedRe) (*env)->SetDoubleArrayRegion(env, real, 0, n, re);
            if (FAILED()) goto done;
            if (copiedIm) (*env)->SetDoubleArrayRegion(env, imaginary, 0, n, im);
            if (FAILED()) goto done;
            (*env)->CallVoidMethod(env, checkpoint, run);
            if (FAILED()) goto done;
            const int end = start + 256 < n/4 ? start + 256 : n/4;
            if (!intoniva_stage(re, n, im, n, table, count, q, base, start, end) || blood_last_trap_code()) goto failed;
        }
        base += q * 6;
    }
    success = JNI_TRUE;
    goto done;
failed:
    // The input has changed. Retrying the transform on it would corrupt analysis.
    cls = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (cls) (*env)->ThrowNew(env, cls, "Native FFT failed during a transform");
done:
    if (table) (*env)->ReleaseDoubleArrayElements(env, twiddles, table, JNI_ABORT);
    if (im) (*env)->ReleaseDoubleArrayElements(env, imaginary, im, 0);
    (*env)->ReleaseDoubleArrayElements(env, real, re, 0);
    return success;
}

DSP(difference)(JNIEnv *env, jobject self, jdoubleArray samples, jint start, jint maxLag,
                jdoubleArray difference, jint size, jdoubleArray twiddles) {
    (void)self;
    if (start < 0 || start >= LENGTH(samples) || maxLag < 1 || maxLag >= LENGTH(difference)) return JNI_FALSE;
    const jsize count = LENGTH(samples) - start;
    const jsize tableSize = twiddles ? LENGTH(twiddles) : 0;
    if (count > 65536 || maxLag > count / 2 || size < 0 || size > 65536 || tableSize > size * 2) return JNI_FALSE;
    double *input = malloc((size_t)(count + maxLag + 1 + size * 2 + tableSize) * sizeof(double));
    if (!input) return JNI_FALSE;
    double *out = input + count, *re = out + maxLag + 1, *im = re + size, *table = im + size;
    jboolean success = JNI_FALSE;
    (*env)->GetDoubleArrayRegion(env, samples, start, count, input);
    if (FAILED()) goto done;
    if (tableSize) {
        (*env)->GetDoubleArrayRegion(env, twiddles, 0, tableSize, table);
        if (FAILED()) goto done;
    }
    if (!intoniva_difference(input, count, out, maxLag + 1, re, size, im, size, table, tableSize) ||
        blood_last_trap_code()) goto done;
    (*env)->SetDoubleArrayRegion(env, difference, 0, maxLag + 1, out);
    success = !FAILED();
done:
    free(input);
    return success;
}

DSP(harmony)(JNIEnv *env, jobject self, jfloatArray notes, jfloat weight, jfloatArray harmonics,
             jfloatArray chroma, jfloatArray bass) {
    (void)self;
    if (LENGTH(notes) != 88 || LENGTH(harmonics) != 88 || LENGTH(chroma) != 12 || LENGTH(bass) != 12)
        return JNI_FALSE;
    float in[88], out[88], chord[12], low[12];
    (*env)->GetFloatArrayRegion(env, notes, 0, 88, in);
    if (FAILED() || !intoniva_harmony(in, 88, weight, out, 88, chord, 12, low, 12) || blood_last_trap_code())
        return JNI_FALSE;
    (*env)->SetFloatArrayRegion(env, harmonics, 0, 88, out);
    if (FAILED()) return JNI_FALSE;
    (*env)->SetFloatArrayRegion(env, chroma, 0, 12, chord);
    if (FAILED()) return JNI_FALSE;
    (*env)->SetFloatArrayRegion(env, bass, 0, 12, low);
    return !FAILED();
}

DSP(scores)(JNIEnv *env, jobject self, jfloatArray chroma, jfloatArray bass, jint heard,
            jintArray templates, jdoubleArray scores) {
    (void)self;
    const jsize count = LENGTH(scores);
    if (count > 256 || LENGTH(templates) != count * 4 || LENGTH(chroma) != 12 || LENGTH(bass) != 12)
        return JNI_FALSE;
    float chord[12], low[12];
    jint bank[256 * 4];
    double out[256];
    (*env)->GetFloatArrayRegion(env, chroma, 0, 12, chord);
    if (FAILED()) return JNI_FALSE;
    (*env)->GetFloatArrayRegion(env, bass, 0, 12, low);
    if (FAILED()) return JNI_FALSE;
    (*env)->GetIntArrayRegion(env, templates, 0, count * 4, bank);
    if (FAILED() || !intoniva_scores(chord, 12, low, 12, heard, (const uint32_t *)bank, count * 4, out, count) ||
        blood_last_trap_code()) return JNI_FALSE;
    (*env)->SetDoubleArrayRegion(env, scores, 0, count, out);
    return !FAILED();
}
