// Fabrique les pages de l'appli à partir des pages publiées (dossier parent). Chaque page de l'appli est un petit chargeur (src/loader.js)
// qui affiche la dernière version téléchargée, ou à défaut la copie embarquée « *.full.html » (polar avec le pont Bluetooth natif).
const fs = require("fs"), path = require("path");
const root = path.join(__dirname, ".."), parent = path.join(root, "..");
const www = path.join(root, "www");
fs.mkdirSync(www, { recursive: true });
function need(f) { const p = path.join(parent, f); if (!fs.existsSync(p)) { console.error(f + " introuvable à côté de android-app"); process.exit(1); } return fs.readFileSync(p, "utf8"); }

let man = {}; try { man = JSON.parse(need("app-version.json")); } catch (e) { console.error("app-version.json absent ou illisible : mises à jour sans APK désactivées (version lue dans polar.html)"); }
let polar = need("polar.html");
const bundled = man.version || (/APP_VERSION = "([\d.]+)"/.exec(polar) || [])[1] || "0", apk = man.minApk || 1;
const shim = fs.readFileSync(path.join(root, "shim", "shim.js"), "utf8");
if (!/<head[^>]*>/i.test(polar)) { console.error("balise <head> introuvable dans polar.html"); process.exit(1); }
// le pont est inséré en tout premier, avant le script de la page (qui teste navigator.bluetooth au chargement)
polar = polar.replace(/<head[^>]*>/i, (m) => m + "\n<script>" + shim.replace(/<\/script/gi, "<\\/script") + "</script>");
fs.writeFileSync(path.join(www, "polar.full.html"), polar);
fs.writeFileSync(path.join(www, "suivi.full.html"), need("suivi.html"));
fs.writeFileSync(path.join(www, "index.full.html"), need("index.html"));
fs.writeFileSync(path.join(www, "shim.js"), shim);
const loader = fs.readFileSync(path.join(root, "src", "loader.js"), "utf8").replace(/<\/script/gi, "<\\/script");
for (const page of ["index.html", "suivi.html", "polar.html"]) {
  const code = loader.replace("__PAGE__", page).replace("__BUNDLED__", bundled).replace("__APK__", String(apk));
  fs.writeFileSync(path.join(www, page), '<!doctype html><html lang="fr"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="color-scheme" content="dark light"><title>Performance Lab</title><style>html{background:#1e1f1c}</style><script>/* fond du thème choisi pendant le chargement */try{var t=localStorage.getItem("suivi-theme");document.documentElement.style.background=t==="light"?"#f4f7fb":t==="dark"?"#0a1020":"#1e1f1c"}catch(e){/* stockage indisponible */}</script><script>' + code + "</script></head><body></body></html>");
}
console.log("pages : version", bundled, "· APK", apk, "· polar", Math.round(polar.length / 1024), "Ko");
