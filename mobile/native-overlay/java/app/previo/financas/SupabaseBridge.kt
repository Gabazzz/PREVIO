package app.previo.financas

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * All the direct-to-Supabase REST calls used by the native side of Previo.
 * Deliberately a plain singleton (not tied to a Service or Activity
 * instance) so it works the same whether it's called from the
 * NotificationListenerService the moment a payment happens, or later from
 * ReplyReceiver when the user taps "Ajustar nome" — by then the listener
 * service instance that originally saw the notification may well be gone;
 * this object only needs SharedPreferences + the network, both of which
 * outlive any one component.
 */
object SupabaseBridge {
    private const val SUPABASE_URL = "https://grjovgjhnmglvtclpwvs.supabase.co"
    private const val SUPABASE_ANON_KEY =
        "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6Imdyam92Z2pobm1nbHZ0Y2xwd3ZzIiwicm9sZSI6ImFub24iLCJpYXQiOjE3Nzk3NTgzMTIsImV4cCI6MjA5NTMzNDMxMn0.ngTL5_rJ0NnCyRBuwKcSylnQBp6kNDFo5-73o5dPat4"

    data class RestResponse(val code: Int, val bodyText: String)

    private fun prefs(context: Context) =
        context.getSharedPreferences(AuthBridgePlugin.PREFS_NAME, Context.MODE_PRIVATE)

    fun hasSession(context: Context): Boolean {
        val p = prefs(context)
        return p.getString(AuthBridgePlugin.KEY_ACCESS_TOKEN, null) != null &&
            p.getString(AuthBridgePlugin.KEY_REFRESH_TOKEN, null) != null &&
            p.getString(AuthBridgePlugin.KEY_USER_ID, null) != null
    }

    fun userId(context: Context): String? =
        prefs(context).getString(AuthBridgePlugin.KEY_USER_ID, null)

    // Inserts a transaction, transparently refreshing the access token once
    // if it's expired. Returns the inserted row's id, or null on failure.
    fun insertTransaction(context: Context, body: JSONObject): String? {
        var accessToken = prefs(context).getString(AuthBridgePlugin.KEY_ACCESS_TOKEN, null) ?: return null

        var response = post(accessToken, body)
        if (response?.code == 401) {
            accessToken = refreshAndPersist(context) ?: return null
            response = post(accessToken, body)
        }
        if (response == null || response.code !in 200..299) return null

        return runCatching {
            JSONArray(response.bodyText).getJSONObject(0).getString("id")
        }.getOrNull()
    }

    // Updates a previously-inserted draft (e.g. once the user supplies the
    // real description/category). Fire-and-forget: a failure here just
    // leaves the transaction as "A revisar" for the user to fix by hand.
    fun updateTransaction(context: Context, id: String, fields: JSONObject) {
        var accessToken = prefs(context).getString(AuthBridgePlugin.KEY_ACCESS_TOKEN, null) ?: return

        var code = patch(accessToken, id, fields)
        if (code == 401) {
            accessToken = refreshAndPersist(context) ?: return
            patch(accessToken, id, fields)
        }
    }

    private fun post(accessToken: String, body: JSONObject): RestResponse? = runCatching {
        val conn = URL("$SUPABASE_URL/rest/v1/transactions").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("apikey", SUPABASE_ANON_KEY)
        conn.setRequestProperty("Authorization", "Bearer $accessToken")
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Prefer", "return=representation")
        OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.let { BufferedReader(InputStreamReader(it)).readText() } ?: ""
        conn.disconnect()
        RestResponse(code, text)
    }.getOrNull()

    private fun patch(accessToken: String, id: String, fields: JSONObject): Int = runCatching {
        val conn = URL("$SUPABASE_URL/rest/v1/transactions?id=eq.$id").openConnection() as HttpURLConnection
        conn.requestMethod = "PATCH"
        conn.doOutput = true
        conn.setRequestProperty("apikey", SUPABASE_ANON_KEY)
        conn.setRequestProperty("Authorization", "Bearer $accessToken")
        conn.setRequestProperty("Content-Type", "application/json")
        OutputStreamWriter(conn.outputStream).use { it.write(fields.toString()) }
        val code = conn.responseCode
        conn.disconnect()
        code
    }.getOrDefault(-1)

    private fun refreshAndPersist(context: Context): String? {
        val refreshToken = prefs(context).getString(AuthBridgePlugin.KEY_REFRESH_TOKEN, null) ?: return null
        val pair = runCatching {
            val conn = URL("$SUPABASE_URL/auth/v1/token?grant_type=refresh_token")
                .openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("apikey", SUPABASE_ANON_KEY)
            conn.setRequestProperty("Content-Type", "application/json")
            val body = JSONObject().put("refresh_token", refreshToken)
            OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return@runCatching null
            }
            val text = BufferedReader(InputStreamReader(conn.inputStream)).readText()
            conn.disconnect()
            val json = JSONObject(text)
            Pair(json.getString("access_token"), json.getString("refresh_token"))
        }.getOrNull() ?: return null

        prefs(context).edit()
            .putString(AuthBridgePlugin.KEY_ACCESS_TOKEN, pair.first)
            .putString(AuthBridgePlugin.KEY_REFRESH_TOKEN, pair.second)
            .apply()
        return pair.first
    }

    fun guessCategory(label: String): String {
        val lower = label.lowercase()
        return when {
            listOf("mercado", "supermercado", "açaí", "lanche", "restaurante", "pizza").any { lower.contains(it) } -> "Alimentação"
            listOf("uber", "99", "ônibus", "passagem", "gasolina").any { lower.contains(it) } -> "Transporte"
            listOf("aluguel", "energia", "água", "internet", "condomínio").any { lower.contains(it) } -> "Moradia"
            listOf("farmácia", "remédio", "médico").any { lower.contains(it) } -> "Saúde"
            listOf("cinema", "jogo", "streaming").any { lower.contains(it) } -> "Lazer"
            else -> "Outros"
        }
    }
}
