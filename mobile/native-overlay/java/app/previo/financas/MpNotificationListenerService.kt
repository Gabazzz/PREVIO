package app.previo.financas

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.regex.Pattern

/**
 * Reads the Mercado Pago app's own push notifications the instant a payment
 * happens, and logs a draft transaction in Previo without the user opening
 * anything — exactly what makes this "automatic" instead of "a reminder to
 * go log it later".
 *
 * This only works once the user has granted "Notification access" to Previo
 * in Android Settings (see AuthBridgePlugin.openNotificationAccessSettings) —
 * there is no way to ask for this permission from inside the app itself.
 *
 * IMPORTANT: Mercado Pago's Android package name is assumed below as
 * `com.mercadopago.wallet`. If notifications aren't being picked up, the
 * real package name needs confirming (Settings > Apps > Mercado Pago, or
 * `adb shell dumpsys notification` while a notification is showing) and
 * MP_PACKAGE_CANDIDATES updated accordingly.
 */
class MpNotificationListenerService : NotificationListenerService() {

    companion object {
        val MP_PACKAGE_CANDIDATES = setOf(
            "com.mercadopago.wallet",
            "com.mercadolibre.android.wallet"
        )

        const val CHANNEL_ID = "previo_auto_launch"
        const val EXTRA_TRANSACTION_ID = "transaction_id"
        const val REMOTE_INPUT_KEY = "reply_label"

        // Matches "R$ 1.234,56", "R$1,20", "R$ 65" etc.
        private val AMOUNT_PATTERN = Pattern.compile("R\\$\\s?([0-9]{1,3}(?:\\.[0-9]{3})*(?:,[0-9]{2})?)")

        private fun parseAmount(raw: String): Double? {
            val m = AMOUNT_PATTERN.matcher(raw)
            if (!m.find()) return null
            val numeric = m.group(1) ?: return null
            // "1.234,56" -> "1234.56"
            val normalized = numeric.replace(".", "").replace(",", ".")
            return normalized.toDoubleOrNull()
        }

        private fun looksLikeIncome(raw: String): Boolean {
            val lower = raw.lowercase()
            return lower.contains("recebeu") || lower.contains("recebido")
        }
    }

    private val executor = Executors.newSingleThreadExecutor()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName !in MP_PACKAGE_CANDIDATES) return
        if (!SupabaseBridge.hasSession(applicationContext)) return // not logged in on this device yet

        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val combined = "$title $text".trim()
        if (combined.isBlank()) return

        val amount = parseAmount(combined) ?: return // not a transaction notification (e.g. a marketing push)
        val isIncome = looksLikeIncome(combined)

        executor.execute { logDraftTransaction(combined, amount, isIncome) }
    }

    private fun logDraftTransaction(rawText: String, amount: Double, isIncome: Boolean) {
        val userId = SupabaseBridge.userId(applicationContext) ?: return
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date())

        val body = JSONObject().apply {
            put("user_id", userId)
            put("date", today)
            put("type", if (isIncome) "entrada" else "saída")
            put("category", "A revisar")
            put("description", rawText)
            put("value", amount)
            put("recurring", false)
            put("pontual", false)
            put("va", false)
        }

        val insertedId = SupabaseBridge.insertTransaction(applicationContext, body) ?: return
        showReviewNotification(insertedId, rawText, amount, isIncome)
    }

    // A high-priority notification with an inline text-reply action — tapping
    // the reply lets the user type the real name/category without opening
    // the app, same gesture as replying to a text message.
    private fun showReviewNotification(transactionId: String, rawText: String, amount: Double, isIncome: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = android.app.NotificationChannel(
                CHANNEL_ID, "Lançamentos automáticos", android.app.NotificationManager.IMPORTANCE_HIGH
            )
            (getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager)
                .createNotificationChannel(channel)
        }

        val remoteInput = RemoteInput.Builder(REMOTE_INPUT_KEY)
            .setLabel("Nome ou categoria")
            .build()

        val replyIntent = Intent(this, ReplyReceiver::class.java).apply {
            putExtra(EXTRA_TRANSACTION_ID, transactionId)
        }
        val flags = PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val replyPendingIntent = PendingIntent.getBroadcast(
            this, transactionId.hashCode(), replyIntent, flags
        )

        val action = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_edit, "Ajustar nome", replyPendingIntent
        ).addRemoteInput(remoteInput).build()

        val verb = if (isIncome) "recebido" else "pago"
        val valueStr = String.format(java.util.Locale("pt", "BR"), "R$ %.2f", amount)

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Previo: $valueStr $verb lançado")
            .setContentText("Toque em \"Ajustar nome\" pra dizer o que foi, ou deixe \"A revisar\".")
            .setStyle(NotificationCompat.BigTextStyle().bigText(rawText))
            .addAction(action)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        NotificationManagerCompat.from(this).notify(transactionId.hashCode(), notification)
    }
}
