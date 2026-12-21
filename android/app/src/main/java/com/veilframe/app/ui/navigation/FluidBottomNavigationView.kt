package com.veilframe.app.ui.navigation

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import androidx.core.view.get
import androidx.core.view.size
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.color.MaterialColors
import com.veilframe.app.ui.motion.VfSprings
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * High-fidelity liquid traveling active-indicator [BottomNavigationView].
 *
 * Subclasses [BottomNavigationView] directly so existing theme styling, insets,
 * Snackbar anchoring, and predictive-back `clipBounds` contracts remain intact.
 * Draws the capsule indicator in [onDraw] (behind child icons/labels) using two
 * decoupled spring edges: the leading edge shoots toward the destination faster
 * while the trailing edge stretches elastically behind it across intermediate
 * tabs and settles with area-conserving vertical squash and gentle overshoot (#49, #52, #54).
 */
class FluidBottomNavigationView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.bottomNavigationStyle,
) : BottomNavigationView(context, attrs, defStyleAttr) {

    private val indicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillRect = RectF()
    private val targetRect = RectF()
    private val layoutRect = RectF()

    // JVM zero-init leaves this false if BottomNavigationView's super constructor invokes
    // overridden setItemActiveIndicatorColor() before Kotlin field initializers run.
    private var isConstructed: Boolean = false
    private var fluidColorStateList: ColorStateList? = null
    private var lastSelectedId: Int = View.NO_ID
    private var activeTargetId: Int = View.NO_ID
    private var initialized: Boolean = false
    private var lastMeasuredWidth: Int = 0
    private var lastMeasuredHeight: Int = 0
    private var baseWidth: Float = 64f * resources.displayMetrics.density
    private var baseHeight: Float = 32f * resources.displayMetrics.density

    private val leftHolder = FloatValueHolder(0f)
    private val rightHolder = FloatValueHolder(0f)

    private val leftSpring = SpringAnimation(leftHolder).apply {
        addUpdateListener { _, _, _ -> invalidate() }
    }
    private val rightSpring = SpringAnimation(rightHolder).apply {
        addUpdateListener { _, _, _ -> invalidate() }
    }

    init {
        isConstructed = true
        setWillNotDraw(false)
        val fallback = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorSecondaryContainer,
            Color.DKGRAY,
        )
        indicatorPaint.color = fallback
        // Suppress Material's default fading duplicate pill while preserving our stored color.
        super.setItemActiveIndicatorColor(ColorStateList.valueOf(Color.TRANSPARENT))

        addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val w = right - left
            val h = bottom - top
            val currentId = selectedItemId
            if (!initialized) {
                if (computeTargetRect(currentId, layoutRect)) {
                    lastMeasuredWidth = w
                    lastMeasuredHeight = h
                    lastSelectedId = currentId
                    activeTargetId = currentId
                    targetRect.set(layoutRect)
                    snapTo(layoutRect)
                }
            } else if (w != lastMeasuredWidth || h != lastMeasuredHeight) {
                lastMeasuredWidth = w
                lastMeasuredHeight = h
                // Only re-snap on genuine container resize (rotation/split-screen) while settled;
                // ignore label-swap requestLayout() passes so traveling springs are never aborted.
                if (!leftSpring.isRunning && !rightSpring.isRunning && currentId == activeTargetId) {
                    if (computeTargetRect(currentId, layoutRect)) {
                        targetRect.set(layoutRect)
                        snapTo(layoutRect)
                    }
                }
            }
        }
    }

    override fun setItemActiveIndicatorColor(csl: ColorStateList?) {
        if (!isConstructed) {
            super.setItemActiveIndicatorColor(ColorStateList.valueOf(Color.TRANSPARENT))
            return
        }
        fluidColorStateList = csl
        if (csl != null) {
            indicatorPaint.color = csl.defaultColor
        }
        // Keep Material's built-in fading pill transparent so only our traveling capsule renders.
        super.setItemActiveIndicatorColor(ColorStateList.valueOf(Color.TRANSPARENT))
        invalidate()
    }

    override fun getItemActiveIndicatorColor(): ColorStateList? =
        if (!isConstructed) super.getItemActiveIndicatorColor()
        else fluidColorStateList ?: super.getItemActiveIndicatorColor()

    override fun setSelectedItemId(itemId: Int) {
        val previousId = if (lastSelectedId != View.NO_ID) lastSelectedId else selectedItemId
        super.setSelectedItemId(itemId)
        lastSelectedId = itemId
        if (previousId != itemId) {
            animateIndicatorTo(itemId)
        }
    }

    /** Triggers a liquid traveling spring transition to [itemId]. */
    fun animateIndicatorTo(itemId: Int) {
        if (isAttachedToWindow && initialized && width > 0) {
            startTransition(itemId)
            return
        }
        post {
            if (!isAttachedToWindow) return@post
            startTransition(itemId)
        }
    }

    private fun startTransition(itemId: Int) {
        val destRect = RectF()
        if (!computeTargetRect(itemId, destRect)) return
        lastSelectedId = itemId
        if (!initialized || VfSprings.isReducedMotion(context)) {
            activeTargetId = itemId
            targetRect.set(destRect)
            snapTo(destRect)
            return
        }
        val alreadySettled = activeTargetId == itemId &&
            abs(leftHolder.value - destRect.left) < 0.5f &&
            abs(rightHolder.value - destRect.right) < 0.5f
        if (activeTargetId == itemId && (leftSpring.isRunning || rightSpring.isRunning || alreadySettled)) {
            return
        }
        activeTargetId = itemId
        targetRect.set(destRect)
        val movingRight = destRect.centerX() >= (leftHolder.value + rightHolder.value) * 0.5f

        // Leading edge shoots ahead; trailing edge stretches elastically across intermediate
        // tabs before catching up with subtle overshoot and area-conserving vertical squash.
        val leadStiffness = 460f
        val leadDamping = 0.72f
        val trailStiffness = 190f
        val trailDamping = 0.56f

        leftSpring.spring = SpringForce(destRect.left)
            .setStiffness(if (movingRight) trailStiffness else leadStiffness)
            .setDampingRatio(if (movingRight) trailDamping else leadDamping)
        rightSpring.spring = SpringForce(destRect.right)
            .setStiffness(if (movingRight) leadStiffness else trailStiffness)
            .setDampingRatio(if (movingRight) leadDamping else trailDamping)

        leftSpring.animateToFinalPosition(destRect.left)
        rightSpring.animateToFinalPosition(destRect.right)
        invalidate()
    }

    internal fun isIndicatorAnimating(): Boolean = leftSpring.isRunning || rightSpring.isRunning

    internal fun currentIndicatorCenterX(): Float = (leftHolder.value + rightHolder.value) * 0.5f

    private fun snapTo(rect: RectF) {
        leftSpring.cancel()
        rightSpring.cancel()
        baseWidth = max(rect.width(), 48f * resources.displayMetrics.density)
        baseHeight = max(rect.height(), 28f * resources.displayMetrics.density)
        leftHolder.value = rect.left
        rightHolder.value = rect.right
        initialized = true
        invalidate()
    }

    private fun computeTargetRect(itemId: Int, out: RectF): Boolean {
        val menuView = getChildAt(0) as? ViewGroup ?: return false
        var idx = -1
        for (i in 0 until menu.size) {
            if (menu[i].itemId == itemId) {
                idx = i
                break
            }
        }
        if (idx !in 0 until menuView.childCount) return false
        val itemView = menuView.getChildAt(idx) ?: return false
        val iconOrIndicator = itemView.findViewById<View?>(
            com.google.android.material.R.id.navigation_bar_item_active_indicator_view
        )?.takeIf { it.width > 0 && it.height > 0 }
            ?: itemView.findViewById<View?>(
                com.google.android.material.R.id.navigation_bar_item_icon_view
            )?.takeIf { it.width > 0 && it.height > 0 }
            ?: return false

        // Sum layout offsets directly to ignore transient icon scale/jelly transforms
        // and any predictive-back translationX on ancestor containers.
        var itemLeft = 0f
        var cursor: View? = itemView
        while (cursor != null && cursor !== this) {
            itemLeft += cursor.left
            cursor = cursor.parent as? View
        }
        if (cursor !== this) return false

        var targetTop = 0f
        cursor = iconOrIndicator
        while (cursor != null && cursor !== this) {
            targetTop += cursor.top
            cursor = cursor.parent as? View
        }
        if (cursor !== this) return false

        val density = resources.displayMetrics.density
        val minW = 64f * density
        val minH = 32f * density
        val cx = itemLeft + itemView.width * 0.5f
        val cy = targetTop + iconOrIndicator.height * 0.5f
        val halfW = max(iconOrIndicator.width * 0.5f, minW * 0.5f)
        val halfH = max(iconOrIndicator.height * 0.5f, minH * 0.5f)

        out.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
        return out.width() > 0f && out.height() > 0f
    }

    override fun onDraw(canvas: Canvas) {
        if (initialized && targetRect.height() > 0f) {
            val l = min(leftHolder.value, rightHolder.value)
            val r = max(leftHolder.value, rightHolder.value)
            val curW = r - l
            val stretchFraction = ((curW - baseWidth) / max(baseWidth, 1f)).coerceIn(0f, 1.2f)
            // Subtle area-conserving vertical squash while stretched mid-flight.
            val curH = baseHeight * (1f - 0.20f * min(1f, stretchFraction))
            val cy = targetRect.centerY()
            val radius = curH * 0.5f
            pillRect.set(l, cy - curH * 0.5f, r, cy + curH * 0.5f)
            val prevAlpha = indicatorPaint.alpha
            indicatorPaint.alpha = Color.alpha(indicatorPaint.color)
            canvas.drawRoundRect(pillRect, radius, radius, indicatorPaint)
            indicatorPaint.alpha = prevAlpha
        }
        super.onDraw(canvas)
    }

    override fun onDetachedFromWindow() {
        leftSpring.cancel()
        rightSpring.cancel()
        super.onDetachedFromWindow()
    }

    /** Ensure pill color matches current theme if recreated without explicit setter call. */
    fun refreshThemeColor() {
        val csl = fluidColorStateList
        indicatorPaint.color = csl?.defaultColor ?: MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorSecondaryContainer,
            Color.DKGRAY,
        )
        invalidate()
    }
}
