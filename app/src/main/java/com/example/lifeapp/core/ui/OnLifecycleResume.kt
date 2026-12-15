package com.example.lifeapp.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onResume()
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
 */
@Composable
fun AutoRefreshLifecycleHandler(
    onStartRefresh: () -> Unit,
    onStopRefresh: () -> Unit,
    onResumeFetch: () -> Unit
) {
    OnLifecycleResume {
        onResumeFetch()
        onStartRefresh()
    }

    DisposableEffect(Unit) {
        onDispose {
            onStopRefresh()
        }
    }
}
