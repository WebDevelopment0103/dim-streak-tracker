const DEFAULT_URL = 'https://fewdaysleft.netlify.app/neurolock.html';

const els = {
  badge: document.getElementById('statusBadge'),
  lockNow: document.getElementById('lockNowBtn'),
  mealBtn: document.getElementById('mealBreakBtn'),
  geminiKey: document.getElementById('geminiApiKey'),
  intervalGroup: document.getElementById('aiIntervalGroup'),
  aiLog: document.getElementById('aiLastLog'),
  duration: document.getElementById('unlockDurationMin'),
  url: document.getElementById('neuroLockUrl'),
  testBtn: document.getElementById('testAiBtn'),
  save: document.getElementById('saveBtn'),
  msg: document.getElementById('savedMsg')
};

let selectedAiInterval = 1;

function getTodayStr() {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

function setSelectedInterval(min) {
  const valid = [1, 3, 5, 7].includes(min) ? min : 1;
  selectedAiInterval = valid;
  els.intervalGroup.querySelectorAll('.interval-btn').forEach(btn => {
    btn.classList.toggle('active', parseInt(btn.dataset.min, 10) === valid);
  });
}

function refreshStatus(unlockUntil, mealUnlockUntil, mealLowUntil, mealDate, mealUsesToday) {
  const now = Date.now();
  const inMealFull = mealUnlockUntil && mealUnlockUntil > now;
  const inMealLow = !inMealFull && mealLowUntil && mealLowUntil > now;
  const active = unlockUntil && unlockUntil > now;
  if (inMealFull) {
    const mins = Math.max(1, Math.ceil((mealUnlockUntil - now) / 60000));
    els.badge.textContent = `🍽️ Yemək Full (${mins} dəq)`;
    els.badge.classList.add('open');
    els.lockNow.style.display = 'block';
  } else if (inMealLow) {
    const mins = Math.max(1, Math.ceil((mealLowUntil - now) / 60000));
    els.badge.textContent = `🍽️ Yemək Low (${mins} dəq)`;
    els.badge.classList.add('open');
    els.lockNow.style.display = 'block';
  } else if (active) {
    const mins = Math.max(1, Math.ceil((unlockUntil - now) / 60000));
    els.badge.textContent = `📘 Açıq (${mins} dəq)`;
    els.badge.classList.add('open');
    els.lockNow.style.display = 'block';
  } else {
    els.badge.textContent = '🔒 Kilidli';
    els.badge.classList.remove('open');
    els.lockNow.style.display = 'none';
  }

  const used = mealDate === getTodayStr() ? (mealUsesToday || 0) : 0;
  const rem = Math.max(0, 4 - used);
  els.mealBtn.textContent = `🍽️ Yemək İzni (10d Full + 20d Low) • ${rem}/4 qalıb`;
  els.mealBtn.disabled = rem <= 0;
}

function renderAiLog(rec) {
  if (!rec) {
    els.aiLog.textContent = 'Son yoxlama: hələ yoxdur';
    return;
  }
  const t = new Date(rec.time).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' });
  const icon = rec.status === 'STUDY' ? '✅ Dərs' : rec.status === 'DISTRACTION' ? '🚨 Yayınma' : rec.status === 'UNCLEAR' ? '🔄 Anlaşılmadı' : '⚠️ Xəta';
  els.aiLog.textContent = `${t} — ${icon}${rec.reason ? ': ' + rec.reason : ''}`;
}

chrome.storage.local.get(
  [
    'neuroLockUrl',
    'unlockDurationMin',
    'unlockUntil',
    'mealDate',
    'mealUsesToday',
    'mealUnlockUntil',
    'mealLowUntil',
    'geminiApiKey',
    'aiCheckIntervalMin',
    'lastAiCheck'
  ],
  res => {
    els.geminiKey.value = res.geminiApiKey || '';
    els.duration.value = String(res.unlockDurationMin || 30);
    els.url.value = res.neuroLockUrl && !res.neuroLockUrl.startsWith('file://') ? res.neuroLockUrl : DEFAULT_URL;
    setSelectedInterval(parseInt(res.aiCheckIntervalMin, 10) || 1);
    refreshStatus(res.unlockUntil, res.mealUnlockUntil, res.mealLowUntil, res.mealDate, res.mealUsesToday);
    renderAiLog(res.lastAiCheck);
  }
);

els.intervalGroup.addEventListener('click', e => {
  const btn = e.target.closest('.interval-btn');
  if (!btn) return;
  const min = parseInt(btn.dataset.min, 10);
  setSelectedInterval(min);
  chrome.storage.local.set({ aiCheckIntervalMin: selectedAiInterval }, () => {
    els.msg.textContent = `⏱️ AI yoxlama tezliyi: ${selectedAiInterval} dəq`;
    setTimeout(() => { els.msg.textContent = ''; }, 1600);
  });
});

function saveSettings(cb) {
  chrome.storage.local.set(
    {
      hideHomeFeed: true,
      hideCleanSidebar: true,
      lockShortsScroll: true,
      hideWatchRelated: true,
      aiMonitorEnabled: true,
      aiCheckIntervalMin: selectedAiInterval,
      geminiApiKey: els.geminiKey.value.trim(),
      unlockDurationMin: parseInt(els.duration.value, 10) || 30,
      neuroLockUrl: els.url.value.trim() || DEFAULT_URL
    },
    cb
  );
}

els.lockNow.onclick = () => {
  chrome.storage.local.set({ unlockUntil: 0, mealUnlockUntil: 0, mealLowUntil: 0 }, () => {
    chrome.storage.local.get(['mealDate', 'mealUsesToday'], r => {
      refreshStatus(0, 0, 0, r.mealDate, r.mealUsesToday);
    });
    els.msg.textContent = '🔒 YouTube kilidləndi';
  });
};

els.mealBtn.onclick = () => {
  saveSettings(() => {
    chrome.runtime.sendMessage({ action: 'openMealCam' });
  });
};

els.save.onclick = () => {
  saveSettings(() => {
    els.msg.textContent = '✅ Ayarlar yadda saxlanıldı';
    setTimeout(() => { els.msg.textContent = ''; }, 1800);
  });
};

els.testBtn.onclick = () => {
  saveSettings(() => {
    els.aiLog.textContent = '⏳ Ekran yoxlanılır...';
    chrome.runtime.sendMessage({ action: 'runManualAiCheck' }, res => {
      if (chrome.runtime.lastError) {
        els.aiLog.textContent = '⚠️ Xəta: ' + chrome.runtime.lastError.message;
        return;
      }
      if (res && res.ok) {
        renderAiLog({ time: res.time, status: res.status, reason: res.reason });
        if (res.status === 'DISTRACTION') {
          chrome.storage.local.get(['mealDate', 'mealUsesToday', 'mealUnlockUntil', 'mealLowUntil'], r => {
            refreshStatus(0, r.mealUnlockUntil, r.mealLowUntil, r.mealDate, r.mealUsesToday);
          });
        }
      } else {
        els.aiLog.textContent = '⚠️ ' + ((res && res.error) || 'Yoxlama baş tutmadı');
      }
    });
  });
};
