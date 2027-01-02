// Web Bluetooth pour l'appli Android : reproduit navigator.bluetooth au-dessus du plugin natif « NativeBle ».
// Les notifications sont gardées par le service natif avec leur heure ; ici on les rejoue à la page dans l'ordre,
// en fixant Date.now() à l'heure de réception, donc la page reste exacte même après un gel écran éteint.
(function () {
  "use strict";
  var C = window.Capacitor;
  if (!C || !C.isNativePlatform || !C.isNativePlatform() || navigator.bluetooth || window.__nativeBleShim) return;
  window.__nativeBleShim = true;
  var NB = C.Plugins.NativeBle || C.registerPlugin("NativeBle");
  var BLE = C.Plugins.BluetoothLe || C.registerPlugin("BluetoothLe");
  var FS = C.Plugins.ForegroundService || C.registerPlugin("ForegroundService");

  // ---- horloge rejouée ----
  var realNow = Date.now.bind(Date), fake = null;
  Date.now = function () { return fake !== null ? fake : realNow(); };

  // ---- noms et UUID ----
  var NAMES = { generic_access: 0x1800, device_information: 0x180a, heart_rate: 0x180d, battery_service: 0x180f, running_speed_and_cadence: 0x1814, fitness_machine: 0x1826,
    heart_rate_measurement: 0x2a37, body_sensor_location: 0x2a38, heart_rate_control_point: 0x2a39, battery_level: 0x2a19, rsc_measurement: 0x2a53,
    model_number_string: 0x2a24, serial_number_string: 0x2a25, firmware_revision_string: 0x2a26, hardware_revision_string: 0x2a27, software_revision_string: 0x2a28, manufacturer_name_string: 0x2a29 };
  function full(u) {
    if (typeof u === "number") u = u.toString(16);
    else if (NAMES[u] !== undefined) u = NAMES[u].toString(16);
    u = String(u).toLowerCase();
    if (/^[0-9a-f]{1,4}$/.test(u)) return "0000" + ("0000" + u).slice(-4) + "-0000-1000-8000-00805f9b34fb";
    return u;
  }
  function hexOf(dv) { var b = new Uint8Array(dv.buffer || dv, dv.byteOffset || 0, dv.byteLength === undefined ? dv.length : dv.byteLength), s = ""; for (var i = 0; i < b.length; i++) s += (b[i] < 16 ? "0" : "") + b[i].toString(16); return s; }
  function dvOf(hex) { var n = hex.length / 2, b = new Uint8Array(n); for (var i = 0; i < n; i++) b[i] = parseInt(hex.substr(2 * i, 2), 16); return new DataView(b.buffer); }
  function bytesOf(v) { if (v instanceof ArrayBuffer) return new Uint8Array(v); return new Uint8Array(v.buffer, v.byteOffset, v.byteLength); }
  function err(name, msg) { var e = new Error(msg); e.name = name; return e; }
  function wrapErr(e) { return err("NetworkError", e && e.message ? e.message : String(e)); }

  // ---- objets Web Bluetooth ----
  var devices = {}, chars = {}; // adresse -> appareil ; adresse|service|car -> caractéristique
  function handlerProp(obj, evt) {
    var h = null;
    Object.defineProperty(obj, "on" + evt, { get: function () { return h; }, set: function (f) { if (h) obj.removeEventListener(evt, h); h = f; if (f) obj.addEventListener(evt, f); }, configurable: true });
  }
  function Char(dev, svc, info) {
    var t = new EventTarget(); t.service = svc; t.uuid = info.uuid; t.value = null;
    t.properties = { read: !!info.properties.read, write: !!info.properties.write, writeWithoutResponse: !!info.properties.writeWithoutResponse, notify: !!info.properties.notify, indicate: !!info.properties.indicate, broadcast: false, authenticatedSignedWrites: false, reliableWrite: false, writableAuxiliaries: false };
    handlerProp(t, "characteristicvaluechanged");
    var a = dev.id, sv = svc.uuid, ch = info.uuid;
    t.readValue = function () { return NB.read({ address: a, service: sv, char: ch }).then(function (r) { t.value = dvOf(r.value); return t.value; }, function (e) { throw wrapErr(e); }); };
    function wr(v, resp) { return NB.write({ address: a, service: sv, char: ch, value: hexOf(bytesOf(v)), response: resp }).then(function () {}, function (e) { throw wrapErr(e); }); }
    t.writeValue = function (v) { return wr(v, true); };
    t.writeValueWithResponse = function (v) { return wr(v, true); };
    t.writeValueWithoutResponse = function (v) { return wr(v, false); };
    t.startNotifications = function () { t._since = realNow() - 500; return NB.subscribe({ address: a, service: sv, char: ch, on: true }).then(function () { return t; }, function (e) { throw wrapErr(e); }); };
    t.stopNotifications = function () { return NB.subscribe({ address: a, service: sv, char: ch, on: false }).then(function () { return t; }, function (e) { throw wrapErr(e); }); };
    chars[a + "|" + sv + "|" + ch] = t;
    return t;
  }
  function Service(dev, info) {
    var s = { device: dev, uuid: info.uuid, isPrimary: true, _chars: null };
    s._chars = info.characteristics.map(function (c) { return Char(dev, s, c); });
    s.getCharacteristic = function (u) { u = full(u); var c = s._chars.filter(function (x) { return x.uuid === u; })[0]; return c ? Promise.resolve(c) : Promise.reject(err("NotFoundError", "caractéristique " + u + " introuvable")); };
    s.getCharacteristics = function (u) { var l = u === undefined ? s._chars : s._chars.filter(function (x) { return x.uuid === full(u); }); return l.length ? Promise.resolve(l) : Promise.reject(err("NotFoundError", "aucune caractéristique")); };
    return s;
  }
  function Device(addr, name) {
    var d = new EventTarget(); d.id = addr; d.name = name || null; d._services = [];
    handlerProp(d, "gattserverdisconnected");
    var g = d.gatt = { device: d, connected: false };
    g.connect = function () {
      return NB.connect({ address: addr }).then(function () { return NB.discover({ address: addr }); }).then(function (r) {
        d._services = r.services.map(function (s) { return Service(d, s); }); g.connected = true; return g;
      }, function (e) { throw wrapErr(e); });
    };
    g.disconnect = function () { g.connected = false; NB.disconnect({ address: addr }).catch(function () {}); };
    g.getPrimaryService = function (u) { u = full(u); var s = d._services.filter(function (x) { return x.uuid === u; })[0]; return s ? Promise.resolve(s) : Promise.reject(err("NotFoundError", "service " + u + " introuvable")); };
    g.getPrimaryServices = function (u) { var l = u === undefined ? d._services : d._services.filter(function (x) { return x.uuid === full(u); }); return Promise.resolve(l); };
    d.watchAdvertisements = function () { return Promise.reject(err("NotSupportedError", "non pris en charge")); };
    devices[addr] = d;
    return d;
  }

  // ---- journal d'événements natif -> page ----
  var seq = 0, pumping = false;
  NB.drain({ from: 9007199254740991 }).then(function (r) { seq = Math.max(seq, r.next); }, function () {});
  // Flux PMD (accéléromètre, PPG, gyroscope) : la page cale l'horloge du capteur sur l'heure de réception en gardant le minimum.
  // Les retards variables de la pile Android feraient glisser ce minimum et superposer les trames sur les courbes.
  // On donne donc à la page une heure de réception lissée : date du capteur + retard stable (suivi lent, ±2 ms par trame).
  var PMD_DATA = "fb005c82-02e7-f387-1cad-8acd2d8df0c8", pmdLate = {}, pmdLast = {}, pmdDup = 0;
  function pmdTime(ev, dv) {
    if (ev["char"] !== PMD_DATA || dv.byteLength < 10) return ev.t;
    var ty = dv.getUint8(0) & 63, tsn = (dv.getUint32(1, true) + dv.getUint32(5, true) * 4294967296) / 1e6;
    // horloge du capteur revenue en arrière de plus de 5 s : il a redémarré, on recale au lieu de tout prendre pour des doublons
    if (pmdLast[ty] !== undefined && tsn < pmdLast[ty] - 5000) { pmdLast = {}; pmdLate = {}; try { if (window.Journal) Journal.add("capteur", "horloge du capteur recalée (redémarrage)"); } catch (x) { /* journal absent */ } }
    if (pmdLast[ty] !== undefined && tsn <= pmdLast[ty]) { pmdDup++; if (pmdDup % 50 === 1 && window.logBle) try { window.logBle("!", "pont : " + pmdDup + " trame(s) PMD en double ignorée(s)"); } catch (x) {} return null; }
    pmdLast[ty] = tsn;
    var type = dv.getUint8(0) & 63, ts = (dv.getUint32(1, true) + dv.getUint32(5, true) * 4294967296) / 1e6, lat = ev.t - ts, m = pmdLate[type];
    if (m === undefined) m = lat; else if (lat < m) m -= Math.min(m - lat, 2); else m += 0.3;
    pmdLate[type] = m;
    return Math.round(ts + m);
  }
  function dispatch(ev) {
    var d = devices[ev.address]; if (!d) return;
    if (ev.type === "disc") { try { if (window.Journal) Journal.add("capteur", "liaison coupée par le système (" + (ev["char"] || "?") + ")"); } catch (x) { /* journal absent */ } if (d.gatt.connected) { d.gatt.connected = false; var e1 = new Event("gattserverdisconnected"); fake = ev.t; try { d.dispatchEvent(e1); } finally { fake = null; } } }
    else if (ev.type === "conn") { d.gatt.connected = true; }
    else if (ev.type === "notify") {
      var c = chars[ev.address + "|" + ev.service + "|" + ev["char"]]; if (!c) return;
      // on ignore les anciennes notifications (session précédente, page rechargée) et tout ce qui remonte dans le temps
      if (c._since === undefined || ev.t < c._since || ev.t < (c._last || 0)) return; c._last = ev.t;
      c.value = dvOf(ev.value); var e2 = new Event("characteristicvaluechanged");
      var pt = pmdTime(ev, c.value); if (pt === null) return;
      fake = pt; try { c.dispatchEvent(e2); } finally { fake = null; }
    }
  }
  function pump() {
    if (pumping) return; pumping = true;
    NB.drain({ from: seq }).then(function (r) { r.events.forEach(function (e) { if (e.seq < seq) return; try { dispatch(e); } catch (x) { console.error(x); } }); seq = r.next; }, function () {}).then(function () { pumping = false; });
  }
  setInterval(pump, 150);
  document.addEventListener("visibilitychange", function () { if (!document.hidden) pump(); });

  // ---- sélection d'un appareil (fenêtre native du plugin Bluetooth) ----
  var inited = null;
  function init() { return inited || (inited = BLE.initialize({ androidNeverForLocation: false }).then(function () { return FS.requestPermissions().catch(function () {}); })); }
  function pickOptions(o) {
    var out = { optionalServices: (o.optionalServices || []).map(full) };
    if (o.acceptAllDevices) return out;
    var svcs = [], names = [], prefixes = [];
    (o.filters || []).forEach(function (f) {
      (f.services || []).forEach(function (s) { svcs.push(full(s)); });
      if (f.name) names.push(f.name); if (f.namePrefix) prefixes.push(f.namePrefix);
    });
    // le sélecteur natif accepte un seul nom : si le filtre ne se résume pas à un nom, on prend les services
    if (svcs.length && !(prefixes.length === 1 && !names.length && (o.filters || []).length === 1)) out.services = svcs;
    else if (prefixes.length === 1) out.namePrefix = prefixes[0];
    else if (names.length === 1) out.name = names[0];
    return out;
  }
  var bt = {
    getAvailability: function () { return Promise.resolve(true); },
    requestDevice: function (opts) {
      opts = opts || {};
      return init().then(function () { return BLE.requestDevice(pickOptions(opts)); }).then(function (r) { return devices[r.deviceId] || Device(r.deviceId, r.name); },
        function (e) { var m = e && e.message || String(e); throw err(/cancel/i.test(m) ? "NotFoundError" : "NetworkError", m); });
    }
  };
  Object.defineProperty(navigator, "bluetooth", { value: bt, configurable: true });


  // ---- GPS natif : service au premier plan, points rejoués à la page avec leur heure (navigator.geolocation.watchPosition) ----
  var NG = C.Plugins.NativeGps || C.registerPlugin("NativeGps"), gwatch = {}, gnext = 0, gseq = 0, gOn = false, gBusy = false, gStarting = false, gKept = false, gOrphan = 0;
  window.__nativeGps = true; window.__nativeV = 3; // 2 : le pont ne renvoie que les nouveautés ; 3 : positions poussées à la page, GPS gardé si elle se recharge
  function gAny() { for (var k in gwatch) return true; return false; }
  function gFail(code, msg) { var cb = []; for (var k in gwatch) cb.push(gwatch[k]); gwatch = {}; gOn = false; cb.forEach(function (w) { try { if (w.err) w.err({ code: code, message: msg }); } catch (x) { console.error(x); } }); }
  function gStart() {
    if (gOn || gStarting) return; gStarting = true;
    try { FS.requestPermissions().catch(function () {}); } catch (x) { /* notification facultative */ }
    NG.start().then(function (r) { gseq = gKept && r.first ? r.first : r.next || 0; gKept = false; clearTimeout(gOrphan); gOn = true; gStarting = false; if (!gAny()) gStop(); }, function (e) {
      gStarting = false; var m = e && e.message || String(e);
      if (/permission/i.test(m)) gFail(1, "permission refusée"); else if (/desactive/i.test(m)) gFail(2, "GPS désactivé dans les réglages du téléphone"); else gFail(2, m);
    });
  }
  function gStop() { if (!gOn && !gStarting) return; gOn = false; NG.stop().catch(function () {}); }
  function gPump() {
    if (!gOn || gBusy) return; gBusy = true;
    NG.drain({ from: gseq }).then(function (r) {
      r.fixes.forEach(function (f) {
        if (f.seq < gseq) return;
        var pos = { coords: { latitude: f.lat, longitude: f.lon, altitude: f.alt, accuracy: f.acc === null ? 9999 : f.acc, altitudeAccuracy: null, heading: f.brg, speed: f.spd }, timestamp: f.t };
        fake = f.t; try { for (var k in gwatch) { try { gwatch[k].ok(pos); } catch (x) { console.error(x); } } } finally { fake = null; }
      });
      gseq = r.next; window.__gpsOff = !!r.off;
      if (r.stopped && gOn) gFail(2, r.stopped === "notification" ? "GPS arrêté depuis la notification" : "Le GPS n’a pas pu démarrer");
    }, function () {}).then(function () { gBusy = false; });
  }
  setInterval(gPump, 500);
  // GPS resté actif d'une page précédente, ou page quittée : personne ne lit plus les points, on l'arrête
  // … sauf pendant une séance : la page a laissé un repère, le GPS continue et ses positions attendent la reprise (3 minutes au plus sans page pour les lire)
  function gGarde() { try { var t = +localStorage.getItem("perflab-gps-garde"); return t > 0 && realNow() - t < 60000; } catch (x) { return false; } }
  if (gGarde()) { gKept = true; gOrphan = setTimeout(function () { if (!gOn && !gStarting) { gKept = false; NG.stop().catch(function () {}); } }, 180000); } else NG.stop().catch(function () {});
  window.addEventListener("pagehide", function () { if (gOn || gStarting) { gwatch = {}; if (gGarde()) gOn = false; else gStop(); } });
  // une position ou une mesure vient d'arriver : on la lit tout de suite, sans attendre une minuterie ralentie écran verrouillé
  try { if (NG.addListener) NG.addListener("fix", function () { gPump(); }); if (NB.addListener) NB.addListener("ev", function () { pump(); }); } catch (x) { /* ancienne application : minuteries seules */ }
  window.__gpsInfo = function (t) { if (NG.info) NG.info({ text: String(t || "").slice(0, 120) }).catch(function () {}); };
  document.addEventListener("visibilitychange", function () { if (!document.hidden) gPump(); });
  var geoOrig = navigator.geolocation, gid = 0;
  var geo = {
    watchPosition: function (ok, err) { var id = ++gid; gwatch[id] = { ok: ok, err: err }; gStart(); return id; },
    clearWatch: function (id) { delete gwatch[id]; if (!gAny()) gStop(); },
    getCurrentPosition: function (ok, err, o) { return geoOrig ? geoOrig.getCurrentPosition(ok, err, o) : (err && err({ code: 2, message: "indisponible" })); }
  };
  try { Object.defineProperty(navigator, "geolocation", { value: geo, configurable: true }); } catch (e) { /* conservé tel quel */ }

  // ---- écran allumé (remplace l'API Wake Lock absente de la WebView) ----
  var holders = 0;
  function keep(on) { holders = Math.max(0, holders + (on ? 1 : -1)); NB.keepScreenOn({ on: holders > 0 }).catch(function () {}); }
  if (!navigator.wakeLock) Object.defineProperty(navigator, "wakeLock", { value: { request: function () { keep(true); var done = false; return Promise.resolve({ released: false, release: function () { if (!done) { done = true; keep(false); } return Promise.resolve(); }, addEventListener: function () {} }); } }, configurable: true });
})();
