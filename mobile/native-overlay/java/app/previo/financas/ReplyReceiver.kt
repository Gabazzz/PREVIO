package app.previo.financas

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Handles the inline reply from the "Ajustar nome" action on the auto-launch
 * notification. Runs as its own receiver (not inside the listener service)
 * so it works even if Android has already torn down the service instance
 * that originally logged the transaction.
 *
 * Normally the reply is just the real name/category. But when the
 * transaction was logged from a Gmail notification that didn't carry a
 * parseable amount (see MpNotificationListenerService.EXTRA_NEEDS_VALUE),
 * the reply is expected to carry the value too — e.g. "15 Mercado" — and is
 * parsed as <valor> <nome> instead.
 */
class ReplyReceiver : BroadcastReceiver() {

    // Accepts "15 Mercado", "R$15,50 Mercado", "15.50 Mercado", or no leading
    // number at all (in which case the whole reply is just taken as the name
    // and the value is left untouched — better than discarding what the user
    // did type).
    private val LEADING_VALUE_PATTERN =
        Regex("^(?:R\\$\\s?)?([0-9]+(?:[.,][0-9]{1,2})?)\\s*(.*)$")

    private fun parseValueAndDescription(label: String): Pair<Double?, String> {
        val m = LEADING_VALUE_PATTERN.find(label) ?: return Pair(null, label)
        val value = m.groupValues[1].replace(",", ".").toDoubleOrNull() ?: return Pair(null, label)
        val rest = m.groupValues[2].trim()
        return Pair(value, rest.ifEmpty { "Pagamento Mercado Pago" })
    }

    override fun onReceive(context: Context, intent: Intent) {
        val transactionId = intent.getStringExtra(MpNotificationListenerService.EXTRA_TRANSACTION_ID)
            ?: return
        val needsValue = intent.getBooleanExtra(MpNotificationListenerService.EXTRA_NEEDS_VALUE, false)
        val label = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(MpNotificationListenerService.REMOTE_INPUT_KEY)
            ?.toString()?.trim()
            ?: return
        if (label.isEmpty()) return

        val pendingResult = goAsync()
        Executors.newSingleThreadExecutor().execute {
            try {
                var confirmationText = label
                val fields = JSONObject()
                if (needsValue) {
                    val (value, description) = parseValueAndDescription(label)
                    fields.put("description", description)
                    fields.put("category", SupabaseBridge.guessCategory(description))
                    if (value != null) {
                        fields.put("value", value)
                        confirmationText = "R$ %.2f %s".format(java.util.Locale("pt", "BR"), value, description)
                    }
                    // If no value was typed, the field is left out entirely —
                    // the placeholder value already saved stays as-is, still
                    // editable normally inside the app later.
                } else {
                    fields.put("description", label)
                    fields.put("category", SupabaseBridge.guessCategory(label))
                }
                SupabaseBridge.updateTransaction(context, transactionId, fields)
                confirmInNotification(context, transactionId, confirmationText)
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
