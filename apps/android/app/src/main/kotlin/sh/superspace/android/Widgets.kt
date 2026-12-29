package sh.superspace.android

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** One scrolling column, for the app's few screens of its own. */
open class ColumnView(context: Context) : ScrollView(context) {
    private val dp = resources.displayMetrics.density
    private val ink = context.getColor(R.color.ink)
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(28), px(28), px(28), px(28))
    }

    init {
        isFillViewport = true
        setBackgroundColor(context.getColor(R.color.background))
        addView(column)
    }

    protected fun add(view: View, top: Int) = column.addView(
        view,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = px(top) },
    )

    protected fun px(value: Int) = (value * dp).toInt()

    protected fun title() = text(26f, ink).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    protected fun heading() = text(18f, ink).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    protected fun note() = text(15f, context.getColor(R.color.muted))

    private fun text(size: Float, color: Int) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        setLineSpacing(0f, 1.15f)
    }

    protected fun button(filled: Boolean) = Button(context).apply {
        isAllCaps = false
        textSize = 16f
        minHeight = px(50)
        stateListAnimator = null
        background = GradientDrawable().apply {
            cornerRadius = 25 * dp
            if (filled) setColor(ink) else setStroke(px(1), context.getColor(R.color.muted))
        }
        setTextColor(ColorStateList.valueOf(if (filled) context.getColor(R.color.on_ink) else ink))
    }
}

fun View.show(visible: Boolean) {
    visibility = if (visible) View.VISIBLE else View.GONE
}
