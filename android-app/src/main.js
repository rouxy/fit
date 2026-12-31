// Prototype : FC du capteur Polar. La liaison Bluetooth et l'enregistrement sont faits par un service natif
// (HrService) qui continue écran éteint ; la page choisit le capteur puis ne fait que lire l'état.
import { BleClient } from "@capacitor-community/bluetooth-le";
import { ForegroundService } from "@capawesome-team/capacitor-android-foreground-service";
import { registerPlugin } from "@capacitor/core";

const NativeHr = registerPlugin("NativeHr");
const $ = (id) => document.getElementById(id);
const st = { dev: null, on: false, poll: null, lastErr: "", lastN: 0 };

function clock(s) { s = Math.max(0, Math.round(s)); return String(Math.floor(s / 60)).padStart(2, "0") + ":" + String(s % 60).padStart(2, "0"); }
function log(m) { const l = $("log"); l.textContent = new Date().toLocaleTimeString("fr-FR") + "  " + m + "\n" + l.textContent.split("\n").slice(0, 40).join("\n"); }

async function refresh() {
  try {
    const s = await NativeHr.getState(), now = Date.now();
    $("bpm").textContent = s.hr > 0 ? s.hr : "--";
    $("dur").textContent = s.running ? clock((now - s.startMs) / 1000) : "--:--";
    $("n").textContent = s.n;
    $("gap").textContent = s.maxGapMs ? (s.maxGapMs / 1000).toFixed(1) + " s" : "--";
    $("age").textContent = s.lastMs ? Math.round((now - s.lastMs) / 1000) + " s" : "--";
    $("drops").textContent = s.drops;
    if (s.error && s.error !== st.lastErr) { st.lastErr = s.error; log(s.error); }
    if (s.running && s.n > st.lastN + 0 && st.lastN === 0) log("premières mesures reçues");
    st.lastN = s.n;
    if (st.on && !s.running) { st.on = false; $("go").disabled = false; $("stop").disabled = true; log("service arrêté"); }
  } catch (e) { /* page en cours de reprise */ }
}
async function start() {
  $("go").disabled = true;
  try {
    await BleClient.initialize({ androidNeverForLocation: false });
    try { st.dev = await BleClient.requestDevice({ namePrefix: "Polar", optionalServices: ["0000180d-0000-1000-8000-00805f9b34fb"] }); }
    catch (e1) { log("recherche « Polar » : " + (e1.message || e1) + " — j'essaie avec tous les appareils"); st.dev = await BleClient.requestDevice({ optionalServices: ["0000180d-0000-1000-8000-00805f9b34fb"] }); }
    log("capteur choisi : " + (st.dev.name || st.dev.deviceId));
    try { const p = await ForegroundService.checkPermissions(); if (p.display !== "granted") await ForegroundService.requestPermissions(); } catch (e) { /* pas bloquant */ }
    await NativeHr.start({ address: st.dev.deviceId });
    st.on = true; st.lastN = 0; $("stop").disabled = false; log("service natif démarré");
  } catch (e) { log("erreur : " + (e.message || e)); $("go").disabled = false; }
}
async function stop() {
  $("stop").disabled = true;
  try { await NativeHr.stop(); } catch (e) { /* ok */ }
  st.on = false; log("séance arrêtée"); $("go").disabled = false; refresh();
}
$("go").addEventListener("click", start);
$("stop").addEventListener("click", stop);
document.addEventListener("visibilitychange", () => { log("page " + (document.hidden ? "masquée" : "visible")); if (!document.hidden) refresh(); });
let beat = Date.now(); setInterval(() => { const now = Date.now(), d = (now - beat) / 1000; beat = now; if (d > 8) log("page gelée " + Math.round(d) + " s (le service natif a continué)"); }, 2000);
setInterval(refresh, 1000); refresh();
