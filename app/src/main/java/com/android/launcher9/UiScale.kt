package com.android.launcher9

import android.content.Context
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.shape.Shapeable
import kotlin.math.roundToInt

/**
 * Пропорциональное масштабирование `px`-вёрстки с эталона `2000×1200` (CC3 2K)
 * на штатные экраны `1280×720` (CC3/CC2+/SPRO+/K2+) и другие ландшафтные панели.
 *
 * На `2000×1200` (и выше) работает fast-path без каких-либо изменений размеров.
 */
object UiScale {

    const val BASE_W = 2000f
    const val BASE_H = 1200f

    data class Factors(
        val widthPx: Int,
        val heightPx: Int,
        val scaleX: Float,
        val scaleY: Float,
        val uniform: Float,
    ) {
        val needsScale: Boolean get() = uniform < 0.99f
    }

    fun of(context: Context): Factors {
        val dm = context.resources.displayMetrics
        val w = maxOf(dm.widthPixels, dm.heightPixels)
        val h = minOf(dm.widthPixels, dm.heightPixels)
        if (w >= 1800 && h >= 1000) {
            return Factors(w, h, 1f, 1f, 1f)
        }
        val sx = (w / BASE_W).coerceIn(0.35f, 1f)
        val sy = (h / BASE_H).coerceIn(0.35f, 1f)
        return Factors(w, h, sx, sy, minOf(sx, sy))
    }

    fun uniform(context: Context): Float = of(context).uniform

    fun px(context: Context, basePx: Int): Int =
        (basePx * of(context).uniform).roundToInt().coerceAtLeast(if (basePx > 0) 1 else 0)

    fun pxF(context: Context, basePx: Float): Float =
        basePx * of(context).uniform

    fun dim(context: Context, resId: Int): Float =
        context.resources.getDimension(resId) * of(context).uniform

    fun dimPx(context: Context, resId: Int): Int =
        dim(context, resId).roundToInt().coerceAtLeast(1)

    fun scaledPipRectString(context: Context, l: Int, t: Int, r: Int, b: Int): String {
        val f = of(context)
        if (!f.needsScale) return "$l $t $r $b"
        val sl = (l * f.scaleX).roundToInt()
        val st = (t * f.scaleY).roundToInt()
        val sr = (r * f.scaleX).roundToInt()
        val sb = (b * f.scaleY).roundToInt()
        return "$sl $st $sr $sb"
    }

    /**
     * Однократно масштабирует дерево View (размеры, отступы, паддинги, шрифты, скругления,
     * иконки кнопок и толщину прогресс-бара). Повторный вызов для того же View безопасен.
     */
    fun scaleViewTree(context: Context, root: View) {
        val f = of(context)
        if (!f.needsScale) return
        scaleRecursive(root, f)
    }

