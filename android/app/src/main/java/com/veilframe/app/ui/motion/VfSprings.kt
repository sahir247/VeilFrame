package com.veilframe.app.ui.motion

import android.content.Context
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import androidx.core.view.get
import androidx.core.view.size
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.google.android.material.motion.MotionUtils

/**
 * VeilFrame Expressive Motion v3.1 — spring-physics core.
 *
 * Themed Material 3 Expressive spring parameters (fast/default/slow ×
 * spatial/effects) are resolved from the activity theme via
 * [MotionUtils.resolveThemeSpringForce] and carried as IMMUTABLE [SpringSpec]
 * values. Every animation gets its OWN [SpringForce] instance created with an
 * explicit final position.
 *
 * Why the spec/force split matters (v3.1 crash fix):
 * `SpringAnimation(view, prop, finalPosition).setSpring(force)` DISCARDS the
 * constructor's final position — `setSpring` assigns `mSpring = force` verbatim
 * (androidx source). A themed template force has no final position, so
 * `start()` failed its sanity check with
 * "Final position of the spring cannot be greater than the max value" on every
 * press-bounce. Additionally, a single mutable SpringForce shared between the
 * X and Y animations corrupts state (start()/updateValueAndVelocity mutate the
 * force's thresholds/velocity). [SpringSpec.create] eliminates both classes:
 * fresh force, per axis, per animation, final position baked in.
 *
 * Reduced-motion contract (ANIMATOR_DURATION_SCALE == 0): springs collapse to
 * instant state changes; haptics are ALWAYS retained.
 */
object VfSprings {

    // ------------------------------------------------------------------
    // Immutable spring configuration (damping + stiffness only)
    // ------------------------------------------------------------------

    /** Immutable spring parameters resolved from the theme (or fallbacks). */
    data class SpringSpec(
        val dampingRatio: Float,
        val stiffness: Float,
    ) {
        /**
         * Creates a FRESH [SpringForce] with [finalPosition] baked in.
         * Never share SpringForce instances between animations.
         */
        fun create(finalPosition: Float): SpringForce =
            SpringForce(finalPosition)
                .setDampingRatio(dampingRatio)
                .setStiffness(stiffness)
    }

    fun fastSpatial(context: Context): SpringSpec =
        resolveSpec(context, com.google.android.material.R.attr.motionSpringFastSpatial, 0.6f, 800f)

    fun fastEffects(context: Context): SpringSpec =
        resolveSpec(context, com.google.android.material.R.attr.motionSpringFastEffects, 1f, 3800f)

    fun defaultSpatial(context: Context): SpringSpec =
        resolveSpec(context, com.google.android.material.R.attr.motionSpringDefaultSpatial, 0.8f, 380f)

    fun defaultEffects(context: Context): SpringSpec =
        resolveSpec(context, com.google.android.material.R.attr.motionSpringDefaultEffects, 1f, 1600f)

    fun slowSpatial(context: Context): SpringSpec =
        resolveSpec(context, com.google.android.material.R.attr.motionSpringSlowSpatial, 0.8f, 200f)

    fun slowEffects(context: Context): SpringSpec =
        resolveSpec(context, com.google.android.material.R.attr.motionSpringSlowEffects, 1f, 800f)

    private fun resolveSpec(
        context: Context,
        attr: Int,
        fallbackDamping: Float,
        fallbackStiffness: Float,
    ): SpringSpec {
        // Signature (1.14.0-verified): resolveThemeSpringForce(Context, @AttrRes int, @StyleRes int).
        // Expressive themes provide the springy values; fallbacks keep
        // pre-upgrade/non-expressive themes alive.
        val themed = try {
            MotionUtils.resolveThemeSpringForce(context, attr, 0)
        } catch (_: Throwable) {
            null
        }
        return if (themed != null) {
            SpringSpec(themed.dampingRatio, themed.stiffness)
        } else {
            SpringSpec(fallbackDamping, fallbackStiffness)
        }
    }

