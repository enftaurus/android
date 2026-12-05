package software.royya.watch

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import software.royya.watch.notifications.channels.NotificationChannelManager
import software.royya.watch.notifications.handlers.EmergencyCallLauncher
import javax.inject.Inject

@HiltAndroidApp
class RoyyaApplication : Application() {

    @Inject
    lateinit var notificationChannelManager: NotificationChannelManager

    @Inject
    lateinit var emergencyCallLauncher: EmergencyCallLauncher

    override fun onCreate() {
        super.onCreate()
        // Find the backend on the phone's hotspot / Wi-Fi (no USB tunnel needed)
        software.royya.watch.core.network.BackendUrl.init(this)
        notificationChannelManager.createNotificationChannels()
        emergencyCallLauncher.startMonitoring()
        // Keep the process alive in the background so alert calls always arrive
        software.royya.watch.notifications.MonitorService.start(this)
    }
}
