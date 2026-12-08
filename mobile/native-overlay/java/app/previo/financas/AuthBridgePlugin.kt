package app.previo.financas

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import com.getcapacitor.annotation.Permission
import com.getcapacitor.annotation.PermissionCallback

/**
 * Bridges the logged-in Supabase session from the web app (JS) into native
 * SharedPreferences, so the NotificationListenerService — which runs
 * detached from any WebView, possibly with the app fully closed — can call
 * the Supabase REST API on its own to log a transaction the instant a
 * Mercado Pago notification arrives.
 *
 * Also exposes small helpers for the Previo settings screen: checking
 * whether "Notification access" is granted, and opening the system screen
 * where the user grants it (Android has no in-app prompt for this one —
 * it always requires a trip to Settings).
 */
@CapacitorPlugin(
    name = "AuthBridge",
    permissions = [
        Permission(strings = ["android.permission.POST_NOTIFICATIONS"], alias = "postNotifications")
    ]
)
class AuthBridgePlugin : Plugin() {

    companion object {
        const val PREFS_NAME = "previo_native_bridge"
        const val KEY_ACCESS_TOKEN = "access_token"
        const val KEY_REFRESH_TOKEN = "refresh_token"
        const val KEY_USER_ID = "user_id"
    }

    // Called by the web app right after login, and again whenever Supabase
    // silently refreshes the session — keeps the native copy of the tokens
    // current without the user doing anything.
    @PluginMethod
    fun storeSession(call: PluginCall) {
        val accessToken = call.getString("access_token")
        val refreshToken = call.getString("refresh_token")
        val userId = call.getString("user_id")

        if (accessToken == null || refreshToken == null || userId == null) {
            call.reject("access_token, refresh_token e user_id são obrigatórios")
            return
        }

        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ACCESS_TOKEN, accessToken)
            .putString(KEY_REFRESH_TOKEN, refreshToken)
            .putString(KEY_USER_ID, userId)
            .apply()

        call.resolve()
    }

    // Called on logout, so a stale session can't keep logging transactions
    // under the previous user.
    @PluginMethod
    fun clearSession(call: PluginCall) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
        call.resolve()
    }

    @PluginMethod
    fun isNotificationAccessGranted(call: PluginCall) {
        val enabled = NotificationManagerCompat.getEnabledListenerPackages(context)
            .contains(context.packageName)
        val result = JSObject()
        result.put("granted", enabled)
        call.resolve(result)
    }

    // Notification Listener access can only be granted from this specific
    // system settings screen — there is no runtime permission dialog for it.
    @PluginMethod
    fun openNotificationAccessSettings(call: PluginCall) {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        call.resolve()
    }

    @PluginMethod
    fun isPostNotificationsGranted(call: PluginCall) {
        val result = JSObject()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.POST_NOTIFICATIONS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            result.put("granted", granted)
        } else {
            // Below Android 13 this permission doesn't exist — notifications
            // just work once the app is installed.
            result.put("granted", true)
        }
        call.resolve(result)
    }

    @PluginMethod
    fun requestPostNotifications(call: PluginCall) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissionForAlias("postNotifications", call, "postNotificationsCallback")
        } else {
            val result = JSObject()
            result.put("granted", true)
            call.resolve(result)
        }
    }

    @PermissionCallback
    private fun postNotificationsCallback(call: PluginCall) {
        val result = JSObject()
        result.put(
            "granted",
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                androidx.core.content.ContextCompat.checkSelfPermission(
                    context, android.Manifest.permission.POST_NOTIFICATIONS
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        )
        call.resolve(result)
    }
}
