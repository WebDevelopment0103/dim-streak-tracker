const DEFAULT_NEUROLOCK_URL = 'https://fewdaysleft.netlify.app/neurolock.html';

const DEFAULTS = {
  neuroLockUrl: DEFAULT_NEUROLOCK_URL,
  unlockDurationMin: 30,
  unlockUntil: 0,
  hideHomeFeed: true,
  hideCleanSidebar: true,
  lockShortsScroll: true,
  hideWatchRelated: true,
  aiMonitorEnabled: true,
  aiCheckIntervalMin: 1,
  geminiApiKey: '',
  lastAiCheck: null,
  mealDate: '',
  mealUsesToday: 0,
  mealUnlockUntil: 0,
  mealLowUntil: 0,
  v12Migrated: true
};

function getTodayStr() {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

let retryTimer = null;

async function ensureDefaults() {
  const existing = await chrome.storage.local.get(null);
  const patch = {};
  for (const [k, v] of Object.entries(DEFAULTS)) {
    if (existing[k] === undefined) patch[k] = v;
  }
  if (typeof existing.neuroLockUrl === 'string' && existing.neuroLockUrl.startsWith('file://')) {
    patch.neuroLockUrl = DEFAULT_NEUROLOCK_URL;
  }
  // Enforce all protections unconditionally ON (zero bypass toggles)
  patch.hideHomeFeed = true;
  patch.hideCleanSidebar = true;
  patch.lockShortsScroll = true;
  patch.hideWatchRelated = true;
  patch.aiMonitorEnabled = true;
  patch.v12Migrated = true;
  await chrome.storage.local.set(patch);
  await syncMonitorAlarm(true);
}

chrome.runtime.onInstalled.addListener(ensureDefaults);
chrome.runtime.onStartup.addListener(ensureDefaults);

async function syncMonitorAlarm(forceReset = false) {
  const { unlockUntil, mealUnlockUntil, mealLowUntil, geminiApiKey, aiCheckIntervalMin } = await chrome.storage.local.get([
    'unlockUntil',
    'mealUnlockUntil',
    'mealLowUntil',
    'geminiApiKey',
    'aiCheckIntervalMin'
  ]);
  const intervalMin = [1, 3, 5, 7].includes(Number(aiCheckIntervalMin)) ? Number(aiCheckIntervalMin) : 1;
  const now = Date.now();
  const inMeal = (mealUnlockUntil && mealUnlockUntil > now) || (mealLowUntil && mealLowUntil > now);
  const active = !inMeal && unlockUntil && unlockUntil > now && Boolean(geminiApiKey);
  if (active) {
    const existing = await chrome.alarms.get('nl_ai_check');
    if (forceReset || !existing || existing.periodInMinutes !== intervalMin) {
      await chrome.alarms.clear('nl_ai_check');
      chrome.alarms.create('nl_ai_check', { delayInMinutes: intervalMin, periodInMinutes: intervalMin });
    }
  } else {
    clearTimeout(retryTimer);
    retryTimer = null;
    await chrome.alarms.clear('nl_ai_check');
  }
}

chrome.storage.onChanged.addListener((changes, area) => {
  if (area !== 'local') return;
  if (changes.unlockUntil || changes.mealUnlockUntil || changes.mealLowUntil || changes.aiMonitorEnabled || changes.geminiApiKey || changes.aiCheckIntervalMin) {
    if (changes.unlockUntil && (!changes.unlockUntil.newValue || changes.unlockUntil.newValue <= Date.now())) {
      clearTimeout(retryTimer);
      retryTimer = null;
    }
    syncMonitorAlarm(true);
  }
});

chrome.alarms.onAlarm.addListener(alarm => {
  if (alarm.name === 'nl_ai_check') {
    performAiScreenCheck(0, false);
  } else if (alarm.name === 'nl_meal_full_end') {
    chrome.storage.local.set({ mealUnlockUntil: 0 });
  } else if (alarm.name === 'nl_meal_end') {
    chrome.storage.local.set({ mealUnlockUntil: 0, mealLowUntil: 0, unlockUntil: 0 });
  }
});

chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  if (!msg) return;
  if (msg.action === 'openNeuroLock' && sender.tab && sender.tab.id !== undefined) {
    chrome.storage.local.get(['neuroLockUrl']).then(res => {
      const targetUrl = (res.neuroLockUrl || DEFAULT_NEUROLOCK_URL).trim();
      chrome.tabs.update(sender.tab.id, { url: targetUrl });
    });
  } else if (msg.action === 'openMealCam') {
    chrome.tabs.create({ url: chrome.runtime.getURL('meal.html') });
  } else if (msg.action === 'verifyMealPhoto') {
    verifyMealWithGemini(msg.imageBase64).then(result => sendResponse(result));
    return true;
  } else if (msg.action === 'runManualAiCheck') {
    performAiScreenCheck(0, true).then(result => sendResponse(result));
    return true;
  }
});

