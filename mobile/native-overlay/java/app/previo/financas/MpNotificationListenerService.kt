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
 * Reads two different notification sources to log a draft transaction the
 * instant money moves, without the user opening anything:
 *
 * 1. Mercado Pago's own app notifications — reliable for money RECEIVED
 *    (confirmed on a real device: MP pushes "Seu dinheiro já está
 *    disponível" the moment a Pix lands), but MP does NOT push a system
 *    notification when the user SENDS a payment from inside its own app —
 *    only an email receipt arrives for that case (also confirmed on-device).
 *
 * 2. Gmail's notifications for that email receipt — used ONLY as a
 *    fallback to catch outgoing payments, which is the gap MP's own app
 *    leaves open. To avoid double-logging the same movement, only emails
 *    with a clear "sent/paid" signal are used here; anything that looks
 *    like a receipt confirmation is ignored on this path, since MP's app
 *    notification already covers it.
 *
 * This only works once the user has granted "Notification access" to Previo
 * in Android Settings (see AuthBridgePlugin.openNotificationAccessSettings) —
 * there is no way to ask for this permission from inside the app itself.
 *
 * Mercado Pago's Android package name was confirmed on a real device as
 * `com.mercadopago.wallet` (matches the Play Store listing's `id=` param).
 * `com.mercadolibre.android.wallet` is kept as a fallback in case a
 * different build/region ships under that name instead.
 *
 * KNOWN LIMITATION: the Gmail-based path only recognizes the email format
 * seen so far for a person-to-person Pix sent ("Seu Pix foi enviado...").
 * Other outgoing movements (QR code purchases, boleto payments, card
 * purchases) may arrive in a differently worded email, or not at all — if
 * those aren't being captured, the parsing/keyword list below needs an
 * example of that email's text to extend it.
 */
class MpNotificationListenerService : NotificationListenerService() {

    companion object {
        val MP_PACKAGE_CANDIDATES = setOf(
            "com.mercadopago.wallet",
            "com.mercadolibre.android.wallet"
        )
        const val GMAIL_PACKAGE = "com.google.android.gm"

        const val CHANNEL_ID = "previo_auto_launch"
        const val EXTRA_TRANSACTION_ID = "transaction_id"
        const val EXTRA_NEEDS_VALUE = "needs_value"
        const val REMOTE_INPUT_KEY = "reply_label"

        // Matches "R$ 1.234,56", "R$1,20", "R$ 65" etc.
        private val AMOUNT_PATTERN = Pattern.compile("R\\$\\s?([0-9]{1,3}(?:\\.[0-9]{3})*(?:,[0-9]{2})?)")

        // A date/time line like "Segunda-feira, 07 de dezembro de 2026, às
        // 00:14:16." reliably separates the transaction summary from the
        // recipient's name in Mercado Pago's Pix-sent email — used as an
        // anchor to pull that name out for the transaction description.
        private val DATE_LINE_PATTERN = Pattern.compile(
            "(?i)(segunda|terça|quarta|quinta|sexta|sábado|domingo)-feira|\\d{1,2}:\\d{2}:\\d{2}"
        )
        private val NON_NAME_LINE_PREFIXES = listOf(
            "cpf", "cnpj", "banco", "agência", "agencia", "número da conta",
            "numero da conta", "tipo:", "conta corrente", "conta poupança"
        )

        private val OUTGOING_WORDS = listOf(
            "foi enviado", "enviado", "pagamento realizado", "compra aprovada",
            "pago", "debitado", "transferência enviada"
        )
        private val INCOME_WORDS = listOf(
            "recebeu", "recebido", "depositou", "creditado", "disponível", "caiu"
        )

        // A stricter subset of OUTGOING_WORDS, specific enough to trust even
        // without a parsed amount confirming it's really a transaction email
        // (unlike generic words such as "pago" or "debitado", which are common
        // enough in unrelated copy that acting on them alone risks false
        // positives). Used only as the gate for the Gmail no-amount fallback.
        private val STRONG_OUTGOING_PHRASES = listOf(
            "foi enviado", "pix enviado", "transferência enviada"
        )

        private fun parseAmount(raw: String): Double? {
            val m = AMOUNT_PATTERN.matcher(raw)
            if (!m.find()) return null
            val numeric = m.group(1) ?: return null
            // "1.234,56" -> "1234.56"
            val normalized = numeric.replace(".", "").replace(",", ".")
            return normalized.toDoubleOrNull()
        }

        // Used only for the Mercado Pago app's own notifications. Checks both
        // directions explicitly (rather than just "does it mention receiving")
        // since a notification could in principle mention both the receiving
        // and a running balance, etc. — an explicit outgoing signal wins.
        private fun looksLikeIncome(raw: String): Boolean {
            val lower = raw.lowercase()
            val hasOutgoing = OUTGOING_WORDS.any { lower.contains(it) }
            val hasIncome = INCOME_WORDS.any { lower.contains(it) }
            return hasIncome && !hasOutgoing
        }

        private fun extractRecipientName(text: String): String? {
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val dateLineIdx = lines.indexOfFirst { DATE_LINE_PATTERN.matcher(it).find() }
            if (dateLineIdx == -1 || dateLineIdx + 1 >= lines.size) return null
            val candidate = lines[dateLineIdx + 1]
            val candidateLower = candidate.lowercase()
            if (NON_NAME_LINE_PREFIXES.any { candidateLower.startsWith(it) }) return null
            return candidate
        }

        private fun extractCombinedText(sbn: StatusBarNotification): String {
            val extras = sbn.notification.extras
            val parts = mutableListOf<String>()
            extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.let { parts += it }
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.let { parts += it }
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.let { parts += it }
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.let { parts += it }
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { parts += it.toString() }
            return parts.joinToString("\n").trim()
        }
    }

    private val executor = Executors.newSingleThreadExecutor()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!SupabaseBridge.hasSession(applicationContext)) return // not logged in on this device yet
        if (NotificationDedup.alreadyProcessed(applicationContext, sbn.key)) return

        when (sbn.packageName) {
            in MP_PACKAGE_CANDIDATES -> handleMpAppNotification(sbn)
            GMAIL_PACKAGE -> handleGmailNotification(sbn)
            else -> return
        }
    }

    private fun handleMpAppNotification(sbn: StatusBarNotification) {
        val combined = extractCombinedText(sbn)
        if (combined.isBlank()) return
        val amount = parseAmount(combined) ?: return // not a transaction notification (e.g. a marketing push)
        val isIncome = looksLikeIncome(combined)

        NotificationDedup.markProcessed(applicationContext, sbn.key)
        executor.execute { logDraftTransaction(combined, amount, isIncome, combined) }
    }

    // Fallback path for payments SENT from the Mercado Pago app, which (as
    // confirmed on a real device) doesn't push its own notification for
    // that case — only an email receipt arrives. Only acts on a clear
    // outgoing signal; anything else (including a receiving confirmation
    // that might also arrive by email) is ignored here to avoid duplicating
    // what handleMpAppNotification() already logged.
    //
    // Gmail doesn't always include the email's full body in the notification
    // extras (confirmed on-device: sometimes it's just the subject line, no
    // amount) — when that happens but the wording still clearly says a
    // payment was sent, a placeholder draft is logged anyway (value R$0) and
    // the follow-up notification asks for both the value and the name, so
    // the event is never silently missed even when the amount can't be
    // auto-filled.
    private fun handleGmailNotification(sbn: StatusBarNotification) {
        val combined = extractCombinedText(sbn)
        if (combined.isBlank()) return
        if (!combined.contains("mercado pago", ignoreCase = true)) return

        val amount = parseAmount(combined)
        val lower = combined.lowercase()
        val needsValue: Boolean
        val finalAmount: Double
        when {
            amount != null && OUTGOING_WORDS.any { lower.contains(it) } -> {
                needsValue = false
                finalAmount = amount
            }
            amount == null && STRONG_OUTGOING_PHRASES.any { lower.contains(it) } -> {
                needsValue = true
                finalAmount = 0.0
            }
            else -> return // not enough signal either way — ignore rather than risk a false positive
        }

        val description = extractRecipientName(combined) ?: "Pagamento Mercado Pago"

        NotificationDedup.markProcessed(applicationContext, sbn.key)
        executor.execute {
            logDraftTransaction(description, finalAmount, isIncome = false, detailText = combined, needsValue = needsValue)
        }
    }

    private fun logDraftTransaction(
        description: String,
        amount: Double,
        isIncome: Boolean,
        detailText: String,
        needsValue: Boolean = false
    ) {
        val userId = SupabaseBridge.userId(applicationContext) ?: return
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date())

        val body = JSONObject().apply {
            put("user_id", userId)
            put("date", today)
            put("type", if (isIncome) "entrada" else "saída")
            put("category", "A revisar")
            put("description", if (needsValue) "$description (valor a confirmar)" else description)
            put("value", amount)
            put("recurring", false)
            put("pontual", false)
            put("va", false)
        }

        val insertedId = SupabaseBridge.insertTransaction(applicationContext, body) ?: return
        showReviewNotification(insertedId, detailText, amount, isIncome, needsValue)
    }

    // A high-priority notification with an inline text-reply action — tapping
    // the reply lets the user type the real name/category (and, when the
    // amount wasn't auto-detected, the value too) without opening the app,
    // same gesture as replying to a text message.
    private fun showReviewNotification(
        transactionId: String,
        rawText: String,
        amount: Double,
        isIncome: Boolean,
        needsValue: Boolean = false
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = android.app.NotificationChannel(
                CHANNEL_ID, "Lançamentos automáticos", android.app.NotificationManager.IMPORTANCE_HIGH
            )
            (getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager)
                .createNotificationChannel(channel)
        }

        val remoteInput = RemoteInput.Builder(REMOTE_INPUT_KEY)
            .setLabel(if (needsValue) "Valor e nome (ex: 15 Mercado)" else "Nome ou categoria")
            .build()

        val replyIntent = Intent(this, ReplyReceiver::class.java).apply {
            putExtra(EXTRA_TRANSACTION_ID, transactionId)
            putExtra(EXTRA_NEEDS_VALUE, needsValue)
        }
        val flags = PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val replyPendingIntent = PendingIntent.getBroadcast(
            this, transactionId.hashCode(), replyIntent, flags
        )

        val action = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_edit, "Ajustar nome", replyPendingIntent
        ).addRemoteInput(remoteInput).build()

        val verb = if (isIncome) "recebido" else "pago"
        val contentTitle = if (needsValue) {
            "Previo: pagamento enviado (valor não identificado)"
        } else {
            val valueStr = String.format(java.util.Locale("pt", "BR"), "R$ %.2f", amount)
            "Previo: $valueStr $verb lançado"
        }
        val contentText = if (needsValue) {
            "Toque em \"Ajustar nome\" e diga o valor e o nome, ex: \"15 Mercado\"."
        } else {
            "Toque em \"Ajustar nome\" pra dizer o que foi, ou deixe \"A revisar\"."
        }

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(rawText))
            .addAction(action)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        NotificationManagerCompat.from(this).notify(transactionId.hashCode(), notification)
    }
}
