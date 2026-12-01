package com.siamts.synapse.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * Triggers [onSync] whenever the screen enters composition and whenever the host lifecycle
 * receives [Lifecycle.Event.ON_RESUME] so cross-device server updates appear immediately.
 */
@Composable
fun ObserveResumeSync(onSync: () -> Unit) {
    val currentOnSync by rememberUpdatedState(onSync)
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(Unit) {
        currentOnSync()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                currentOnSync()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
}
