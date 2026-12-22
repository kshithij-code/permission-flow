package dev.permissionkit

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.darwin.NSObject



/**
 * Foreground/background come from WillEnterForeground/DidEnterBackground, not Active/Resign events which also fire
 * for system alerts.
 */
internal class IosAppStateObserver : AppLifecycleObserver {
    private val _events = MutableSharedFlow<AppLifecycleEvent>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: SharedFlow<AppLifecycleEvent> = _events

    private val center = NSNotificationCenter.defaultCenter
    private val tokens: List<Any> = listOf(
        observe(UIApplicationWillEnterForegroundNotification) { _events.tryEmit(AppLifecycleEvent.Foreground) },
        observe(UIApplicationDidEnterBackgroundNotification) { _events.tryEmit(AppLifecycleEvent.Background) },
    )

    private fun observe(name: String?, block: () -> Unit): Any =
        center.addObserverForName(name, null, NSOperationQueue.mainQueue) { _ -> block() }

    fun close() { tokens.forEach { center.removeObserver(it) } }
}
