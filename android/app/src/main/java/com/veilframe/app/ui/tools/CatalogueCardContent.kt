package com.veilframe.app.ui.tools

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.veilframe.app.R
import kotlin.math.roundToInt

/** Shared catalogue body, including maturity badges and featured horizontal cards. */
class CatalogueCardContent @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {
    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.CatalogueCardContent, defStyleAttr, 0)
        try {
            val compact = a.getBoolean(R.styleable.CatalogueCardContent_vfCatalogueCompact, false)
            val featured = a.getBoolean(R.styleable.CatalogueCardContent_vfCatalogueFeatured, false)
            val verification = featured && a.getBoolean(R.styleable.CatalogueCardContent_vfCatalogueVerification, false)
            orientation = if (featured) HORIZONTAL else VERTICAL
            if (featured) gravity = Gravity.CENTER_VERTICAL
            LayoutInflater.from(context).inflate(
                if (featured) R.layout.view_catalogue_featured_content else R.layout.view_catalogue_card_content,
                this, true
            )
            val icon = findViewById<ImageView>(R.id.catalogueContentIcon)
            val title = findViewById<TextView>(R.id.catalogueContentTitle)
            val description = findViewById<TextView>(R.id.catalogueContentDescription)
            val padding = dp(when {
                verification -> 16
                featured -> 12
                compact -> 10
                else -> 14
            })
            setPadding(padding, padding, padding, padding)
            icon.setImageResource(a.getResourceId(R.styleable.CatalogueCardContent_vfCatalogueIcon, 0))
            icon.layoutParams = icon.layoutParams.apply {
                width = dp(when {
                    verification -> 28
                    featured -> 22
                    compact -> 18
                    else -> 20
                })
                height = width
            }
            title.text = a.getText(R.styleable.CatalogueCardContent_vfCatalogueTitle)
            title.textSize = when {
                verification -> 15f
                compact || featured -> 13.5f
                else -> 14f
            }
            (title.layoutParams as LinearLayout.LayoutParams).topMargin = dp(if (featured) 0 else if (compact) 10 else 10)
            description.text = a.getText(R.styleable.CatalogueCardContent_vfCatalogueDescription)
            if (featured) {
                val arrow = findViewById<ImageView>(R.id.catalogueFeaturedArrow)
                arrow.visibility = if (verification) View.VISIBLE else View.GONE
                arrow.isSaveEnabled = false
                if (verification) {
                    icon.imageTintList = null
                    description.textSize = 12f
                    val labels = findViewById<LinearLayout>(R.id.catalogueFeaturedLabels)
                    labels.layoutParams = (labels.layoutParams as LinearLayout.LayoutParams).apply {
                        marginStart = dp(14)
                        marginEnd = 0
                    }
                }
            } else {
                val badge = findViewById<TextView>(R.id.catalogueContentBadge)
                badge.text = a.getText(R.styleable.CatalogueCardContent_vfCatalogueBadge)
                badge.visibility = if (badge.text.isNullOrEmpty()) View.GONE else View.VISIBLE
                badge.isSaveEnabled = false
            }
            // No fixed line limits; outer MaterialCardView retains navigation and accessibility.
            icon.isSaveEnabled = false
            title.isSaveEnabled = false
            description.isSaveEnabled = false
        } finally {
            a.recycle()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}
