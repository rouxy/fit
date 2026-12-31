const { chromium } = require("playwright"); const crypto = require("crypto"), fs = require("fs");
const W = require("path").join(__dirname,"..","www")+"/", P = require("path").join(__dirname,"..","..")+"/";
const B = JSON.parse(fs.readFileSync(P + "app-version.json", "utf8")).version, V = B.split(".").map(Number), nx = k => V[0] + "." + String(V[1] + k).padStart(2, "0"), N1 = nx(1), N2 = nx(2);
const sha = b => crypto.createHash("sha256").update(b).digest("hex");
function variant(ver, extra) { const o = {}; for (const [n, f] of [["polar.html", "polar.html"], ["suivi.html", "suivi.html"], ["index.html", "index.html"]]) { let t = fs.readFileSync(P + f, "utf8"); t = t.replace(/APP_VERSION = "[\d.]+"/, 'APP_VERSION = "' + ver + '"'); if (extra && n === "polar.html") t = t.replace("</body>", extra + "</body>"); o[n] = Buffer.from(t); } return o; }
function manifest(files, ver, minApk, tamper) { const pages = {}; for (const n in files) pages[n] = { sha256: tamper && n === "suivi.html" ? "0".repeat(64) : sha(files[n]), size: files[n].length }; return JSON.stringify({ version: ver, minApk, pages }); }
async function run(name, files, ver, minApk, tamper, steps) {
  const b = await chromium.launch(), ctx = await b.newContext(), pg = await ctx.newPage(); const errs = []; pg.on("pageerror", e => errs.push(e.message));
  await ctx.route("https://rouxy.github.io/fit/**", r => { const u = new URL(r.request().url()), n = u.pathname.split("/").pop(); if (n === "app-version.json") return r.fulfill({ status: 200, headers: { "access-control-allow-origin": "*" }, contentType: "application/json", body: manifest(files, ver, minApk, tamper) }); if (files[n]) return r.fulfill({ status: 200, headers: { "access-control-allow-origin": "*" }, headers: { "access-control-allow-origin": "*" }, contentType: "text/html", body: files[n] }); r.fulfill({ status: 404, body: "" }); });
  await steps(pg, ctx, errs); await b.close();
}
(async () => {
  const ok = (c, m) => { console.log((c ? "OK  " : "KO  ") + m); if (!c) process.exitCode = 1; };
  const url = "http://localhost:8766/polar.html";
  // 1 + 2 : amorçage depuis l'APK puis téléchargement et application de la N+1
  await run("maj", variant(N1), N1, 18, false, async (pg) => {
    await pg.goto(url); await pg.waitForFunction(() => window.APP_VERSION, null, { timeout: 8000 });
    ok(await pg.evaluate(() => APP_VERSION) === B, "première ouverture : version embarquée");
    try { await pg.waitForFunction((v) => JSON.parse(localStorage.getItem("perflab-upd") || "{}").ver === v, N1, { timeout: 8000 }); } catch (e) { console.log(await pg.evaluate(() => [localStorage.getItem("perflab-upd"), Journal.load().slice(-4)])); throw e; }
    ok((await pg.locator("text=Version " + N1 + " téléchargée").count().then(n => n > 0) || await pg.waitForSelector("text=Version " + N1 + " téléchargée", { timeout: 5000 }).then(() => true, () => false)), "mise à jour téléchargée");
    await pg.goto(url); await pg.waitForFunction(() => window.APP_VERSION, null, { timeout: 8000 });
    ok(await pg.evaluate(() => APP_VERSION) === N1, "ouverture suivante : version N+1 affichée");
    ok(await pg.evaluate(() => !!document.getElementById("btnDiag") && !!document.querySelector("header")), "page complète rendue après document.write");
    await pg.goto("http://localhost:8766/suivi.html"); await pg.waitForFunction(() => window.APP_VERSION, null, { timeout: 8000 });
    ok(await pg.evaluate(() => APP_VERSION) === N1, "Suivi aussi en N+1");
  });
  // 3 : empreinte fausse
  await run("hash", variant(N1), N1, 18, true, async (pg) => {
    await pg.goto(url); await pg.waitForFunction(() => window.APP_VERSION, null, { timeout: 8000 }); await pg.waitForTimeout(2500);
    const st = await pg.evaluate(() => JSON.parse(localStorage.getItem("perflab-upd") || "{}"));
    ok(!st.ver, "empreinte fausse : rien n'est gardé");
  });
  // 4 : APK trop ancien
  await run("apk", variant(N1), N1, 19, false, async (pg) => {
    await pg.goto(url); await pg.waitForFunction(() => window.APP_VERSION, null, { timeout: 8000 }); await pg.waitForTimeout(2500);
    const st = await pg.evaluate(() => JSON.parse(localStorage.getItem("perflab-upd") || "{}"));
    ok(!st.ver && st.needApk === N1, "APK trop ancien : version non appliquée, bandeau signalé");
  });
  // 5 : version qui plante au démarrage -> écartée
  await run("crash", variant(N2, '<script>setTimeout(function(){throw new Error("boom")},100)</script>'), N2, 18, false, async (pg) => {
    await pg.goto(url); await pg.waitForFunction(() => window.APP_VERSION, null, { timeout: 8000 });
    await pg.waitForFunction((v) => JSON.parse(localStorage.getItem("perflab-upd") || "{}").ver === v, N2, { timeout: 8000 });
    const vers = [];
    for (let i = 0; i < 3; i++) { await pg.goto(url); await pg.waitForFunction(() => window.APP_VERSION, null, { timeout: 8000 }); await pg.waitForTimeout(3300); vers.push(await pg.evaluate(() => APP_VERSION)); }
    console.log("versions affichées :", vers.join(" "));
    ok(vers[0] === N2 && vers[1] === N2 && vers[2] === B, "la N+2 qui plante est écartée à la 3e ouverture");
    const st = await pg.evaluate(() => JSON.parse(localStorage.getItem("perflab-upd") || "{}")); ok((st.bad || []).includes(N2), "N+2 marquée mauvaise");
  });
  // 6 : erreur de syntaxe dans Live -> aucune erreur au journal, mais la page ne signale jamais sa fin de démarrage
  { const f = variant(N2); f["polar.html"] = Buffer.from(f["polar.html"].toString().replace('"use strict"', '"use strict"; var = 3'));
    const last = f["polar.html"].toString(); f["polar.html"] = Buffer.from(last.replace(/window\.__pageOk = [^;]+;/, "window.__pageOk = ;"));
    await run("syntaxe", f, N2, 18, false, async (pg) => {
      await pg.goto(url); await pg.waitForFunction((v) => JSON.parse(localStorage.getItem("perflab-upd") || "{}").ver === v, N2, { timeout: 12000 });
      for (let i = 0; i < 3; i++) { await pg.goto(url); await pg.waitForTimeout(4500); }
      ok(await pg.evaluate(() => window.APP_VERSION) === B, "page cassée par une erreur de syntaxe : retour à la version embarquée");
    }); }
})().catch(e => { console.error(e); process.exit(1); });
