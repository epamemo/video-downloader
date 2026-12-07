// Service worker minimal: syarat agar web bisa di-install sebagai PWA (dan muncul di menu Share Android).
self.addEventListener("install", () => self.skipWaiting());
self.addEventListener("activate", (e) => e.waitUntil(self.clients.claim()));
self.addEventListener("fetch", () => {});
