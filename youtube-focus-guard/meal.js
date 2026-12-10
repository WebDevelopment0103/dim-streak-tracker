const videoEl = document.getElementById('camVideo');
const canvasEl = document.getElementById('snapCanvas');
const captureBtn = document.getElementById('captureBtn');
const goYtBtn = document.getElementById('goYtBtn');
const statusMsg = document.getElementById('statusMsg');
const quotaBadge = document.getElementById('quotaBadge');

let stream = null;

function todayKey() {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

function updateQuotaUi(usesToday, dateStr) {
  const used = dateStr === todayKey() ? (usesToday || 0) : 0;
  const rem = Math.max(0, 4 - used);
  quotaBadge.textContent = `🍽️ Bugünkü Şans: ${rem} / 4 qalıb`;
  if (rem <= 0) {
    captureBtn.disabled = true;
    statusMsg.className = 'status err';
    statusMsg.textContent = '❌ Bugünkü 4 yemək şansın bitib! Sabah yenilənəcək.';
  }
}

chrome.storage.local.get(['mealUsesToday', 'mealDate', 'geminiApiKey'], res => {
  updateQuotaUi(res.mealUsesToday, res.mealDate);
  if (!res.geminiApiKey) {
    captureBtn.disabled = true;
    statusMsg.className = 'status err';
    statusMsg.textContent = '⚠️ Əvvəlcə extension popup-ında Gemini API Key daxil et!';
  }
});

async function startCamera() {
  try {
    stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'user', width: { ideal: 640 } }, audio: false });
    videoEl.srcObject = stream;
  } catch (err) {
    captureBtn.disabled = true;
    statusMsg.className = 'status err';
    statusMsg.textContent = '❌ Kamera açıla bilmədi: ' + err.message;
  }
}
startCamera();

captureBtn.onclick = () => {
  if (!videoEl.videoWidth) {
    statusMsg.className = 'status err';
    statusMsg.textContent = '⏳ Kamera hələ hazırlanır...';
    return;
  }

  captureBtn.disabled = true;
  statusMsg.className = 'status';
  statusMsg.textContent = '🤖 AI yeməyi yoxlayır...';

  const w = Math.min(640, videoEl.videoWidth);
  const h = Math.round((videoEl.videoHeight / videoEl.videoWidth) * w);
  canvasEl.width = w;
  canvasEl.height = h;
  canvasEl.getContext('2d').drawImage(videoEl, 0, 0, w, h);

  const base64 = canvasEl.toDataURL('image/jpeg', 0.72).split(',')[1];

  chrome.runtime.sendMessage({ action: 'verifyMealPhoto', imageBase64: base64 }, res => {
    if (chrome.runtime.lastError) {
      captureBtn.disabled = false;
      statusMsg.className = 'status err';
      statusMsg.textContent = '⚠️ Xəta: ' + chrome.runtime.lastError.message;
      return;
    }

    if (!res || !res.ok) {
      captureBtn.disabled = false;
      statusMsg.className = 'status err';
      statusMsg.textContent = '❌ ' + ((res && res.error) || 'Yoxlama baş tutmadı');
      return;
    }

    quotaBadge.textContent = `🍽️ Bugünkü Şans: ${res.remaining} / 4 qalıb`;

    if (res.hasFood) {
      if (stream) stream.getTracks().forEach(t => t.stop());
      statusMsg.className = 'status ok';
      statusMsg.textContent = `✅ Nuş olsun! (${res.reason}) — 10 dəq Full + 20 dəq Low Access açıldı!`;
      goYtBtn.style.display = 'block';
      setTimeout(() => {
        window.location.href = 'https://www.youtube.com';
      }, 1400);
    } else {
      captureBtn.disabled = false;
      statusMsg.className = 'status err';
      statusMsg.textContent = `❌ Yemək görünmədi: ${res.reason}. Yeməyini kameraya yaxın tutub yenidən çək.`;
    }
  });
};

goYtBtn.onclick = () => {
  window.location.href = 'https://www.youtube.com';
};
