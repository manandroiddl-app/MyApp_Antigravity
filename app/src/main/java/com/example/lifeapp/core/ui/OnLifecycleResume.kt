package com.example.lifeapp.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/**
 * Triggers [onResume] whenever the host lifecycle enters ON_RESUME (including initial composition
 * when already resumed, or returning from background).
 */
@Composable
fun OnLifecycleResume(onResume: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnResume by rememberUpdatedState(onResume)

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                currentOnResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
}

/**
 * Standardized screen lifecycle handler for starting/stopping periodic auto-refresh
 * and fetching fresh data when the screen becomes active or resumes.
 *
 * Automatically stops periodic refresh on [Lifecycle.Event.ON_PAUSE] (e.g., switching to another
 * phone app or locking the screen) as well as when the composable leaves composition.
 */
@Composable
fun AutoRefreshLifecycleHandler(
    onStartRefresh: () -> Unit,
    onStopRefresh: () -> Unit,
    onResumeFetch: () -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnStartRefresh by rememberUpdatedState(onStartRefresh)
    val currentOnStopRefresh by rememberUpdatedState(onStopRefresh)
    val currentOnResumeFetch by rememberUpdatedState(onResumeFetch)

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    currentOnResumeFetch()
                    currentOnStartRefresh()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    currentOnStopRefresh()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            currentOnStopRefresh()
        }
    }
}