    fun isReducedMotion(context: Context): Boolean = try {
        val animatorOff = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1.0f,
        ) == 0f
        val transitionOff = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.TRANSITION_ANIMATION_SCALE,
            1.0f,
        ) == 0f
        animatorOff || transitionOff
    } catch (_: Throwable) {
        false
    }

    // ------------------------------------------------------------------
    // Press physics: fast-spatial scale + built-in component shape morph
    // ------------------------------------------------------------------

    private const val PRESS_SCALE_BUTTON = 0.94f
    private const val PRESS_SCALE_CARD = 0.98f

    /** Non-invasive pressed-state feedback for controls without a native state animator. */
    fun applyTouchBounce(view: View) = applyPressSpring(view, PRESS_SCALE_BUTTON)

    /** Subtle native pressed-state depression for cards without existing motion. */
    fun applyCardSpringMotion(view: View) = applyPressSpring(view, PRESS_SCALE_CARD)

    /**
     * Let drawable state dispatch own press feedback. Do not replace a widget's
     * existing Material state animator or any OnTouchListener.
     */
    private fun applyPressSpring(view: View, pressScale: Float) {
        if (view.stateListAnimator != null || !view.isClickable) return
        val stateAnimator = android.animation.StateListAnimator()
        fun scale(target: Float): android.animation.AnimatorSet =
            android.animation.AnimatorSet().apply {
                playTogether(
                    android.animation.ObjectAnimator.ofFloat(view, View.SCALE_X, target),
                    android.animation.ObjectAnimator.ofFloat(view, View.SCALE_Y, target)
                )
                duration = 110L
                interpolator = android.view.animation.DecelerateInterpolator()
            }
        stateAnimator.addState(
            intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed),
            scale(pressScale)
        )
        stateAnimator.addState(intArrayOf(), scale(1f))
        view.stateListAnimator = stateAnimator
    }

    // ------------------------------------------------------------------
    // Per-view animation tracking so cancel()/cancelAll() actually stop
    // in-flight springs (previously resets fought running animations).
    // ------------------------------------------------------------------

    @Suppress("UNCHECKED_CAST")
    private fun springs(view: View): MutableMap<DynamicAnimation.ViewProperty, SpringAnimation> =
        (view.getTag(com.veilframe.app.R.id.vf_tag_spring_anims) as? MutableMap<DynamicAnimation.ViewProperty, SpringAnimation>)
            ?: mutableMapOf<DynamicAnimation.ViewProperty, SpringAnimation>().also { map ->
                view.setTag(com.veilframe.app.R.id.vf_tag_spring_anims, map)
                view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) = Unit
                    override fun onViewDetachedFromWindow(v: View) {
                        val owned = map.toMap()
                        map.clear()
                        owned.values.forEach { if (it.isRunning) it.cancel() }
                        if (DynamicAnimation.SCALE_X in owned) v.scaleX = 1f
                        if (DynamicAnimation.SCALE_Y in owned) v.scaleY = 1f
                    }
                })
            }

    private fun stopProperty(view: View, property: DynamicAnimation.ViewProperty) {
        springs(view).remove(property)?.let { if (it.isRunning) it.cancel() }
    }

    private fun track(view: View, property: DynamicAnimation.ViewProperty, animation: SpringAnimation): SpringAnimation {
        stopProperty(view, property)
        springs(view)[property] = animation
        return animation
    }

    // ------------------------------------------------------------------
    // Signature completion flourish: jelly (kept — it IS the VeilFrame voice)
    // Underdamped spring (damping 0.35) naturally oscillates 0.95 → ~1.045 → 1.0,
    // reproducing the legacy keyframe feel with real physics.
    // ------------------------------------------------------------------

    fun playJellyBounce(view: View, onComplete: (() -> Unit)? = null) {
        if (!view.isAttachedToWindow || !view.isShown) {
            onComplete?.invoke(); return
        }
        stopProperty(view, DynamicAnimation.SCALE_X)
        stopProperty(view, DynamicAnimation.SCALE_Y)
        if (isReducedMotion(view.context)) {
            view.scaleX = 1f; view.scaleY = 1f
            onComplete?.invoke(); return
        }
        view.scaleX = 0.95f
        view.scaleY = 0.95f

        val jelly = SpringSpec(dampingRatio = 0.35f, stiffness = 380f)
        var pending = 2
        val finished = {
            pending--
            if (pending == 0) onComplete?.invoke()
        }
        track(view, DynamicAnimation.SCALE_X, SpringAnimation(view, DynamicAnimation.SCALE_X)
            .setSpring(jelly.create(1f))
            .addEndListener { _, _, _, _ -> finished() })
            .start()
        track(view, DynamicAnimation.SCALE_Y, SpringAnimation(view, DynamicAnimation.SCALE_Y)
            .setSpring(jelly.create(1f))
            .addEndListener { _, _, _, _ -> finished() })
            .start()
    }

    // ------------------------------------------------------------------
    // Surfaces: sheets / dialogs / slide-overs settle on default-spatial
    // ------------------------------------------------------------------

    fun springTranslationY(view: View, targetY: Float, fullScreen: Boolean = false) {
        if (isReducedMotion(view.context)) {
            stopProperty(view, DynamicAnimation.TRANSLATION_Y)
            view.translationY = targetY
            return
        }
        val spec = if (fullScreen) slowSpatial(view.context) else defaultSpatial(view.context)
        track(view, DynamicAnimation.TRANSLATION_Y, SpringAnimation(view, DynamicAnimation.TRANSLATION_Y)
            .setSpring(spec.create(targetY)))
            .start()
    }

    /** Home -> workspace content stagger helper capped to <= 6 items and <= 280ms total cascade (#50). */
    fun staggerRise(container: ViewGroup, childOffsetDp: Float = 24f, staggerMs: Long = 40L) {
        if (isReducedMotion(container.context)) return
        val maxStaggerIndex = 6
        val maxCascadeMs = 280L
        val stepMs = staggerMs.coerceIn(25L, 60L)
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            (child.getTag(com.veilframe.app.R.id.vf_tag_stagger_runnable) as? Runnable)?.let {
                child.removeCallbacks(it)
                child.setTag(com.veilframe.app.R.id.vf_tag_stagger_runnable, null)
            }
            val delayMs = (i.coerceAtMost(maxStaggerIndex) * stepMs).coerceAtMost(maxCascadeMs)
            child.alpha = 0f
            child.translationY = childOffsetDp * child.resources.displayMetrics.density
            val runnable = object : Runnable {
                override fun run() {
                    child.setTag(com.veilframe.app.R.id.vf_tag_stagger_runnable, null)
                    if (!child.isAttachedToWindow || child.visibility != View.VISIBLE) {
                        child.alpha = 1f
                        child.translationY = 0f
                        return
                    }
                    val spatial = fastSpatial(child.context)
                    val effects = fastEffects(child.context)
                    track(child, DynamicAnimation.TRANSLATION_Y, SpringAnimation(child, DynamicAnimation.TRANSLATION_Y)
                        .setSpring(spatial.create(0f))).start()
                    track(child, DynamicAnimation.ALPHA, SpringAnimation(child, DynamicAnimation.ALPHA)
                        .setSpring(effects.create(1f))).start()
                }
            }
            child.setTag(com.veilframe.app.R.id.vf_tag_stagger_runnable, runnable)
            child.postDelayed(runnable, delayMs)
        }
    }

    // ------------------------------------------------------------------
    // Haptics vocabulary (centralized; never paired with sound — privacy brand)
    // ------------------------------------------------------------------

    object Haptics {
        fun selectionTick(view: View) = view.performHapticFeedbackSafe(HapticFeedbackConstants.CONTEXT_CLICK) // API 23+
        fun confirm(view: View) = view.performHapticFeedbackSafe(HapticFeedbackConstants.KEYBOARD_TAP)
        fun success(view: View) = view.performHapticFeedbackSafe(HapticFeedbackConstants.KEYBOARD_TAP) // CONFIRM is API30+; kept API26-safe
        fun warn(view: View) = view.performHapticFeedbackSafe(HapticFeedbackConstants.LONG_PRESS)
        fun error(view: View) {
            view.performHapticFeedbackSafe(HapticFeedbackConstants.LONG_PRESS)
            view.postDelayed({ view.performHapticFeedbackSafe(HapticFeedbackConstants.LONG_PRESS) }, 110)
        }

        private fun View.performHapticFeedbackSafe(constant: Int) {
            try { performHapticFeedback(constant) } catch (_: Throwable) {}
        }
    }

    /**
     * Squishy spring animation for BottomNavigationView / NavigationRailView tab changes (#54, #52).
     * Runs on both tap and root-tab swipe; skips motion when reduced-motion is enabled.
     */
    fun animateNavBarSelection(
        navBar: com.google.android.material.navigation.NavigationBarView,
        selectedItemId: Int,
        withHaptic: Boolean = true,
    ) {
        if (withHaptic) Haptics.selectionTick(navBar)
        if (!navBar.isAttachedToWindow) return
        if (navBar is com.veilframe.app.ui.navigation.FluidBottomNavigationView) {
            navBar.animateIndicatorTo(selectedItemId)
        }
        if (isReducedMotion(navBar.context)) return
        val menuView = navBar.getChildAt(0) as? ViewGroup ?: return
        var targetItem: View? = null
        val menu = navBar.menu
        var targetIndex = -1
        for (i in 0 until menu.size) {
            if (menu[i].itemId == selectedItemId) {
                targetIndex = i
                break
            }
        }
        if (targetIndex in 0 until menuView.childCount) {
            targetItem = menuView.getChildAt(targetIndex)
        }
        if (targetItem == null) return

        // Underdamped squishy jelly spring: unmistakable tactile bounce on icon + active pill.
        val iconSquish = SpringSpec(dampingRatio = 0.42f, stiffness = 560f)
        val pillSquish = SpringSpec(dampingRatio = 0.48f, stiffness = 500f)

        val iconView = targetItem.findViewById<View?>(
            com.google.android.material.R.id.navigation_bar_item_icon_view
        ) ?: targetItem
        val indicatorView = targetItem.findViewById<View?>(
            com.google.android.material.R.id.navigation_bar_item_active_indicator_view
        )
        val labelGroup = targetItem.findViewById<View?>(
            com.google.android.material.R.id.navigation_bar_item_labels_group
        )

        stopProperty(iconView, DynamicAnimation.SCALE_X)
        stopProperty(iconView, DynamicAnimation.SCALE_Y)
        iconView.scaleX = 1.24f
        iconView.scaleY = 0.78f
        track(iconView, DynamicAnimation.SCALE_X, SpringAnimation(iconView, DynamicAnimation.SCALE_X)
            .setSpring(iconSquish.create(1f))).start()
        track(iconView, DynamicAnimation.SCALE_Y, SpringAnimation(iconView, DynamicAnimation.SCALE_Y)
            .setSpring(iconSquish.create(1f))).start()

        if (indicatorView != null && navBar !is com.veilframe.app.ui.navigation.FluidBottomNavigationView) {
            stopProperty(indicatorView, DynamicAnimation.SCALE_X)
            stopProperty(indicatorView, DynamicAnimation.SCALE_Y)
            indicatorView.scaleX = 0.62f
            indicatorView.scaleY = 1.22f
            track(indicatorView, DynamicAnimation.SCALE_X, SpringAnimation(indicatorView, DynamicAnimation.SCALE_X)
                .setSpring(pillSquish.create(1f))).start()
            track(indicatorView, DynamicAnimation.SCALE_Y, SpringAnimation(indicatorView, DynamicAnimation.SCALE_Y)
                .setSpring(pillSquish.create(1f))).start()
        }

        if (labelGroup != null) {
            stopProperty(labelGroup, DynamicAnimation.SCALE_X)
            stopProperty(labelGroup, DynamicAnimation.SCALE_Y)
            labelGroup.scaleX = 0.90f
            labelGroup.scaleY = 0.90f
            val labelSpring = SpringSpec(dampingRatio = 0.60f, stiffness = 520f)
            track(labelGroup, DynamicAnimation.SCALE_X, SpringAnimation(labelGroup, DynamicAnimation.SCALE_X)
                .setSpring(labelSpring.create(1f))).start()
            track(labelGroup, DynamicAnimation.SCALE_Y, SpringAnimation(labelGroup, DynamicAnimation.SCALE_Y)
                .setSpring(labelSpring.create(1f))).start()
        }
    }

    /**
     * Neutralizes a view: cancels tracked in-flight springs AND
     * ViewPropertyAnimators, then resets transforms.
     */
    fun cancel(view: View) {
        (view.getTag(com.veilframe.app.R.id.vf_tag_stagger_runnable) as? Runnable)?.let {
            view.removeCallbacks(it)
            view.setTag(com.veilframe.app.R.id.vf_tag_stagger_runnable, null)
        }
        val owned = springs(view).values.toList()
        springs(view).clear()
        owned.forEach { if (it.isRunning) it.cancel() }
        view.animate().cancel()
        view.stateListAnimator?.jumpToCurrentState()
        view.scaleX = 1f
        view.scaleY = 1f
        view.translationX = 0f
        view.translationY = 0f
        view.alpha = 1f
    }

    fun cancelAll(container: ViewGroup) {
        cancel(container)
        for (i in 0 until container.childCount) {
            val c = container.getChildAt(i)
            if (c is ViewGroup) cancelAll(c) else cancel(c)
        }
    }
}
