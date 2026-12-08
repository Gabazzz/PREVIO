/* ==========================================================================
   Previo HUD — Native Bridge (Android auto-capture)
   ==========================================================================
   Only relevant when this same web app is running wrapped in the native
   Android shell (see /mobile) instead of as a plain PWA in a browser tab —
   window.Capacitor only exists there. Everything here is a no-op in a
   regular browser, so this file is safe to import unconditionally.

   Keeps the native side's copy of the Supabase session current, so the
   NotificationListenerService (which runs detached from any WebView, often
   with the app fully closed) can call the Supabase REST API on its own the
   instant a Mercado Pago payment notification arrives, without needing the
   app open at all. See mobile/native-overlay for the Kotlin side. */

import { supabase } from './supabase-client.js';

export function isNativePlatform() {
  return !!(window.Capacitor && window.Capacitor.isNativePlatform && window.Capacitor.isNativePlatform());
}

function authBridge() {
  return window.Capacitor && window.Capacitor.Plugins && window.Capacitor.Plugins.AuthBridge;
}

async function syncSessionToNative(session) {
  const bridge = authBridge();
  if (!bridge || !session) return;
  try {
    await bridge.storeSession({
      access_token: session.access_token,
      refresh_token: session.refresh_token,
      user_id: session.user.id
    });
  } catch (e) {
    // Non-fatal — the in-app flows still work normally either way; only the
    // background auto-capture would be stale until the next successful sync.
    console.warn('[native-bridge] falha ao sincronizar sessão nativa', e);
  }
}

async function clearNativeSession() {
  const bridge = authBridge();
  if (!bridge) return;
  try {
    await bridge.clearSession();
  } catch (e) {
    console.warn('[native-bridge] falha ao limpar sessão nativa', e);
  }
}

export function initNativeBridge() {
  if (!isNativePlatform()) return;

  // Covers login, app reopen with a cached session, and silent token
  // refreshes — the native side always ends up with a usable, current token.
  supabase.auth.onAuthStateChange((event, session) => {
    if (event === 'SIGNED_OUT') {
      clearNativeSession();
    } else if (session) {
      syncSessionToNative(session);
    }
  });

  // Covers the case where the app was already logged in before this code
  // ran (e.g. a returning user opening the native app).
  supabase.auth.getSession().then(({ data }) => {
    if (data && data.session) syncSessionToNative(data.session);
  });
}

export async function isNotificationAccessGranted() {
  const bridge = authBridge();
  if (!bridge) return false;
  try {
    const { granted } = await bridge.isNotificationAccessGranted();
    return !!granted;
  } catch (e) {
    return false;
  }
}

export async function openNotificationAccessSettings() {
  const bridge = authBridge();
  if (!bridge) return;
  await bridge.openNotificationAccessSettings();
}

export async function ensurePostNotificationsPermission() {
  const bridge = authBridge();
  if (!bridge) return true;
  try {
    const current = await bridge.isPostNotificationsGranted();
    if (current.granted) return true;
    const result = await bridge.requestPostNotifications();
    return !!result.granted;
  } catch (e) {
    return false;
  }
}
