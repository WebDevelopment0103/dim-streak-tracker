(() => {
  const html = document.documentElement;
  html.dataset.nlLocked = '1';
  html.dataset.nlHideHome = '1';
  html.dataset.nlCleanSidebar = '1';
  html.dataset.nlLockShorts = '1';
  html.dataset.nlHideRelated = '1';

  let state = {
    unlockDurationMin: 30,
    unlockUntil: 0,
    mealDate: '',
    mealUsesToday: 0,
    mealUnlockUntil: 0,
    mealLowUntil: 0,
    hideHomeFeed: true,
    hideCleanSidebar: true,
    lockShortsScroll: true,
    hideWatchRelated: true,
    aiMonitorEnabled: true,
    aiCheckIntervalMin: 1,
    geminiApiKey: ''
  };

  let prevPath = location.pathname;
  let lockedShortPath = null;
  let pillTimer = null;
  let caughtMode = false;
  let caughtReason = '';

  function getTodayStr() {
    const d = new Date();
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
  }

  function getMealRemaining() {
    const used = state.mealDate === getTodayStr() ? (state.mealUsesToday || 0) : 0;
    return Math.max(0, 4 - used);
  }

  function isOnShorts() {
    return location.pathname.startsWith('/shorts');
  }

  function isMealFullAccess() {
    return state.mealUnlockUntil > Date.now();
  }

  function isMealLowAccess() {
    return !isMealFullAccess() && state.mealLowUntil > Date.now();
  }

  function isUnlocked() {
    return state.unlockUntil > Date.now() || isMealFullAccess() || isMealLowAccess();
  }

  function cleanYouTubeSidebar() {
    if (!state.hideCleanSidebar) {
      document.querySelectorAll('[data-nl-hidden-sec="1"]').forEach(el => {
        el.removeAttribute('data-nl-hidden-sec');
      });
      return;
    }

    const sections = document.querySelectorAll('ytd-guide-renderer ytd-guide-section-renderer');
    sections.forEach(sec => {
      const titleEl = sec.querySelector('#guide-section-title, h3');
      const titleTxt = (titleEl ? titleEl.textContent : '').trim().toLowerCase();
      const hasSub = Boolean(sec.querySelector('a[href="/feed/subscriptions"], a[href="/feed/channels"]'));
      const hasExploreOrMore = Boolean(
        sec.querySelector(
          'a[href^="/gaming"], a[href^="/premium"], a[href*="music.youtube.com"], a[href*="youtubekids.com"], a[href*="reporthistory"]'
        )
      );
      const isBadTitle =
        titleTxt.includes('subscriptions') ||
        titleTxt.includes('abunəlik') ||
        titleTxt.includes('explore') ||
        titleTxt.includes('kəşf') ||
        titleTxt.includes('more from youtube');

      const hasHomeOrYou = Boolean(sec.querySelector('a[href="/"], a[href="/feed/you"], a[href="/feed/history"]'));

      if (isBadTitle || hasExploreOrMore || (hasSub && !hasHomeOrYou)) {
        sec.setAttribute('data-nl-hidden-sec', '1');
      }
    });

    document.querySelectorAll('ytd-guide-entry-renderer').forEach(entry => {
      if (entry.querySelector('a[href="/feed/subscriptions"]')) {
        entry.setAttribute('data-nl-hidden-sec', '1');
      }
    });
  }

  function applyDomFlags() {
    const mealFull = isMealFullAccess();
    html.dataset.nlHideHome = !mealFull && state.hideHomeFeed ? '1' : '0';
    html.dataset.nlCleanSidebar = !mealFull && state.hideCleanSidebar ? '1' : '0';
    html.dataset.nlLockShorts = !mealFull && state.lockShortsScroll ? '1' : '0';
    html.dataset.nlHideRelated = !mealFull && state.hideWatchRelated ? '1' : '0';
    html.dataset.nlOnShorts = isOnShorts() ? '1' : '0';

    if (mealFull) {
      document.querySelectorAll('[data-nl-hidden-sec="1"]').forEach(el => {
        el.removeAttribute('data-nl-hidden-sec');
      });
    } else {
      cleanYouTubeSidebar();
    }

    if (isUnlocked()) {
      caughtMode = false;
      html.dataset.nlLocked = '0';
      removeGateOverlay();
      ensureStudyPill();
    } else {
      html.dataset.nlLocked = '1';
      removeStudyPill();
      ensureGateOverlay();
      pauseAllVideos();
    }
  }

  function pauseAllVideos() {
    document.querySelectorAll('video').forEach(v => {
      if (!v.paused) {
        try { v.pause(); } catch (_) {}
      }
    });
  }

  document.addEventListener('play', e => {
    if (!isUnlocked() && e.target && e.target.tagName === 'VIDEO') {
      try { e.target.pause(); } catch (_) {}
    }
  }, true);

  function ensureGateOverlay() {
    let overlay = document.getElementById('nl-gate-overlay');
    if (overlay) {
      if (caughtMode) updateGateForCaught(overlay);
      return;
    }

    overlay = document.createElement('div');
    overlay.id = 'nl-gate-overlay';
    if (caughtMode) overlay.classList.add('nl-caught');

    const card = document.createElement('div');
    card.className = 'nl-gate-card';

    const badge = document.createElement('div');
    badge.className = 'nl-gate-badge';
    badge.id = 'nl-gate-badge';
    badge.textContent = caughtMode ? '🚨 AI Ekran Nəzarəti' : '🧬 NeuroLock Nəzarəti';

    const title = document.createElement('h1');
    title.className = 'nl-gate-title';
    title.id = 'nl-gate-title';
    title.textContent = caughtMode
      ? '🚫 Videoya baxma!'
      : 'Dərs eləmək istəyirsən, yoxsa yenə qorxudan qaçırsan?';

    const sub = document.createElement('p');
    sub.className = 'nl-gate-sub';
    sub.id = 'nl-gate-sub';
    sub.textContent = caughtMode
      ? `AI aşkarladı: ${caughtReason} — Dərs oxumadığın üçün ana ekrana yönləndirilirsən...`
      : 'Çətin məsələdən qaçıb beynini ucuz dopaminlə aldatma. Dərsə baxacaqsansa Təmiz YouTube açılacaq; qaçırsansa NeuroLock-a qayıt.';

    const actions = document.createElement('div');
    actions.className = 'nl-gate-actions';

    const btnEscape = document.createElement('button');
    btnEscape.className = 'nl-btn-escape';
    btnEscape.textContent = '🧬 Ana Ekrana / NeuroLock-a Qayıt';
    btnEscape.onclick = () => {
      chrome.runtime.sendMessage({ action: 'openNeuroLock' });
    };

    const btnStudy = document.createElement('button');
    btnStudy.className = 'nl-btn-study';
    btnStudy.id = 'nl-btn-study';
    btnStudy.textContent = `📘 Dərsə baxacam (${state.unlockDurationMin} dəq Təmiz YouTube)`;
    btnStudy.style.display = caughtMode ? 'none' : 'block';
    btnStudy.onclick = () => {
      const until = Date.now() + (state.unlockDurationMin || 30) * 60 * 1000;
      state.unlockUntil = until;
      chrome.storage.local.set({ unlockUntil: until });
      applyDomFlags();
    };

    const mealRem = getMealRemaining();
    const btnMeal = document.createElement('button');
    btnMeal.className = 'nl-btn-study';
    btnMeal.id = 'nl-btn-meal';
    btnMeal.style.borderColor = 'rgba(245, 158, 11, 0.35)';
    btnMeal.style.color = '#fbbf24';
    btnMeal.textContent = `🍽️ Yemək İzni — 10d Full + 20d Low (${mealRem}/4 qalıb)`;
    btnMeal.style.display = caughtMode || mealRem <= 0 ? 'none' : 'block';
    btnMeal.onclick = () => {
      chrome.runtime.sendMessage({ action: 'openMealCam' });
    };

    actions.appendChild(btnEscape);
    actions.appendChild(btnStudy);
    actions.appendChild(btnMeal);
    card.appendChild(badge);
    card.appendChild(title);
    card.appendChild(sub);
    card.appendChild(actions);
    overlay.appendChild(card);

    html.appendChild(overlay);
  }

  function updateGateForCaught(overlay) {
    overlay.classList.add('nl-caught');
    const b = document.getElementById('nl-gate-badge');
    const t = document.getElementById('nl-gate-title');
    const s = document.getElementById('nl-gate-sub');
    const st = document.getElementById('nl-btn-study');
    if (b) b.textContent = '🚨 AI Ekran Nəzarəti';
    if (t) t.textContent = '🚫 Videoya baxma!';
    if (s) s.textContent = `AI aşkarladı: ${caughtReason} — Dərs oxumadığın üçün ana ekrana yönləndirilirsən...`;
    if (st) st.style.display = 'none';
  }

  function removeGateOverlay() {
    const el = document.getElementById('nl-gate-overlay');
    if (el) el.remove();
  }

  function ensureStudyPill() {
    let pill = document.getElementById('nl-study-pill');
    if (!pill) {
      pill = document.createElement('div');
      pill.id = 'nl-study-pill';

      const textSpan = document.createElement('span');
      textSpan.id = 'nl-study-pill-txt';

      const lockBtn = document.createElement('button');
      lockBtn.textContent = '🔒 Kilidlə';
      lockBtn.onclick = () => {
        state.unlockUntil = 0;
        state.mealUnlockUntil = 0;
        state.mealLowUntil = 0;
        chrome.storage.local.set({ unlockUntil: 0, mealUnlockUntil: 0, mealLowUntil: 0 });
        applyDomFlags();
      };

      pill.appendChild(textSpan);
      pill.appendChild(lockBtn);
      html.appendChild(pill);
    }

    updatePillText();
    if (!pillTimer) {
      let prevMealFull = isMealFullAccess();
      pillTimer = setInterval(() => {
        if (!isUnlocked()) {
          clearInterval(pillTimer);
          pillTimer = null;
          applyDomFlags();
          return;
        }
        const curMealFull = isMealFullAccess();
        if (prevMealFull !== curMealFull) {
          prevMealFull = curMealFull;
          applyDomFlags();
        }
        updatePillText();
      }, 1000);
    }
  }

  function updatePillText() {
    const span = document.getElementById('nl-study-pill-txt');
    if (!span) return;
    if (isMealFullAccess()) {
      const remSec = Math.max(0, Math.floor((state.mealUnlockUntil - Date.now()) / 1000));
      const m = String(Math.floor(remSec / 60)).padStart(2, '0');
      const s = String(remSec % 60).padStart(2, '0');
      span.textContent = `🍽️ Yemək (Full) • ${m}:${s}`;
      return;
    }
    if (isMealLowAccess()) {
      const remSec = Math.max(0, Math.floor((state.mealLowUntil - Date.now()) / 1000));
      const m = String(Math.floor(remSec / 60)).padStart(2, '0');
      const s = String(remSec % 60).padStart(2, '0');
      span.textContent = `🍽️ Yemək (Low Access) • ${m}:${s}`;
      return;
    }
    const remSec = Math.max(0, Math.floor((state.unlockUntil - Date.now()) / 1000));
    const m = String(Math.floor(remSec / 60)).padStart(2, '0');
    const s = String(remSec % 60).padStart(2, '0');
    const mins = [1, 3, 5, 7].includes(Number(state.aiCheckIntervalMin)) ? Number(state.aiCheckIntervalMin) : 1;
    const aiTag = state.aiMonitorEnabled
      ? (state.geminiApiKey ? ` • 👁️ AI ${mins}m` : ' • ⚠️ API Key Yaz')
      : '';
    const shortTag = isOnShorts() && state.lockShortsScroll ? ' • Shorts Scroll Bağlı' : '';
    span.textContent = `📘 Dərs • ${m}:${s}${aiTag}${shortTag}`;
  }

  function removeStudyPill() {
    clearInterval(pillTimer);
    pillTimer = null;
    const el = document.getElementById('nl-study-pill');
    if (el) el.remove();
  }

  // ─── ALLOW SHORTS COMMENTS, LIKES & SHARE DIALOGS; ONLY BLOCK REEL SCROLL ───
  function isInsideShortsInteractivePanel(target) {
    if (!target || !target.closest) return false;
    return Boolean(
      target.closest(
        'ytd-engagement-panel-section-list-renderer, #engagement-panel, ytd-comments, #comments, tp-yt-paper-dialog, ytd-popup-container, ytd-menu-popup-renderer, yt-sheet-view-model, .yt-spec-dialog-layout'
      )
    );
  }

  function blockShortsEvent(e) {
    if (isMealFullAccess() || !state.lockShortsScroll || !isOnShorts() || !isUnlocked()) return;
    if (isInsideShortsInteractivePanel(e.target)) return;
    e.preventDefault();
    e.stopImmediatePropagation();
  }

  window.addEventListener('wheel', blockShortsEvent, { capture: true, passive: false });
  window.addEventListener('touchmove', blockShortsEvent, { capture: true, passive: false });

  window.addEventListener('keydown', e => {
    if (isMealFullAccess() || !state.lockShortsScroll || !isOnShorts() || !isUnlocked()) return;
    const activeEl = document.activeElement;
    if (activeEl && (/^(INPUT|TEXTAREA)$/.test(activeEl.tagName) || activeEl.isContentEditable)) return;
    if (isInsideShortsInteractivePanel(e.target)) return;
    if (['ArrowUp', 'ArrowDown', 'PageUp', 'PageDown'].includes(e.key)) {
      e.preventDefault();
      e.stopImmediatePropagation();
    }
  }, true);

  function handleRouteChange() {
    html.dataset.nlOnShorts = isOnShorts() ? '1' : '0';
    if (isUnlocked()) updatePillText();
  }

  window.addEventListener('yt-navigate-finish', () => {
    handleRouteChange();
    applyDomFlags();
  });
  window.addEventListener('popstate', () => {
    handleRouteChange();
    applyDomFlags();
  });

  const sidebarObs = new MutationObserver(() => {
    if (!isMealFullAccess() && state.hideCleanSidebar) cleanYouTubeSidebar();
  });
  sidebarObs.observe(html, { childList: true, subtree: true });

  chrome.runtime.onMessage.addListener(msg => {
    if (msg && msg.action === 'distractionCaught') {
      caughtMode = true;
      caughtReason = msg.reason || 'Oyun və ya əyləncə aşkarlandı!';
      state.unlockUntil = 0;
      applyDomFlags();
    }
  });

  setInterval(() => {
    if (html.dataset.nlLocked === '0' && !isUnlocked()) {
      applyDomFlags();
    }
  }, 4000);

  chrome.storage.onChanged.addListener((changes, area) => {
    if (area !== 'local') return;
    for (const [k, obj] of Object.entries(changes)) {
      state[k] = obj.newValue;
    }
    state.hideHomeFeed = true;
    state.hideCleanSidebar = true;
    state.lockShortsScroll = true;
    state.hideWatchRelated = true;
    state.aiMonitorEnabled = true;
    applyDomFlags();
  });

  chrome.storage.local.get(
    ['unlockDurationMin', 'unlockUntil', 'mealDate', 'mealUsesToday', 'mealUnlockUntil', 'mealLowUntil', 'geminiApiKey', 'aiCheckIntervalMin'],
    res => {
      state = {
        ...state,
        ...res,
        hideHomeFeed: true,
        hideCleanSidebar: true,
        lockShortsScroll: true,
        hideWatchRelated: true,
        aiMonitorEnabled: true
      };
      handleRouteChange();
      applyDomFlags();
    }
  );
})();
