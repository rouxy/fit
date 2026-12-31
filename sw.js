/* Service worker de la page Polar : la page s'ouvre sans réseau (salle de sport, sous-sol).
   Stratégie : réseau d'abord pour la page (pour récupérer les mises à jour), cache en secours.
   Seuls les fichiers du même site sont mis en cache ; aucune donnée personnelle n'y est écrite
   (elles restent dans le stockage du navigateur). Les fonds de carte ne sont pas concernés. */
const VERSION = "perflab-v4";
const FILES = ["./", "./index.html", "./manifest.webmanifest", "./icon-192.png", "./icon-512.png"];
self.addEventListener("install", e => { e.waitUntil(caches.open(VERSION).then(c => c.addAll(FILES)).then(() => self.skipWaiting())); });
self.addEventListener("activate", e => { e.waitUntil(caches.keys().then(ks => Promise.all(ks.filter(k => k !== VERSION).map(k => caches.delete(k)))).then(() => self.clients.claim())); });
self.addEventListener("fetch", e => {
  const r = e.request, u = new URL(r.url);
  if (r.method !== "GET" || u.origin !== location.origin) return;
  e.respondWith(fetch(r).then(res => { if (res.ok) { const c = res.clone(); caches.open(VERSION).then(k => k.put(r, c)); } return res; }).catch(() => caches.match(r).then(m => m || caches.match("./index.html"))));
});
