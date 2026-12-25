/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Original Java implementation: Copyright (C) 2013–2026 Mark Harman
 * Kotlin conversion & development: Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera.preview.analysis

import android.graphics.Bitmap
import com.hightechif.openkamera.processing.JavaImageFunctionsHDR
import com.hightechif.openkamera.processing.JavaImageProcessing

/**
 * Encapsulates histogram computation across RGB, Luminance, Value, Intensity, and Lightness modes.
 */
object HistogramProcessor {

    fun computeHistogram(
        bitmap: Bitmap,
        type: HistogramType
    ): IntArray {
        val javaType = when (type) {
            HistogramType.HISTOGRAM_TYPE_RGB -> JavaImageFunctionsHDR.ComputeHistogramApplyFunction.Type.TYPE_RGB
            HistogramType.HISTOGRAM_TYPE_LUMINANCE -> JavaImageFunctionsHDR.ComputeHistogramApplyFunction.Type.TYPE_LUMINANCE
            HistogramType.HISTOGRAM_TYPE_VALUE -> JavaImageFunctionsHDR.ComputeHistogramApplyFunction.Type.TYPE_VALUE
            HistogramType.HISTOGRAM_TYPE_INTENSITY -> JavaImageFunctionsHDR.ComputeHistogramApplyFunction.Type.TYPE_INTENSITY
            HistogramType.HISTOGRAM_TYPE_LIGHTNESS -> JavaImageFunctionsHDR.ComputeHistogramApplyFunction.Type.TYPE_LIGHTNESS
        }
        val function = JavaImageFunctionsHDR.ComputeHistogramApplyFunction(javaType)
        JavaImageProcessing.applyFunction(
            function,
            bitmap,
            null,
            0,
            0,
            bitmap.width,
            bitmap.height
        )
        return function.histogram
    }
}
