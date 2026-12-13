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

export async function initApp() {
  document.getElementById('screen-reset-password').style.display = 'none';
  document.getElementById('screen-auth').style.display = 'none';
  document.getElementById('screen-load-error').style.display = 'none';
  document.querySelector('.phone-viewport').style.display = 'none';

  // Tela de loading: cobre a tela inteira enquanto checamos a sessão e
  // buscamos os dados. Evita que o usuário veja o overlay de onboarding
  // (ou qualquer outra tela) piscar antes de sabermos o que realmente mostrar.
  const screenLoading = document.getElementById('screen-loading');
  screenLoading.style.display = 'flex';

  // getCurrentUser() falls back to the locally persisted session when there's
  // no network, so a logged-in user reopening the app offline still gets in.
  const user = await getCurrentUser();
  if (!user) {
    screenLoading.style.display = 'none';
    document.getElementById('screen-auth').style.display = 'flex';
    return;
  }

  const loaded = await loadData();
  if (!loaded) {
    // Falha de rede/Supabase: NUNCA tratar como "usuário novo" (mostraria onboarding
    // e arriscaria duplicar o saldo inicial). Mostra tela de erro com retry.
    screenLoading.style.display = 'none';
    document.getElementById('screen-load-error').style.display = 'flex';
    const btnRetry = document.getElementById('btn-retry-load');
    if (btnRetry) btnRetry.onclick = () => {
      document.getElementById('screen-load-error').style.display = 'none';
      initApp();
    };
    return;
  }

  screenLoading.style.display = 'none';
  document.querySelector('.phone-viewport').style.display = 'flex';

  setupEventListeners();
  setupOfflineListeners();
  populateMonthSelector();
  initDateFilterState();
  updateOfflineBanner();

  if (transactions.length === 0) {
    DOM.screenOnboarding.style.display = 'flex';
    DOM.onboardingStep1.style.display = 'block';
    DOM.onboardingStep2.style.display = 'none';
    DOM.onboardingStep3.style.display = 'none';
    DOM.onboardingStep4.style.display = 'none';
  } else {
    DOM.screenOnboarding.style.display = 'none';
    processAndRenderAll();
  }
}
