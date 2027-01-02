// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

package com.swaralipi.app

import android.content.Context
import android.provider.Settings
import android.view.animation.PathInterpolator
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp

/**
 * Shared 120Hz-calibrated motion tokens and helpers for Swaralipi Android UI
 * (Jetpack Compose IME + native View overlays/sheets).
 *
 * Strictly zero bounce/overshoot:
 * - Springs use dampingRatio >= 0.90f (critically damped or near-critical).
 * - Exits are always 25%–35% faster than enters.
 * - Transforms use GPU-composited properties (`graphicsLayer`) only.
 */
object KeyboardMotion {
    // Strict duration budgets (ms)
    const val PRESS_MS = 70
    const val RELEASE_MS = 110
    const val MICRO_MS = 100

    const val POPUP_ENTER_MS = 165
    const val POPUP_EXIT_MS = 115

    const val PANEL_ENTER_MS = 175
    const val PANEL_EXIT_MS = 120

    const val DECK_ENTER_MS = 185
    const val DECK_EXIT_MS = 125

    const val PILL_ENTER_MS = 180
    const val PILL_EXIT_MS = 125

    const val SHEET_ENTER_MS = 200
    const val SHEET_EXIT_MS = 130

    // Native View interpolators (API 21+, minSdk is 24)
    val VIEW_EASE_ENTER: PathInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
    val VIEW_EASE_EXIT: PathInterpolator = PathInterpolator(0.3f, 0f, 1f, 1f)
    val VIEW_EASE_STANDARD: PathInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    // Compose cubic-bezier easings (all Y control points <= 1.0f)
    val EASING_ENTER = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val EASING_EXIT = CubicBezierEasing(0.3f, 0f, 1f, 1f)
    val EASING_STANDARD = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    // Critically damped / near-critical springs (no rubber-band bounce)
    fun pillWidthSpring(): FiniteAnimationSpec<Dp> = spring(
        dampingRatio = 0.94f,
        stiffness = 950f,
    )

    fun logoScaleSpring(): FiniteAnimationSpec<Float> = spring(
        dampingRatio = 0.95f,
        stiffness = 1100f,
    )

    fun colorSpec(durationMs: Int = 160): FiniteAnimationSpec<Color> = tween(
        durationMillis = durationMs,
        easing = EASING_STANDARD,
    )

    fun fadeEnterSpec(durationMs: Int = PILL_ENTER_MS): FiniteAnimationSpec<Float> = tween(
        durationMillis = durationMs,
        easing = EASING_ENTER,
    )

    fun fadeExitSpec(durationMs: Int = PILL_EXIT_MS): FiniteAnimationSpec<Float> = tween(
        durationMillis = durationMs,
        easing = EASING_EXIT,
    )

    val panelEnter: EnterTransition = fadeIn(
        animationSpec = tween(durationMillis = PANEL_ENTER_MS, easing = EASING_ENTER),
    ) + expandVertically(
        animationSpec = tween(durationMillis = PANEL_ENTER_MS, easing = EASING_ENTER),
    ) + slideInVertically(
        animationSpec = tween(durationMillis = PANEL_ENTER_MS, easing = EASING_ENTER),
        initialOffsetY = { -it / 5 },
    )

    val panelExit: ExitTransition = fadeOut(
        animationSpec = tween(durationMillis = PANEL_EXIT_MS, easing = EASING_EXIT),
    ) + shrinkVertically(
        animationSpec = tween(durationMillis = PANEL_EXIT_MS, easing = EASING_EXIT),
    ) + slideOutVertically(
        animationSpec = tween(durationMillis = PANEL_EXIT_MS, easing = EASING_EXIT),
        targetOffsetY = { -it / 5 },
    )

    val popupEnter: EnterTransition = fadeIn(
        animationSpec = tween(durationMillis = POPUP_ENTER_MS, easing = EASING_ENTER),
    ) + scaleIn(
        initialScale = 0.94f,
        transformOrigin = TransformOrigin(0.5f, 0f),
        animationSpec = tween(durationMillis = POPUP_ENTER_MS, easing = EASING_ENTER),
    )

    val popupExit: ExitTransition = fadeOut(
        animationSpec = tween(durationMillis = POPUP_EXIT_MS, easing = EASING_EXIT),
    ) + scaleOut(
        targetScale = 0.96f,
        transformOrigin = TransformOrigin(0.5f, 0f),
        animationSpec = tween(durationMillis = POPUP_EXIT_MS, easing = EASING_EXIT),
    )

    val deckTransition: ContentTransform = (
        fadeIn(
            animationSpec = tween(durationMillis = DECK_ENTER_MS, easing = EASING_ENTER),
        ) + scaleIn(
            initialScale = 0.985f,
            animationSpec = tween(durationMillis = DECK_ENTER_MS, easing = EASING_ENTER),
        )
    ) togetherWith (
        fadeOut(
            animationSpec = tween(durationMillis = DECK_EXIT_MS, easing = EASING_EXIT),
        ) + scaleOut(
            targetScale = 0.985f,
            animationSpec = tween(durationMillis = DECK_EXIT_MS, easing = EASING_EXIT),
        )
    )

    val pillContentTransition: ContentTransform = (
        fadeIn(
            animationSpec = tween(durationMillis = PILL_ENTER_MS, easing = EASING_ENTER),
        ) + scaleIn(
            initialScale = 0.92f,
            animationSpec = tween(durationMillis = PILL_ENTER_MS, easing = EASING_ENTER),
        )
    ) togetherWith (
        fadeOut(
            animationSpec = tween(durationMillis = PILL_EXIT_MS, easing = EASING_EXIT),
        ) + scaleOut(
            targetScale = 0.94f,
            animationSpec = tween(durationMillis = PILL_EXIT_MS, easing = EASING_EXIT),
        )
    )

    val layoutSwapTransition: ContentTransform = (
        fadeIn(
            animationSpec = tween(durationMillis = 160, easing = EASING_ENTER),
        ) + scaleIn(
            initialScale = 0.985f,
            animationSpec = tween(durationMillis = 160, easing = EASING_ENTER),
        )
    ) togetherWith (
        fadeOut(
            animationSpec = tween(durationMillis = 110, easing = EASING_EXIT),
        )
    )

    val captionTransition: ContentTransform = fadeIn(
        animationSpec = tween(durationMillis = 160, easing = EASING_ENTER),
    ) togetherWith fadeOut(
        animationSpec = tween(durationMillis = 110, easing = EASING_EXIT),
    )

    fun reduceMotionEnabled(context: Context): Boolean = try {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    } catch (_: Throwable) {
        false
    }
}

/**
 * Tactile GPU-composited press feedback (0.95x in 70ms, release in 110ms)
 * without triggering layout passes or delaying key commit latency.
 */
fun Modifier.tactilePressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.95f,
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = tween(
            durationMillis = if (pressed) KeyboardMotion.PRESS_MS else KeyboardMotion.RELEASE_MS,
            easing = if (pressed) KeyboardMotion.EASING_ENTER else KeyboardMotion.EASING_STANDARD,
        ),
        label = "tactilePressScale",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
