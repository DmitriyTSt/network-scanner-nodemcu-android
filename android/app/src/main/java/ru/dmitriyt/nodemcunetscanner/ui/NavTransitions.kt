package ru.dmitriyt.nodemcunetscanner.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute

private const val DURATION = 300
private const val FADE_OUT = 90

/**
 * Переходы Material shared axis для [androidx.navigation.compose.NavHost].
 *
 * Обычные экраны идут по оси X (вглубь — справа налево), экран выбора Wi-Fi — по оси Y,
 * снизу вверх. Уходящий экран гаснет за [FADE_OUT] мс, входящий проявляется после него,
 * так что экраны не просвечивают друг сквозь друга.
 * [offsetPx] — сдвиг по оси (30dp в пикселях).
 */
class NavMotion(private val offsetPx: Int) {

    fun enter(scope: AnimatedContentTransitionScope<NavBackStackEntry>): EnterTransition =
        enterFrom(offsetPx, vertical = scope.targetState.isSheet())

    fun exit(scope: AnimatedContentTransitionScope<NavBackStackEntry>): ExitTransition =
        exitTo(-offsetPx, vertical = scope.targetState.isSheet())

    fun popEnter(scope: AnimatedContentTransitionScope<NavBackStackEntry>): EnterTransition =
        enterFrom(-offsetPx, vertical = scope.initialState.isSheet())

    fun popExit(scope: AnimatedContentTransitionScope<NavBackStackEntry>): ExitTransition =
        exitTo(offsetPx, vertical = scope.initialState.isSheet())

    private fun enterFrom(offset: Int, vertical: Boolean): EnterTransition {
        val slide = tween<IntOffset>(DURATION, easing = FastOutSlowInEasing)
        val move = if (vertical) slideInVertically(slide) { offset } else slideInHorizontally(slide) { offset }
        return move + fadeIn(tween(DURATION - FADE_OUT, delayMillis = FADE_OUT, easing = LinearEasing))
    }

    private fun exitTo(offset: Int, vertical: Boolean): ExitTransition {
        val slide = tween<IntOffset>(DURATION, easing = FastOutSlowInEasing)
        val move = if (vertical) slideOutVertically(slide) { offset } else slideOutHorizontally(slide) { offset }
        return move + fadeOut(tween(FADE_OUT, easing = LinearEasing))
    }

    private fun NavBackStackEntry.isSheet(): Boolean = destination.hasRoute<NetworksRoute>()
}