async function verifyMealWithGemini(base64Jpeg) {
  try {
    const today = getTodayStr();
    const { geminiApiKey, mealDate, mealUsesToday } = await chrome.storage.local.get([
      'geminiApiKey',
      'mealDate',
      'mealUsesToday'
    ]);
    if (!geminiApiKey) return { ok: false, error: 'Gemini API Key daxil edilməyib' };

    const used = mealDate === today ? (mealUsesToday || 0) : 0;
    if (used >= 4) {
      return { ok: false, error: 'Bugünkü 4 yemək şansın bitib!' };
    }

    const prompt = `Şəklə bax. Şəkildə real yemək (boşqab, kasa, çörək, meyvə, sendviç, şorba, yemək və ya yeməklə çay) görünürmü?
Əgər yalnız boş masa, insan üzü, əl, qaranlıq, telefon və ya divar varsa hasFood: false qaytar.
Yalnız JSON qaytar: {"hasFood":true|false,"reason":"Azərbaycan dilində max 7 söz"}`;

    const res = await fetch(
      'https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent',
      {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'x-goog-api-key': geminiApiKey },
        body: JSON.stringify({
          contents: [{ parts: [{ text: prompt }, { inlineData: { mimeType: 'image/jpeg', data: base64Jpeg } }] }],
          generationConfig: { temperature: 0.1, maxOutputTokens: 256, responseMimeType: 'application/json' }
        })
      }
    );
    if (!res.ok) {
      const err = await res.json().catch(() => ({}));
      throw new Error(err?.error?.message || `HTTP ${res.status}`);
    }
    const data = await res.json();
    const raw = (data?.candidates?.[0]?.content?.parts?.[0]?.text || '{}').replace(/```json|```/gi, '').trim();
    const parsed = JSON.parse(raw);
    const hasFood = Boolean(parsed.hasFood);
    const reason = parsed.reason || (hasFood ? 'Yemək təsdiqləndi' : 'Yemək görünmədi');

    if (hasFood) {
      const newUses = used + 1;
      const now = Date.now();
      const fullUntil = now + 10 * 60 * 1000;
      const lowUntil = fullUntil + 20 * 60 * 1000;
      await chrome.storage.local.set({
        mealDate: today,
        mealUsesToday: newUses,
        mealUnlockUntil: fullUntil,
        mealLowUntil: lowUntil
      });
      await chrome.alarms.clear('nl_meal_full_end');
      await chrome.alarms.clear('nl_meal_end');
      chrome.alarms.create('nl_meal_full_end', { when: fullUntil });
      chrome.alarms.create('nl_meal_end', { when: lowUntil });
      return { ok: true, hasFood: true, remaining: Math.max(0, 4 - newUses), reason };
    }

    return { ok: true, hasFood: false, remaining: Math.max(0, 4 - used), reason };
  } catch (err) {
    return { ok: false, error: err && err.message ? err.message : String(err) };
  }
}

async function analyzeScreenshotWithGemini(apiKey, base64Jpeg, tabTitle, tabUrl) {
  const prompt = `Sən 11-ci sinif DİM imtahanına hazırlaşan şagirdin YouTube ekranını yoxlayan ciddi AI nəzarətçisisən.
Ekrandakı görüntüyə, video kadrına, başlıqlara və tab məlumatına diqqətlə bax (Title: "${tabTitle}", URL: "${tabUrl}").

QƏRAR QAYDALARI:
1. "STUDY": Şagird dərs izahı, riyaziyyat/fizika/kimya/biologiya/azərbaycan dili/ingilis dili/tarix/coğrafiya/proqramlaşdırma dərsi, test həlli, lövhə/slayd, müəllim dərsi və ya dərs axtarışı ilə məşğuldursa.
2. "DISTRACTION": Şagird oyun oynayırsa/izləyirsə (gameplay, Valorant, CS, GTA, PUBG, Minecraft, Roblox, FIFA və s.), film/serial/anime kəsiti, əyləncəli vlog, prank, meme, idman/futbol icmalı, musiqi klipi, əyləncəli Shorts və ya dərsə aid olmayan video izləyirsə.
3. "UNCLEAR": Reklam gedirsə, ekran qaradırsa/yüklənirsə, video hələ başlamayıbsa, sadəcə boş ana səhifədədirsə və ya şəkildə nə etdiyi dəqiq anlaşılmırsa.

Yalnız təmiz JSON qaytar (başqa heç bir mətn və ya markdown yazma):
{"status":"STUDY"|"DISTRACTION"|"UNCLEAR","reason":"Azərbaycan dilində max 8 sözlük qısa izah"}`;

  const res = await fetch(
    'https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent',
    {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'x-goog-api-key': apiKey
      },
      body: JSON.stringify({
        contents: [
          {
            parts: [
              { text: prompt },
              {
                inlineData: {
                  mimeType: 'image/jpeg',
                  data: base64Jpeg
                }
              }
            ]
          }
        ],
        generationConfig: {
          temperature: 0.1,
          maxOutputTokens: 512,
          responseMimeType: 'application/json'
        }
      })
    }
  );

  if (!res.ok) {
    const err = await res.json().catch(() => ({}));
    throw new Error(err?.error?.message || `HTTP ${res.status}`);
  }

  const data = await res.json();
  const rawText = data?.candidates?.[0]?.content?.parts?.[0]?.text || '{}';
  const cleaned = rawText.replace(/```json|```/gi, '').trim();
  const parsed = JSON.parse(cleaned);
  const status = ['STUDY', 'DISTRACTION', 'UNCLEAR'].includes(parsed.status) ? parsed.status : 'UNCLEAR';
  return { status, reason: parsed.reason || '' };
}

