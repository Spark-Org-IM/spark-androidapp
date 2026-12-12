package org.sparkorg.sparkorg.push

import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.push.PushManager
import org.sparkorg.sparkorg.data.push.PushNotifications
import org.sparkorg.sparkorg.data.push.PushPayload
import org.sparkorg.sparkorg.data.push.PushStore
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/**
 * Receives UnifiedPush events from the distributor.
 *
 * Declared in the manifest with the `org.unifiedpush.android.connector.PUSH_EVENT`
 * action and not exported: only the distributor (through the framework) and
 * this app's own broadcasts reach it.
 */
class SparkPushService : PushService() {

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        if (instance != PushManager.INSTANCE) return
        // A delivery can race with the user turning push off; re-enabling
        // push from here would resurrect the switch on its own.
        if (!PushStore.isEnabled(this)) return
        PushStore.setEndpoint(this, endpoint.url, endpoint.temporary)
        PushStore.setLastError(this, null)
        // Creates/refreshes the outbound hook on the site off the main thread.
        PushManager.onEndpointArrived(this)
    }

    override fun onMessage(message: PushMessage, instance: String) {
        if (instance != PushManager.INSTANCE) return
        val payload = PushPayload.parse(message.content, this) ?: return
        // Distributors can redeliver; one banner per notice id is enough.
        if (PushStore.isSeen(this, payload.id)) return
        PushStore.remember(this, payload.id)
        PushStore.markMessageReceived(this)
        val approval = payload.approval
        if (approval != null) {
            PushNotifications.showApproval(this, approval)
        } else {
            PushNotifications.show(this, payload)
        }
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        if (instance != PushManager.INSTANCE) return
        AppLog.w(TAG, "Registration failed: $reason")
        if (reason == FailedReason.NETWORK) {
            // The phone may simply have been offline; retry with backoff
            // instead of waiting for the next app start.
            PushStore.setLastError(this, "network_error")
            PushManager.retryRegistration(this)
        } else {
            PushStore.setLastError(this, "registration_failed:$reason")
        }
    }

    override fun onUnregistered(instance: String) {
        if (instance != PushManager.INSTANCE) return
        PushManager.cancelRetries()
        PushStore.clearEndpoint(this)
        val hookId = PushStore.hookId(this)
        PushStore.setHook(this, 0, null)
        if (hookId > 0L) {
            PushManager.requestHookDelete(this, hookId)
        }
    }

    override fun onTempUnavailable(instance: String) {
        if (instance != PushManager.INSTANCE) return
        AppLog.w(TAG, "Distributor temporarily unavailable")
    }

    private companion object {
        const val TAG = "SparkPushService"
    }
}
