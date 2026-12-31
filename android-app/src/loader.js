/* Chargeur de page de l'application Android : affiche la dernière version publiée de la page (téléchargée et mise en cache),
   sinon celle embarquée dans l'APK. Une version téléchargée qui ne démarre pas deux fois de suite est écartée.
   Mise à jour : le fichier app-version.json du site public est lu au plus toutes les 10 min, à chaque ouverture de l’appli ; les 3 pages sont vérifiées (SHA-256) avant d'être gardées. */
(function () {
  var PAGE = "__PAGE__", BUNDLED = "__BUNDLED__", APK = __APK__, BASE = "https://rouxy.github.io/fit/", CACHE = "perflab-pages-v1", KEY = "perflab-upd", EVERY = 10 * 60 * 1000, PAGES = ["index.html", "suivi.html", "polar.html"];
  function load() { try { var o = JSON.parse(localStorage.getItem(KEY)); return o && typeof o === "object" ? o : {}; } catch (e) { return {}; } }
  function save(o) { try { localStorage.setItem(KEY, JSON.stringify(o)); } catch (e) { /* stockage indisponible */ } }
  function cmp(a, b) { var x = String(a).split(".").map(Number), y = String(b).split(".").map(Number); for (var i = 0; i < 3; i++) { var d = (x[i] || 0) - (y[i] || 0); if (d) return d > 0 ? 1 : -1; } return 0; }
  function note(msg) { try { if (window.Journal) window.Journal.add("maj", msg); } catch (e) { /* journal absent */ } }
  function toast(msg, action) {
    setTimeout(function () {
      try {
        var d = document.createElement("div"); d.setAttribute("role", "status");
        d.style.cssText = "position:fixed;left:8px;right:8px;bottom:8px;z-index:99999;background:#0f172a;color:#e2e8f0;border:1px solid #38bdf8;border-radius:12px;padding:10px 12px;font:14px system-ui,sans-serif;display:flex;gap:10px;align-items:center";
        var t = document.createElement("span"); t.style.flex = "1"; t.textContent = msg; d.appendChild(t);
        if (action) { var b = document.createElement("button"); b.textContent = action; b.style.cssText = "min-height:44px;padding:0 14px;border-radius:8px;border:0;background:#38bdf8;color:#0b1220;font-weight:600"; b.onclick = function () { location.reload(); }; d.appendChild(b); }
        var x = document.createElement("button"); x.textContent = "✕"; x.setAttribute("aria-label", "Fermer"); x.style.cssText = "min-width:44px;min-height:44px;border:0;background:transparent;color:inherit;font-size:18px"; x.onclick = function () { d.remove(); }; d.appendChild(x);
        document.body.appendChild(d); setTimeout(function () { if (d.parentNode) d.remove(); }, 20000);
      } catch (e) { /* page pas prête */ }
    }, 2500);
  }
  function withShim(html) {
    if (PAGE !== "polar.html") return Promise.resolve(html);
    return fetch("shim.js").then(function (r) { return r.text(); }).then(function (shim) { return html.replace(/<head[^>]*>/i, function (m) { return m + "\n<script>" + shim.replace(/<\/script/gi, "<\\/script") + "</script>"; }); });
  }
  function sha(buf) { return crypto.subtle.digest("SHA-256", buf).then(function (d) { return Array.prototype.map.call(new Uint8Array(d), function (b) { return ("0" + b.toString(16)).slice(-2); }).join(""); }); }
  function get(url, kind) {
    var c = new AbortController(), t = setTimeout(function () { c.abort(); }, 15000);
    return fetch(url + (url.indexOf("?") < 0 ? "?t=" + Date.now() : ""), { cache: "no-store", signal: c.signal }).then(function (r) { clearTimeout(t); if (!r.ok) throw new Error("HTTP " + r.status); return kind === "json" ? r.json() : r.arrayBuffer(); });
  }
  // Vérifie le site public ; télécharge et garde les 3 pages si une version plus récente que celle affichée est publiée
  function check(st, shown) {
    if (st.checked && Date.now() - st.checked < EVERY) return;
    return get(BASE + "app-version.json", "json").then(function (m) {
      st.checked = Date.now(); save(st);
      if (!m || !m.version || !m.pages || cmp(m.version, shown) <= 0 || (st.bad || []).indexOf(m.version) >= 0 || st.have === m.version) return;
      if ((m.minApk || 0) > APK) { if (st.needApk !== m.version) { st.needApk = m.version; save(st); toast("La version " + m.version + " demande une nouvelle application (APK). La version actuelle reste en service."); } return; }
      // les 3 téléchargements sont lancés ici, avant que la page ne remplace le chargeur (sa politique de sécurité n'autorise pas ce site)
      var jobs = Promise.all(PAGES.map(function (n) {
        var meta = m.pages[n]; if (!meta || !/^[0-9a-f]{64}$/.test(meta.sha256)) throw new Error("manifeste incomplet : " + n);
        return get(BASE + n, "buf").then(function (buf) { return sha(buf).then(function (h) { if (h !== meta.sha256) throw new Error("empreinte différente : " + n); return [n, buf]; }); });
      })).then(function (files) {
        return caches.open(CACHE).then(function (c) {
          return Promise.all(files.map(function (f) { return c.put(f[0], new Response(f[1], { headers: { "Content-Type": "text/html; charset=utf-8" } })); }));
        }).then(function () { st = load(); st.have = m.version; st.ver = m.version; st.tries = {}; save(st); note("version " + m.version + " téléchargée"); toast("Version " + m.version + " téléchargée.", "Appliquer"); });
      }).catch(function (e) { note("mise à jour : " + (e && e.message || e)); });
      return { done: jobs };
    }).catch(function (e) { note("mise à jour : " + (e && e.message || e)); });
  }
  function start() {
    var st = load(), shown = BUNDLED, source = Promise.resolve(null);
    if (st.ver && cmp(st.ver, BUNDLED) > 0 && (st.bad || []).indexOf(st.ver) < 0) {
      if ((st.tries && st.tries[st.ver] || 0) >= 2) { st.bad = (st.bad || []).concat([st.ver]); st.ver = ""; st.have = ""; save(st); note("version " + (st.bad[st.bad.length - 1]) + " écartée : démarrage échoué deux fois"); }
      else source = caches.open(CACHE).then(function (c) { return c.match(PAGE); }).then(function (r) { return r ? r.text() : null; }).then(function (h) { if (h && h.indexOf("</html>") > 0) { shown = st.ver; return h; } return null; }).catch(function () { return null; });
    } else if (st.ver && cmp(st.ver, BUNDLED) <= 0) { st.ver = ""; st.have = ""; save(st); } // l'APK installé est plus récent : on repart de lui
    source.then(function (h) { return h || fetch(PAGE.replace(".html", ".full.html")).then(function (r) { shown = BUNDLED; return r.text(); }); })
      .then(function (h) { return withShim(h).then(function (full) { return { html: full, ver: shown }; }); })
      .then(function (x) {
        var s2 = load(); if (x.ver !== BUNDLED) { s2.tries = s2.tries || {}; s2.tries[x.ver] = (s2.tries[x.ver] || 0) + 1; save(s2); }
        // la vérification ne retarde pas l'affichage de plus de 2,5 s ; elle n'a lieu qu'une fois toutes les 10 min
        return Promise.race([check(s2, x.ver) || null, new Promise(function (r) { setTimeout(r, 2500); })]).then(function () { return x; });
      }).then(function (x) {
        document.open(); document.write(x.html); document.close();
        // la page est jugée saine si elle signale elle-même la fin de son démarrage (window.__pageOk) et si son journal n'a pas d'erreur dans les 3 s.
        // Page quittée avant 3 s sans avoir fini de démarrer : essai non concluant, il n'est pas compté.
        var t0 = Date.now(), judged = false, judge = function (ev) {
          if (judged) return; judged = true; var bad = window.__pageOk !== true;
          if (bad && ev && ev.type === "pagehide") { var s4 = load(); if (s4.tries && s4.tries[x.ver]) { s4.tries[x.ver]--; save(s4); } return; }
          try { bad = bad || !!(window.Journal && window.Journal.load().some(function (e) { return e.k === "erreur" && e.t >= t0 - 500; })); } catch (e) { /* journal absent */ }
          if (!bad) { var s3 = load(); if (s3.tries && s3.tries[x.ver]) { s3.tries[x.ver] = 0; save(s3); } }
        };
        setTimeout(function () { judge(); }, 3000); window.addEventListener("pagehide", judge);
      }).catch(function (e) { document.body.textContent = "Chargement impossible : " + (e && e.message || e); });
  }
  // « Vérifier les mises à jour » (accueil) : oublie l'heure du dernier contrôle et recharge la page
  window.perflabCheckNow = function () { var s = load(); s.checked = 0; save(s); location.reload(); };
  start();
})();
