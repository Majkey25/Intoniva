#include <jni.h>
#include <stdlib.h>
#include "intoniva.h"

#define DSP(method) JNIEXPORT jboolean JNICALL Java_com_tuneitall_tuner_audio_BloodDsp_##method
#define LENGTH(a) (*env)->GetArrayLength(env, a)
#define FAILED() (*env)->ExceptionCheck(env)

// All outputs are staged. A rejected call or cancellation can never leave a
// partially transformed input for Kotlin to use on the fallback path.
DSP(transform)(JNIEnv *env, jobject self, jdoubleArray real, jdoubleArray imaginary,
               jdoubleArray twiddles, jobject checkpoint) {
    (void)self;
    const jsize n = LENGTH(real), count = LENGTH(twiddles);
    if (n < 4 || n > 65536 || n != LENGTH(imaginary) || count > 2 * n) return JNI_FALSE;
    jclass cls = (*env)->GetObjectClass(env, checkpoint);
    if (!cls) return JNI_FALSE;
    jmethodID run = (*env)->GetMethodID(env, cls, "run", "()V");
    if (!run) return JNI_FALSE;
    double *re = malloc((size_t)(2 * n + count) * sizeof(double));
    if (!re) return JNI_FALSE;
    double *im = re + n, *table = im + n;
    jboolean success = JNI_FALSE;
    (*env)->GetDoubleArrayRegion(env, real, 0, n, re);
    if (FAILED()) goto done;
    (*env)->GetDoubleArrayRegion(env, imaginary, 0, n, im);
    if (FAILED()) goto done;
    (*env)->GetDoubleArrayRegion(env, twiddles, 0, count, table);
    if (FAILED()) goto done;
    int q = intoniva_prepare(re, n, im, n);
    if (q <= 0 || blood_last_trap_code() || count != 2 * (n - q)) goto done;
    int base = 0;
    for (; q < n; q *= 4) {
        for (int start = 0; start < n/4; start += 256) {
            (*env)->CallVoidMethod(env, checkpoint, run);
            if (FAILED()) goto done;
            const int end = start + 256 < n/4 ? start + 256 : n/4;
            if (!intoniva_stage(re, n, im, n, table, count, q, base, start, end) || blood_last_trap_code()) goto done;
        }
        base += q * 6;
    }
    (*env)->SetDoubleArrayRegion(env, real, 0, n, re);
    if (FAILED()) goto done;
    (*env)->SetDoubleArrayRegion(env, imaginary, 0, n, im);
    success = !FAILED();
done:
    free(re);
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
