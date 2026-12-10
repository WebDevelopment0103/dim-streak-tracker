// DIM Tracker Service Worker v1.0
const CACHE_NAME = 'dim-tracker-v1';

self.addEventListener('install', (event) => {
  self.skipWaiting();
});

self.addEventListener('activate', (event) => {
  event.waitUntil(self.clients.claim());
});

// Bildiriş kliklənəndə app pəncərəsini aç
self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  event.waitUntil(
    clients.matchAll({ type: 'window', includeUncontrolled: true }).then((clientList) => {
      for (const client of clientList) {
        if (client.url && 'focus' in client) {
          return client.focus();
        }
      }
      if (clients.openWindow) {
        return clients.openWindow('./index.html');
      }
    })
  );
});

// Periodic və ya push bildiriş siqnalı
self.addEventListener('message', (event) => {
  if (event.data && event.data.type === 'TRIGGER_ALARM') {
    self.registration.showNotification('🔥 DIM Tracker — ZƏNG ÇALIR!', {
      body: event.data.body || 'Saat 21:00 - 00:00 arasıdır! Bu gün dərs oxudunmu? İndi cavab ver!',
      icon: 'todo-icon.png',
      badge: 'todo-icon.png',
      tag: 'dim-alarm-reminder',
      renotify: true,
      requireInteraction: true,
      vibrate: [200, 100, 200, 100, 200, 100, 400],
      actions: [
        { action: 'open', title: 'Cavab Ver ✍️' }
      ]
    });
  }
});
