/* ==========================================================================
   Previo HUD — Initialization
   ========================================================================== */

import { DOM } from './dom.js';
import { getCurrentUser } from './supabase-client.js';
import { transactions } from './state.js';
import { loadData } from './data.js';
import { setupEventListeners } from './events.js';
import { populateMonthSelector, processAndRenderAll } from './render.js';
import { initDateFilterState } from './date-filter.js';
import { setupOfflineListeners, updateOfflineBanner } from './offline-ui.js';
import { initNativeBridge } from './native-bridge.js';

export async function initApp() {
  document.getElementById('screen-reset-password').style.display = 'none';

  // No-op outside the native Android shell. Set up before the login check so
  // it's already listening the moment a user signs in, not just when they
  // were already logged in on app start.
  initNativeBridge();

  // getCurrentUser() falls back to the locally persisted session when there's
  // no network, so a logged-in user reopening the app offline still gets in.
  const user = await getCurrentUser();
  if (!user) {
    document.getElementById('screen-auth').style.display = 'flex';
    document.getElementById('screen-load-error').style.display = 'none';
    document.querySelector('.phone-viewport').style.display = 'none';
    hideLoadingSplash();
    return;
  }
  document.getElementById('screen-auth').style.display = 'none';

  const loaded = await loadData();
  if (!loaded) {
    // Falha de rede/Supabase: NUNCA tratar como "usuário novo" (mostraria onboarding
    // e arriscaria duplicar o saldo inicial). Mostra tela de erro com retry.
    document.querySelector('.phone-viewport').style.display = 'none';
    document.getElementById('screen-load-error').style.display = 'flex';
    hideLoadingSplash();
    const btnRetry = document.getElementById('btn-retry-load');
    if (btnRetry) btnRetry.onclick = () => {
      document.getElementById('screen-load-error').style.display = 'none';
      showLoadingSplash();
      initApp();
    };
    return;
  }

  document.getElementById('screen-load-error').style.display = 'none';
  document.querySelector('.phone-viewport').style.display = 'flex';

  setupEventListeners();
  setupOfflineListeners();
  populateMonthSelector();
  initDateFilterState();
  updateOfflineBanner();

  if (transactions.length === 0) {
    // A genuinely new account — the welcome/"COMEÇAR RADAR" step is only
    // ever meant to be seen once, right here, never as a loading flash.
    DOM.screenOnboarding.style.display = 'flex';
    DOM.onboardingStep1.style.display = 'block';
    DOM.onboardingStep2.style.display = 'none';
    DOM.onboardingStep3.style.display = 'none';
    DOM.onboardingStep4.style.display = 'none';
  } else {
    DOM.screenOnboarding.style.display = 'none';
    processAndRenderAll();
  }
  hideLoadingSplash();
}

function hideLoadingSplash() {
  const el = document.getElementById('screen-loading');
  if (el) el.style.display = 'none';
}

function showLoadingSplash() {
  const el = document.getElementById('screen-loading');
  if (el) el.style.display = 'flex';
}
