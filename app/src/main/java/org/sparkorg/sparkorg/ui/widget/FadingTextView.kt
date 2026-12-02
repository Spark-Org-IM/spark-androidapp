package org.sparkorg.sparkorg.ui.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView

/**
 * A TextView whose right edge fades out when [setFadeEnabled] is on.
 *
 * Used by the drawer's user name: a name that cannot be wrapped into at most
 * three lines is shown on one line and the truncated tail fades to the
 * background instead of ending in a hard ellipsis.
 */
class FadingTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle
) : AppCompatTextView(context, attrs, defStyleAttr) {

    private var fadeEnabled = false
    private val fadeWidthPx = 24f * resources.displayMetrics.density

    /** Enables or disables the right-edge fade. */
    fun setFadeEnabled(enabled: Boolean) {
        if (fadeEnabled == enabled) return
        fadeEnabled = enabled
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (fadeEnabled && width > 0) {
            val start = (width - fadeWidthPx).coerceAtLeast(0f)
            paint.shader = LinearGradient(
                start,
                0f,
                width.toFloat(),
                0f,
                intArrayOf(currentTextColor, Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            paint.shader = null
        }
        super.onDraw(canvas)
        // The shader is a draw-time effect only; do not leak it into later
        // measurements or invalidations.
        paint.shader = null
    }
}
