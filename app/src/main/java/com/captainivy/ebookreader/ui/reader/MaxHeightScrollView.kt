package com.captainivy.ebookreader.ui.reader

import android.content.Context
import android.util.AttributeSet
import android.widget.ScrollView

/** 限制最大高度的 ScrollView，用于同窗口底部面板，避免长内容超出屏幕。 */
class MaxHeightScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ScrollView(context, attrs) {

    var maxHeight: Int = Int.MAX_VALUE

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val limit = if (maxHeight == Int.MAX_VALUE) {
            heightMeasureSpec
        } else {
            MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST)
        }
        super.onMeasure(widthMeasureSpec, limit)
    }
}
