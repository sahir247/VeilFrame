package com.veilframe.app.ui.tools

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.veilframe.app.R
import kotlin.math.roundToInt

/** Reusable content for ordinary Tools and PDF cards; the outer card owns click/focus. */
class CatalogueCardContent @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {
    init {
        orientation = VERTICAL
        LayoutInflater.from(context).inflate(R.layout.view_catalogue_card_content, this, true)
        val icon = findViewById<ImageView>(R.id.catalogueContentIcon)
        val title = findViewById<TextView>(R.id.catalogueContentTitle)
        val description = findViewById<TextView>(R.id.catalogueContentDescription)
        val a = context.obtainStyledAttributes(attrs, R.styleable.CatalogueCardContent, defStyleAttr, 0)
        try {
            val compact = a.getBoolean(R.styleable.CatalogueCardContent_vfCatalogueCompact, false)
            val padding = dp(if (compact) 10 else 14)
            setPadding(padding, padding, padding, padding)
            icon.setImageResource(a.getResourceId(R.styleable.CatalogueCardContent_vfCatalogueIcon, 0))
            icon.layoutParams = icon.layoutParams.apply {
                width = dp(if (compact) 24 else 28)
                height = width
            }
            title.text = a.getText(R.styleable.CatalogueCardContent_vfCatalogueTitle)
            title.textSize = if (compact) 13f else 14f
            (title.layoutParams as LinearLayout.LayoutParams).topMargin = dp(if (compact) 6 else 8)
            description.text = a.getText(R.styleable.CatalogueCardContent_vfCatalogueDescription)
            // No fixed line count: enlarged fonts and translated operation names can wrap.
            icon.isSaveEnabled = false
            title.isSaveEnabled = false
            description.isSaveEnabled = false
        } finally {
            a.recycle()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}
