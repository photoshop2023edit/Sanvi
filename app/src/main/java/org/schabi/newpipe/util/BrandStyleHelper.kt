package org.schabi.newpipe.util

import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.view.View
import android.widget.TextView

/**
 * Presentation-only helper that applies the SS Sanvi Music champagne-gold wordmark gradient.
 */
object BrandStyleHelper {
    @JvmStatic
    fun applyWordmarkGradient(textView: TextView?) {
        textView ?: return
        val applyShader = {
            val width = textView.width.toFloat()
            if (width > 0f) {
                val colors = intArrayOf(
                    Color.parseColor("#FFE08C"),
                    Color.parseColor("#F5B942"),
                    Color.parseColor("#D99A2B")
                )
                val shader = LinearGradient(
                    0f, 0f, width, textView.textSize * 0.35f,
                    colors, floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
                textView.paint.shader = shader
                textView.invalidate()
            }
        }
        textView.post { applyShader() }
        textView.addOnLayoutChangeListener { _: View, left, _, right, _, oldLeft, _, oldRight, _ ->
            if ((right - left) != (oldRight - oldLeft)) {
                applyShader()
            }
        }
    }
}
