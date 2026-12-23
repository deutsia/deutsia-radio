package com.opensource.i2pradio.ui.shell

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout

/**
 * What stands beside the pane of the radio. The pane takes its room first, and while a window
 * changes its size it is measured before the activity is made anew for it. Next to nothing can be
 * left then. That moment is cut off at the side instead of pressing the places together.
 */
class PlacesColumn(context: Context, attributes: AttributeSet?) : LinearLayout(context, attributes) {
    /** In pixels. */
    var leastWidth = 0
        set(value) {
            field = value
            requestLayout()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(leastWidth)
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.getMode(widthMeasureSpec)), heightMeasureSpec)
    }
}
