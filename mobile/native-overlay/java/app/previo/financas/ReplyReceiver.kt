package app.previo.financas

import android.app.NotificationManager
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Handles the inline reply from the "Ajustar nome" action on the auto-launch
 * notification. Runs as its own receiver (not inside the listener service)
 * so it works even if Android has already torn down the service instance
 * that originally logged the transaction.
 */
class ReplyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val transactionId = intent.getStringExtra(MpNotificationListenerService.EXTRA_TRANSACTION_ID)
            ?: return
        val label = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(MpNotificationListenerService.REMOTE_INPUT_KEY)
            ?.toString()?.trim()
            ?: return
        if (label.isEmpty()) return

        val pendingResult = goAsync()
        Executors.newSingleThreadExecutor().execute {
            try {
                val fields = JSONObject().apply {
                    put("description", label)
                    put("category", SupabaseBridge.guessCategory(label))
                }
                SupabaseBridge.updateTransaction(context, transactionId, fields)
                confirmInNotification(context, transactionId, label)
            } finally {
                pendingResult.finish()
            }
        }
    }

    // Replaces the reply action with a plain "lançado como <nome>" message,
    // the same way messaging apps confirm a sent reply inline.
    private fun confirmInNotification(context: Context, transactionId: String, label: String) {
        val notification = NotificationCompat.Builder(context, MpNotificationListenerService.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Previo")
            .setContentText("Lançado como \"$label\".")
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(transactionId.hashCode(), notification)
    }
}
