package com.tuneitall.tuner.audio

import android.os.Build
import android.os.Process

/** Stateless calls. A false result leaves the inputs intact for the Kotlin implementation. */
internal object BloodDsp {
    val available = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
        Process.is64Bit() && Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a" && load()

    private fun load(): Boolean = try {
        System.loadLibrary("intoniva_jni")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    external fun transform(
        real: DoubleArray,
        imaginary: DoubleArray,
        twiddles: DoubleArray,
        checkpoint: Runnable,
    ): Boolean

    external fun difference(
        samples: DoubleArray,
        start: Int,
        maxLag: Int,
        output: DoubleArray,
        size: Int,
        twiddles: DoubleArray?,
    ): Boolean

    external fun harmony(
        notes: FloatArray,
        weight: Float,
        harmonics: FloatArray,
        chroma: FloatArray,
        bass: FloatArray,
    ): Boolean

    external fun scores(
        chroma: FloatArray,
        bass: FloatArray,
        heard: Int,
        templates: IntArray,
        output: DoubleArray,
    ): Boolean
}