    private fun scaleRecursive(view: View, f: Factors) {
        if (view.getTag(R.id.tag_ui_scaled) == true) return
        view.setTag(R.id.tag_ui_scaled, true)

        val sx = f.scaleX
        val sy = f.scaleY
        val su = f.uniform

        view.layoutParams?.let { lp ->
            val square = lp.width > 0 && lp.width == lp.height
            if (lp.width > 0) {
                lp.width = (lp.width * if (square) su else sx).roundToInt().coerceAtLeast(1)
            }
            if (lp.height > 0) {
                lp.height = (lp.height * if (square) su else sy).roundToInt().coerceAtLeast(1)
            }
            if (lp is ViewGroup.MarginLayoutParams) {
                lp.leftMargin = (lp.leftMargin * sx).roundToInt()
                lp.rightMargin = (lp.rightMargin * sx).roundToInt()
                lp.topMargin = (lp.topMargin * sy).roundToInt()
                lp.bottomMargin = (lp.bottomMargin * sy).roundToInt()
                if (lp.isMarginRelative) {
                    lp.marginStart = (lp.marginStart * sx).roundToInt()
                    lp.marginEnd = (lp.marginEnd * sx).roundToInt()
                }
            }
            view.layoutParams = lp
        }

        if (view.paddingLeft != 0 || view.paddingTop != 0 ||
            view.paddingRight != 0 || view.paddingBottom != 0
        ) {
            view.setPaddingRelative(
                (view.paddingStart * sx).roundToInt(),
                (view.paddingTop * sy).roundToInt(),
                (view.paddingEnd * sx).roundToInt(),
                (view.paddingBottom * sy).roundToInt(),
            )
        }

        if (view.minimumWidth > 0) {
            view.minimumWidth = (view.minimumWidth * sx).roundToInt().coerceAtLeast(1)
        }
        if (view.minimumHeight > 0) {
            view.minimumHeight = (view.minimumHeight * sy).roundToInt().coerceAtLeast(1)
        }

        when (view) {
            is MaterialButton -> {
                if (view.iconSize > 0) {
                    view.iconSize = (view.iconSize * su).roundToInt().coerceAtLeast(1)
                }
                if (view.iconPadding != 0) {
                    view.iconPadding = (view.iconPadding * su).roundToInt()
                }
                if (view.cornerRadius > 0) {
                    view.cornerRadius = (view.cornerRadius * su).roundToInt().coerceAtLeast(1)
                }
                view.minWidth = (view.minWidth * sx).roundToInt()
                view.minHeight = (view.minHeight * sy).roundToInt()
                view.insetTop = (view.insetTop * sy).roundToInt()
                view.insetBottom = (view.insetBottom * sy).roundToInt()
            }
            is MaterialCardView -> {
                if (view.radius > 0f) {
                    view.radius = view.radius * su
                }
                if (view.cardElevation > 0f) {
                    view.cardElevation = view.cardElevation * su
                }
            }
            is LinearProgressIndicator -> {
                if (view.trackThickness > 0) {
                    view.trackThickness = (view.trackThickness * su).roundToInt().coerceAtLeast(1)
                }
                if (view.trackCornerRadius > 0) {
                    view.trackCornerRadius = (view.trackCornerRadius * su).roundToInt().coerceAtLeast(1)
                }
                if (view.indicatorTrackGapSize > 0) {
                    view.indicatorTrackGapSize = (view.indicatorTrackGapSize * su).roundToInt()
                }
                if (view.wavelengthDeterminate > 0) {
                    view.setWavelength((view.wavelengthDeterminate * su).roundToInt().coerceAtLeast(8))
                }
                if (view.waveAmplitude > 0) {
                    view.waveAmplitude = (view.waveAmplitude * su).roundToInt().coerceAtLeast(1)
                }
                if (view.waveSpeed > 0) {
                    view.waveSpeed = (view.waveSpeed * su).roundToInt().coerceAtLeast(1)
                }
            }
            is Shapeable -> {
                if (view is ImageView) {
                    runCatching {
                        val sam = view.shapeAppearanceModel
                        val dummy = android.graphics.RectF(0f, 0f, 200f, 200f)
                        val r = sam.topLeftCornerSize.getCornerSize(dummy)
                        if (r > 0f && r < 99f) {
                            view.shapeAppearanceModel = sam.toBuilder()
                                .setAllCornerSizes(r * su)
                                .build()
                        }
                    }
                }
            }
        }

        if (view is TextView) {
            if (view.textSize > 0f) {
                view.setTextSize(TypedValue.COMPLEX_UNIT_PX, view.textSize * su)
            }
            // MaterialButton управляет своей иконкой через iconSize / iconPadding и
            // рассчитывает bounds для центрирования внутри updateIconPosition().
            // Повторное масштабирование compoundDrawablesRelative сжимает иконку дважды
            // (su * su) и сбрасывает смещение в (0, 0), ломая центрирование.
            if (view !is MaterialButton) {
                if (view.compoundDrawablePadding != 0) {
                    view.compoundDrawablePadding = (view.compoundDrawablePadding * su).roundToInt()
                }
                val drawables = view.compoundDrawablesRelative
                if (drawables.any { it != null }) {
                    val scaled = drawables.map { d ->
                        d?.mutate()?.also {
                            val bw = if (it.bounds.width() > 0) it.bounds.width() else it.intrinsicWidth
                            val bh = if (it.bounds.height() > 0) it.bounds.height() else it.intrinsicHeight
                            if (bw > 0 && bh > 0) {
                                it.setBounds(
                                    0,
                                    0,
                                    (bw * su).roundToInt().coerceAtLeast(1),
                                    (bh * su).roundToInt().coerceAtLeast(1),
                                )
                            }
                        }
                    }
                    view.setCompoundDrawablesRelative(scaled[0], scaled[1], scaled[2], scaled[3])
                }
            }
        }

        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                scaleRecursive(view.getChildAt(i), f)
            }
        }
    }
}
