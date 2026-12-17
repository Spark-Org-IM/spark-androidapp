package org.sparkorg.sparkorg.data.push

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.push.ApprovalActionReceiver
import org.sparkorg.sparkorg.ui.account.ApprovalCenterActivity
import org.sparkorg.sparkorg.ui.notices.NoticeCenterActivity

/**
 * Local notification for a received push message.
 *
 * One channel ("Spark 推送") carries every level; the message level only
 * raises the notification priority. Android 13+ needs the runtime
 * POST_NOTIFICATIONS permission, which the settings screen requests when the
 * user turns push on.
 */
internal object PushNotifications {

    const val CHANNEL_ID = "spark_push"

    /** Creates the channel if needed; a no-op below Android 8. */
    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.push_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = context.getString(R.string.push_channel_description)
        }
        manager.createNotificationChannel(channel)
    }

    /** True when notifications may be posted right now. */
    fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /** Shows [payload]; the caller has already de-duplicated it. */
    @SuppressLint("MissingPermission")
    fun show(context: Context, payload: PushPayload) {
        if (!canPost(context)) return
        ensureChannel(context)

        // A notice tap lands on the notice centre rather than an empty home.
        val openApp = PendingIntent.getActivity(
            context,
            0,
            Intent(context, NoticeCenterActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(payload.title)
            .setContentText(payload.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(payload.body))
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(
                when (payload.level) {
                    "danger", "warn" -> NotificationCompat.PRIORITY_HIGH
                    else -> NotificationCompat.PRIORITY_DEFAULT
                }
            )

        if (payload.link.isNotBlank()) {
            val openLink = PendingIntent.getActivity(
                context,
                payload.link.hashCode(),
                Intent(Intent.ACTION_VIEW, Uri.parse(payload.link)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, context.getString(R.string.push_action_open), openLink)
        }

        // A stable id keeps an updated notice from stacking endlessly.
        NotificationManagerCompat.from(context)
            .notify(payload.id.hashCode(), builder.build())
    }

    /* ── phone approvals (server 0.18.0) ──────────────────────────────── */

    /** Separate channel: a request is time-critical (5 minutes) and loud. */
    const val APPROVAL_CHANNEL_ID = "spark_approval"

    /** Notification id for one approval request; stable across updates. */
    fun approvalNotificationId(id: Long): Int = "a$id".hashCode()

    /** Creates the approval channel; a no-op below Android 8. */
    fun ensureApprovalChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(APPROVAL_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            APPROVAL_CHANNEL_ID,
            context.getString(R.string.push_channel_approval_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.push_channel_approval_description)
        }
        manager.createNotificationChannel(channel)
    }

    /**
     * Shows one browser request: tap to open the approval screen, deny inline,
     * or reply with the 2-character code to approve.
     *
     * [expiresAtMs] is an absolute deadline (0 = now + `expiresIn`); the
     * notification removes itself at that moment so an unreachable server
     * cannot leave a dead request on screen. [errorText] is the previous
     * wrong-code / rate-limit answer when this is a re-post.
     */
    @SuppressLint("MissingPermission")
    fun showApproval(
        context: Context,
        approval: ApprovalPush,
        errorText: String? = null,
        expiresAtMs: Long = 0L
    ) {
        if (!canPost(context)) return
        ensureApprovalChannel(context)

        val deadline = expiresAtMs.takeIf { it > 0L }
            ?: (System.currentTimeMillis() + approval.expiresIn * 1000L)
        val remaining = deadline - System.currentTimeMillis()
        if (remaining <= 0L) {
            cancelApproval(context, approval.id)
            return
        }

        val open = openApprovalFor(context, approval.id)

        // RemoteInput's result PendingIntent must be MUTABLE on Android 12+.
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        val extras = Intent().apply {
            putExtra(ApprovalActionReceiver.EXTRA_ID, approval.id)
            putExtra(ApprovalActionReceiver.EXTRA_KIND, approval.kind)
            putExtra(ApprovalActionReceiver.EXTRA_DETAIL, approval.detail)
            putExtra(ApprovalActionReceiver.EXTRA_IP, approval.ip)
            putExtra(ApprovalActionReceiver.EXTRA_USER_AGENT, approval.userAgent)
            putExtra(ApprovalActionReceiver.EXTRA_EXPIRES_AT, deadline)
        }
        val deny = PendingIntent.getBroadcast(
            context,
            approvalNotificationId(approval.id),
            Intent(context, ApprovalActionReceiver::class.java).apply {
                action = ApprovalActionReceiver.ACTION_DENY
                putExtras(extras)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val approve = PendingIntent.getBroadcast(
            context,
            approvalNotificationId(approval.id) + 1,
            Intent(context, ApprovalActionReceiver::class.java).apply {
                action = ApprovalActionReceiver.ACTION_APPROVE
                putExtras(extras)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or mutable
        )
        val reply = RemoteInput.Builder(ApprovalActionReceiver.EXTRA_CODE)
            .setLabel(context.getString(R.string.approvals_code_hint))
            .build()

        val kindTitle = context.getString(
            if (approval.isLogin) R.string.approvals_push_title_login
            else R.string.approvals_push_title_sudo
        )
        val meta = listOf(approval.ip, approval.userAgent)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        val summary = listOf(approval.detail, meta)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        val bigText = buildString {
            if (approval.detail.isNotBlank()) append(approval.detail)
            if (meta.isNotBlank()) {
                if (isNotEmpty()) append('\n')
                append(meta)
            }
            if (!errorText.isNullOrBlank()) {
                if (isNotEmpty()) append("\n\n")
                append(errorText)
            }
            append('\n')
            append(context.getString(R.string.approvals_push_hint))
        }

        val builder = NotificationCompat.Builder(context, APPROVAL_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(kindTitle)
            .setContentText(summary.ifBlank { kindTitle })
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setAutoCancel(true)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setOnlyAlertOnce(errorText.isNullOrBlank())
            .setTimeoutAfter(remaining)
            .addAction(
                0,
                context.getString(R.string.approvals_deny),
                deny
            )
            .addAction(
                NotificationCompat.Action.Builder(
                    0,
                    context.getString(R.string.approvals_approve),
                    approve
                ).addRemoteInput(reply).setAllowGeneratedReplies(false).build()
            )

        NotificationManagerCompat.from(context)
            .notify(approvalNotificationId(approval.id), builder.build())
    }

    /**
     * Replaces a pending-approval notification with its outcome.
     *
     * This is NOT just cosmetic. After an inline reply Android holds the
     * notification open (`LIFETIME_EXTENDED_BY_DIRECT_REPLY`) until the app
     * posts an update with the same notification id; a bare `cancel()` is
     * ignored while that hold is active. The old code cancelled on success, so
     * the shade kept showing the request (and its reply field) as if nothing
     * had happened. Posting a short-lived result both releases the hold and
     * leaves a visible answer for [timeoutMs], which matters because a toast
     * is drawn behind the notification shade.
     */
    @SuppressLint("MissingPermission")
    fun showApprovalResult(
        context: Context,
        id: Long,
        outcome: CharSequence,
        detail: CharSequence,
        timeoutMs: Long
    ) {
        if (id <= 0L || !canPost(context)) return
        ensureApprovalChannel(context)

        val builder = NotificationCompat.Builder(context, APPROVAL_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(outcome)
            .setAutoCancel(true)
            .setContentIntent(openApprovalList(context))
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .setTimeoutAfter(timeoutMs)
        if (detail.isNotBlank()) {
            builder
                .setContentText(detail)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
        }

        NotificationManagerCompat.from(context)
            .notify(approvalNotificationId(id), builder.build())
    }

    /** Removes the notification for a request that was handled elsewhere. */
    fun cancelApproval(context: Context, id: Long) {
        NotificationManagerCompat.from(context).cancel(approvalNotificationId(id))
    }

    /**
     * Opens the approval screen focused on [id]: the screen refreshes first,
     * then asks for the consent code for exactly this request. A tap on the
     * notification therefore always reaches a working input, even if the
     * shade does not offer the inline reply field.
     */
    private fun openApprovalFor(context: Context, id: Long): PendingIntent =
        PendingIntent.getActivity(
            context,
            approvalNotificationId(id),
            Intent(context, ApprovalCenterActivity::class.java).apply {
                // A per-request data URI keeps PendingIntents for different
                // requests distinct: extras are ignored when the system compares
                // intents, so two requests sharing a request code would
                // otherwise resolve to the same PendingIntent.
                data = Uri.parse("spark://approvals/$id")
                putExtra(ApprovalCenterActivity.EXTRA_APPROVAL_ID, id)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    /** Plain "open the list" intent for a finished request. */
    private fun openApprovalList(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            1,
            Intent(context, ApprovalCenterActivity::class.java).apply {
                data = Uri.parse("spark://approvals")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
}
