package com.captainivy.ebookreader.ui.reader.layout

import android.graphics.Bitmap
import android.graphics.Canvas
import ru.noties.jlatexmath.JLatexMathDrawable
import kotlin.math.max

/**
 * 把 LaTeX 公式渲染为位图（JLaTeXMath 本地排版，不依赖 WebView / 网络）。
 *
 * 排版在后台线程完成，翻页阶段只绘制缓存好的 bitmap。
 * 渲染失败（LaTeX 语法错误等）返回 null，由调用方回退为源码文本。
 */
class LatexMathRenderer(private val maxCache: Int = DEFAULT_MAX_CACHE) {

    private val cache = object : LinkedHashMap<String, Bitmap?>(maxCache, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap?>): Boolean =
            size > maxCache
    }

    fun render(latex: String, textSizePx: Float, color: Int, maxWidth: Int = 0): Bitmap? {
        if (latex.isBlank()) return null
        val size = textSizePx.coerceAtLeast(1f)
        val key = "${size.toInt()}|$color|$maxWidth|$latex"
        synchronized(cache) {
            if (cache.containsKey(key)) return cache[key]
        }

        val bitmap = try {
            val padding = max(1, (size * 0.04f).toInt())
            val drawable = JLatexMathDrawable.builder(latex)
                .textSize(size)
                .color(color)
                .padding(padding)
                .build()
            val intrinsicWidth = drawable.intrinsicWidth.coerceAtLeast(1)
            val intrinsicHeight = drawable.intrinsicHeight.coerceAtLeast(1)
            // 超宽公式先缩小，避免占用过多内存或溢出页面。
            val scale = if (maxWidth > 0) {
                minOf(1f, maxWidth.toFloat() / intrinsicWidth)
            } else {
                1f
            }
            val width = (intrinsicWidth * scale).toInt().coerceAtLeast(1)
            val height = (intrinsicHeight * scale).toInt().coerceAtLeast(1)
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bmp ->
                val canvas = Canvas(bmp)
                canvas.scale(scale, scale)
                drawable.setBounds(0, 0, intrinsicWidth, intrinsicHeight)
                drawable.draw(canvas)
            }
        } catch (_: Throwable) {
            null
        }

        synchronized(cache) {
            cache[key] = bitmap
        }
        return bitmap
    }

    private companion object {
        const val DEFAULT_MAX_CACHE = 96
    }
}