async function findTargetYouTubeTab() {
  try {
    const lastWin = await chrome.windows.getLastFocused().catch(() => null);
    if (lastWin && lastWin.id !== undefined) {
      const [activeInLast] = await chrome.tabs.query({ active: true, windowId: lastWin.id });
      if (activeInLast && activeInLast.url && activeInLast.url.includes('youtube.com')) {
        return activeInLast;
      }
    }
    const activeYtTabs = await chrome.tabs.query({ active: true, url: '*://*.youtube.com/*' });
    return activeYtTabs[0] || null;
  } catch (_) {
    return null;
  }
}

async function performAiScreenCheck(retryCount = 0, isManual = false) {
  try {
    const { unlockUntil, aiMonitorEnabled, geminiApiKey, neuroLockUrl } = await chrome.storage.local.get([
      'unlockUntil',
      'aiMonitorEnabled',
      'geminiApiKey',
      'neuroLockUrl'
    ]);

    if (!geminiApiKey) {
      return { ok: false, error: 'Gemini API Key daxil edilməyib' };
    }
    if (!isManual && (aiMonitorEnabled === false || !unlockUntil || unlockUntil <= Date.now())) {
      return { ok: false, skipped: true };
    }

    const tab = await findTargetYouTubeTab();
    if (!tab || !tab.url || !tab.url.includes('youtube.com')) {
      return { ok: false, error: 'Aktiv YouTube tabı tapılmadı' };
    }

    const dataUrl = await chrome.tabs.captureVisibleTab(tab.windowId, { format: 'jpeg', quality: 60 });
    const base64Jpeg = dataUrl.split(',')[1];
    if (!base64Jpeg) {
      return { ok: false, error: 'Ekran şəkli çəkilə bilmədi' };
    }

    const verdict = await analyzeScreenshotWithGemini(
      geminiApiKey,
      base64Jpeg,
      tab.title || '',
      tab.url || ''
    );

    const record = { time: Date.now(), status: verdict.status, reason: verdict.reason };
    await chrome.storage.local.set({ lastAiCheck: record });

    if (verdict.status === 'UNCLEAR') {
      if (retryCount < 3) {
        clearTimeout(retryTimer);
        retryTimer = setTimeout(() => {
          performAiScreenCheck(retryCount + 1, false);
        }, 10000);
      }
      return { ok: true, ...record, retryingIn10s: retryCount < 3 };
    }

    if (verdict.status === 'DISTRACTION') {
      clearTimeout(retryTimer);
      retryTimer = null;
      await chrome.storage.local.set({ unlockUntil: 0 });
      await chrome.alarms.clear('nl_ai_check');

      const targetUrl = (neuroLockUrl || DEFAULT_NEUROLOCK_URL).trim();
      try {
        await chrome.tabs.sendMessage(tab.id, {
          action: 'distractionCaught',
          reason: verdict.reason || 'Dərsə aid olmayan video!'
        });
      } catch (_) {}

      setTimeout(() => {
        chrome.tabs.update(tab.id, { url: targetUrl }).catch(() => {});
      }, 2000);

      return { ok: true, ...record };
    }

    return { ok: true, ...record };
  } catch (err) {
    const errMsg = err && err.message ? err.message : String(err);
    await chrome.storage.local.set({
      lastAiCheck: { time: Date.now(), status: 'ERROR', reason: errMsg }
    });
    return { ok: false, error: errMsg };
  }
}
