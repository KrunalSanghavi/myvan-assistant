// Golden fixtures for the Android app (#85). Loads index.html in a browser, runs the real JS
// (PARAMS decoders, parseMsgs, FIND_SAFE, demo.emulate, trackDrive/endDrive, mergeSync/sealSync, evalRules) and writes what it produced as JSON.
// The Kotlin tests check that their ports give the same answers. Run `npm run fixtures` after
// changing PARAMS, parseMsgs, FIND_SAFE, the demo van, drive recording or sync; CI fails if the files are stale.
// Math.random and performance.now are replaced by a seeded generator and a fake clock, so the
// output is the same on every run.
import { chromium } from "@playwright/test";
import { mkdirSync, writeFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { pathToFileURL } from "node:url";

const root = resolve(import.meta.dirname, "..");
const OBD = resolve(root, "android/core/obd/src/test/resources/fixtures");
const DEMO = resolve(root, "android/core/testing/src/main/resources/demo-van.json");
const DRIVES = resolve(root, "android/core/domain/src/test/resources/fixtures");
const SYNC = resolve(root, "android/core/sync/src/test/resources/fixtures");

const browser = await chromium.launch({ channel: process.env.CI ? undefined : (process.env.PW_CHANNEL || "chrome") });
const page = await browser.newPage();
await page.goto(pathToFileURL(resolve(root, "index.html")).href);
await page.waitForFunction(() => typeof PARAMS !== "undefined" && typeof demo !== "undefined");

const out = await page.evaluate(async () => {
  // Seeded random (mulberry32) and a clock the script moves by hand.
  let seed = 85, clock = 0;
  Math.random = () => { seed = (seed + 0x6D2B79F5) | 0; let t = Math.imul(seed ^ (seed >>> 15), 1 | seed); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
  performance.now = () => clock;
  const val = v => (Number.isFinite(v) ? v : null);

  // 1. PID decoders: the standard PID and any alternative PID each parameter can be read from.
  const pids = [];
  const fixed = [[0x12, 0x34, 0x56, 0x78, 0x9A, 0xBC, 0xDE], [0x80, 0x00, 0x80, 0x00, 0x00, 0x00, 0x00], [0x7F, 0xFF, 0x01, 0x02, 0x03, 0x04, 0x05], [0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07]];
  const add = (key, pid, n, f, enc, g, extra = []) => {
    const inputs = [Array(n).fill(0), Array(n).fill(0xFF), ...fixed.map(b => b.slice(0, n)), ...extra];
    if (enc && g) for (const v of [g[0], (g[0] + g[1]) / 2, g[1], g[0] + (g[1] - g[0]) * 0.37]) inputs.push(enc(v));
    const seen = new Set(), samples = [];
    for (const bytes of inputs) { const k = bytes.join(","); if (seen.has(k)) continue; seen.add(k); samples.push({ bytes, value: val(f(bytes)) }); }
    pids.push({ key, pid, n, samples });
  };
  for (const p of PARAMS) {
    if (p.pid == null || !p.f) continue;
    add(p.key, p.pid, p.n, p.f, p.enc, p.g);
    if (p.alt != null) add(p.key, p.alt, p.altN || p.n, p.altF || p.f, p.altEnc || p.enc, p.g,
      p.altF ? [[0x02, 0x50, 0x60], [0x04, 0x10, 0x20, 0x30, 0x40], [0x02, 0x50], [0x00, 0x30, 0x40, 0x50, 0x60]] : []);
  }
  pids.sort((a, b) => a.pid - b.pid);

  // 2. Raw ELM replies through parseMsgs. Hand-written cases plus the demo van's own multi-frame VIN.
  const raws = [
    "41 0C 0A C4", "410D3A", "41 05 7B \r\r", "SEARCHING...\r41 00 BE 3F A8 13", "BUS INIT: ...OK\r41 00 BE 3F A8 13",
    "NO DATA", "SEARCHING...\rNO DATA", "UNABLE TO CONNECT", "SEARCHING...\rUNABLE TO CONNECT", "CAN ERROR", "?", "STOPPED", "BUS BUSY", "BUFFER FULL",
    "41 00 BE 3F A8 13\r41 00 00 18 00 00", "7E8 06 41 00 BE 3F A8 13\r7E9 06 41 00 00 18 00 00",
    "014\r0: 49 02 01 35 46 4E\r1: 52 4C 36 48 39 58 4A\r2: 42 44 45 4D 4F 30 31",
    "00A\r0:43040456\r1:0174000000", "0:490201\r1:3546",
    "43 01 04 56\r43 00", "7F 22 31", "7F 22 78\r62 F1 90 41", "ELM327 v1.5", "OK", "12.4V", "41 0C 0A C", "41 0c 0a c4", "\r\r"
  ];
  demo.t0 = 0;
  for (const c of ["0902", "0100", "03", "07", "0A", "0600", "0605", "020C00", "010C"]) raws.push(demo.emulate(c));
  const transcripts = raws.map(raw => { try { return { raw, msgs: parseMsgs(raw).map(m => m.bytes) }; } catch (e) { return { raw, error: e.message }; } });

  // 3. The finder's read-only allowlist, with examples it must accept and refuse.
  const cand = ["22F190", "222202", "220000", "22FFFF", "2100", "21FF", "1A87", "1A9B", "1902FF", "190208",
    "2E F190", "2EF19000", "3101FF00", "1003", "1001", "04", "1101", "14FFFFFF", "2701", "22F19", "22F1900", "21F", "1902", "19020", "1A", "1903FF", "22f190", "ATMA", "ATPP0CSV", "0100", "03", ""];
  const findSafe = { source: FIND_SAFE.source, accept: cand.filter(c => FIND_SAFE.test(c)), reject: cand.filter(c => !FIND_SAFE.test(c)) };

  // 4. The demo van for the Android fake transport: setup answers, then every live PID once a second over one 70-second loop.
  demo.t0 = 0; demo.cleared = false; demo.engineOff = false; demo.silent = false; demo.p29 = false; demo.hdr = undefined; clock = 0;
  const init = {};
  for (const c of ["ATZ", "ATI", "ATDPN", "ATDP", "0902", "0101", "03", "07", "0A"]) init[c] = demo.emulate(c);
  for (let b = 0; b <= 0xC0; b += 0x20) init["01" + hex2(b)] = demo.emulate("01" + hex2(b));
  const live = [...demo.sup].filter(p => p % 0x20 && p !== 1).sort((a, b) => a - b);
  const series = { ATRV: [] };
  for (const p of live) series["01" + hex2(p)] = [];
  for (let s = 0; s < 70; s++) {
    clock = s * 1000;
    for (const k of Object.keys(series)) series[k].push(demo.emulate(k));
  }
  // 5. Drive recording (trackDrive, endDrive): seeded drives fed one tick a second. Each tick lists the readings
  // that arrived (none during a gap); the Kotlin DriveTracker must save the same summary.
  const realNow = Date.now;
  Date.now = () => clock;
  store.set("fuelPrice", { v: 3.49, u: "gal" });
  const r = (a, b) => a + (b - a) * Math.random();
  const drivesOut = [];
  const scenario = (name, ticks) => {
    state.mode = "ble"; state.drive = null; state.offV = []; state.m06 = null; state.lastTrip = null;
    for (const k in V) delete V[k];
    for (const k in VT) delete VT[k];
    clearCheckpoint(); store.set("drives", []); driveCache = null;
    const inputs = [];
    for (const tk of ticks) {
      clock = tk.t;
      if (tk.v) for (const [k, v] of Object.entries(tk.v)) { V[k] = v; VT[k] = clock; }
      inputs.push({ t: tk.t, v: tk.v || null });
      trackDrive();
    }
    drivesOut.push({ name, inputs, saved: store.get("drives", []) });
  };
  const longDrive = () => {
    const ticks = [];
    let ect = 18, t = 0;
    for (; t < 30000; t += 1000) ticks.push({ t, v: { rpm: 0, speed: 0, batt: +r(12.55, 12.65).toFixed(2), ect } });
    for (; t < 33000; t += 1000) ticks.push({ t, v: { rpm: 0, speed: 0, batt: +r(10.3, 10.9).toFixed(2), ect } });
    for (let s = 0; t < 900000; t += 1000, s++) {
      if (t >= 400000 && t < 431000) { ticks.push({ t }); continue; }   // Bluetooth dropped: nothing arrives
      ect = Math.min(91, ect + 0.17);
      const phase = t < 300000 ? "town" : t < 600000 ? (t < 660000 ? "idle" : "town") : "highway";
      const speed = phase === "idle" ? 0 : phase === "highway" ? r(85, 115) : Math.max(0, 40 + 25 * Math.sin(s / 20) + r(-5, 5));
      const v = { rpm: speed < 2 ? r(680, 720) : r(1200, 2600), speed: +speed.toFixed(0), ect: +ect.toFixed(0), tps: speed < 2 ? r(12, 16) : r(18, 40),
        maf: speed < 2 ? r(3.4, 4.2) : r(8, 40), lambda: r(0.98, 1.02), batt: +r(13.9, 14.3).toFixed(2),
        ltft1: +r(0, 3).toFixed(1), ltft2: +r(4, 7).toFixed(1), stft1: +r(-2, 2).toFixed(1), stft2: +r(-1, 3).toFixed(1), o2b1s2: +r(0.6, 0.75).toFixed(3), o2b2s2: +r(0.55, 0.8).toFixed(3) };
      if (s % 7 === 3) delete v.maf;   // not every reading comes every tick
      ticks.push({ t, v });
    }
    for (const end = t + 26000; t < end; t += 1000) ticks.push({ t, v: { rpm: 0, speed: 0, batt: +r(12.3, 12.5).toFixed(2) } });
    return ticks;
  };
  scenario("fifteen minutes with a gap", longDrive());
  scenario("too short to keep", [...Array(100)].map((_, i) => ({ t: i * 1000, v: { rpm: i < 70 ? 800 : 0, speed: i < 70 ? 20 : 0, ect: 60, batt: 14 } })));
  Date.now = realNow;

  // 6. Cloud sync: mergeSync on hand-made pairs, and sealed files (with and without a passphrase) for openSync.
  // Random bytes and the header's time are fixed so the files are the same on every run.
  const L1 = { data: { drives: [{ t: 1, dur: 200, km: 1.5 }, { t: 3, dur: 300, km: 2 }], fuelPrice: { v: 3.49, u: "gal" }, services: [{ id: "a", x: 1 }, { id: "b", x: 2 }], units: "us", vin: "5FNRL6H9XJB000001" },
    mtimes: { drives: 10, fuelPrice: 50, services: 20, vin: 5 }, tomb: { z: 4 } };
  const R1 = { data: { drives: [{ t: 2, dur: 250, partial: true, gapSec: 31 }, { t: 3, dur: 301, km: 2.1 }], fuelPrice: { v: 3.99, u: "gal" }, services: [{ id: "b", x: 3 }, { id: "c", x: 4 }],
    "car.x1.drives": [{ t: 5, dur: 500 }], "note:abc": "hello", vin: "5FNRL6H9XJB000002", theme: "dark" }, mtimes: { drives: 30, fuelPrice: 40, services: 25, "car.x1.drives": 5, vin: 5 }, tomb: { a: 99, z: 2 } };
  const empty = { data: {}, mtimes: {}, tomb: {} };
  const many = { data: { drives: [...Array(410)].map((_, i) => ({ t: 1000 + i * 2, dur: 130 })) }, mtimes: { drives: 7 }, tomb: {} };
  const many2 = { data: { drives: [...Array(5)].map((_, i) => ({ t: 1001 + i * 2, dur: 140 })) }, mtimes: { drives: 9 }, tomb: {} };
  const merges = [[L1, R1], [R1, L1], [empty, R1], [L1, empty], [many, many2]].map(([L, R]) => ({ L, R, M: mergeSync(L, R) }));
  const realRandom = crypto.getRandomValues.bind(crypto);
  let rb = 7;
  crypto.getRandomValues = a => { for (let i = 0; i < a.length; i++) a[i] = (rb = (rb * 73 + 41) % 256); return a; };
  const fixHead = t => { const f = JSON.parse(t); f.updated = "2026-01-01T00:00:00.000Z"; f.appVersion = "fixture"; return JSON.stringify(f); };
  const body = mergeSync(L1, R1);
  const sealed = [
    { pass: "", text: fixHead(await sealSync(body, "")), body },
    { pass: "correct horse battery", text: fixHead(await sealSync(body, "correct horse battery")), body },
  ];
  crypto.getRandomValues = realRandom;
  // 7. Alert rules: evalRules on hand-made readings (metric, as the app stores them), shown in US units.
  // Fuel is already the smoothed value; fuelSamples is how many readings went into it.
  const ruleCases = [
    { name: "all normal, warm idle", V: { rpm: 700, speed: 0, tps: 12, ect: 90, maf: 3.8, batt: 14.1, ltft1: 2.3, ltft2: -1.6, stft1: 0.8, stft2: -2.3, fuel: 60 }, fuelSamples: 15 },
    { name: "overheating", V: { rpm: 2100, speed: 88, ect: 117, batt: 14.0 }, fuelSamples: 0 },
    { name: "running hot", V: { rpm: 2100, speed: 88, ect: 111.4, batt: 14.0 }, fuelSamples: 0 },
    { name: "sensor open circuits", V: { rpm: 800, ect: -40, iat: -40, batt: 14 }, fuelSamples: 0 },
    { name: "thermostat stuck open", V: { rpm: 1800, speed: 60, ect: 65, runtime: 1260, batt: 14.2 }, fuelSamples: 0 },
    { name: "lean and rich banks", V: { rpm: 2000, speed: 70, ect: 92, ltft1: 12.5, ltft2: -21.09375, stft1: 21.875, stft2: -20.3125, batt: 14.1 }, fuelSamples: 0 },
    { name: "idle and airflow out of range", V: { rpm: 1000, speed: 0, tps: 10, ect: 88, maf: 7.6, batt: 14 }, fuelSamples: 0 },
    { name: "low idle, low airflow", V: { rpm: 520, speed: 0, ect: 95, maf: 1.75, batt: 14 }, fuelSamples: 0 },
    { name: "charging low", V: { rpm: 750, ect: 90, batt: 11.85 }, fuelSamples: 0 },
    { name: "charging low side and high", V: { rpm: 750, ect: 90, batt: 12.25 }, fuelSamples: 0 },
    { name: "overcharging", V: { rpm: 2500, speed: 50, ect: 90, batt: 15.35 }, fuelSamples: 0 },
    { name: "charging high", V: { rpm: 2500, speed: 50, ect: 90, ecuv: 14.95 }, fuelSamples: 0 },
    { name: "engine off, battery very low", V: { rpm: 0, batt: 11.65 }, fuelSamples: 0 },
    { name: "engine off, battery low", V: { rpm: 0, batt: 12.05 }, fuelSamples: 0 },
    { name: "hot catalysts and oil", V: { rpm: 3000, speed: 100, ect: 95, cat1: 1004.5, cat2: 960, oil: 131, batt: 14 }, fuelSamples: 0 },
    { name: "fuel low, enough samples", V: { rpm: 1500, speed: 40, ect: 90, fuel: 8.2352941, batt: 14 }, fuelSamples: 5 },
    { name: "fuel low, too few samples", V: { rpm: 1500, speed: 40, ect: 90, fuel: 8.2352941, batt: 14 }, fuelSamples: 4 },
  ];
  const realUnits = units;
  units = "us";
  const rules = ruleCases.map(c => {
    for (const k of Object.keys(V)) delete V[k];
    Object.assign(V, c.V);
    fuelRaw.length = 0; for (let i = 0; i < c.fuelSamples; i++) fuelRaw.push(c.V.fuel ?? 0);
    const out = evalRules().map(({ id, level, title, detail, guide, keys }) => ({ id, level, title, detail, guide, keys }));
    return { ...c, alerts: out, speech: out.map(alertSpeech) };
  });
  units = realUnits;
  for (const k of Object.keys(V)) delete V[k];
  fuelRaw.length = 0;

  const sync = { syncable: syncable.toString().match(/\/(\^.*\$)\//)[1], merges, sealed, format: SYNC_FORMAT };

  return { pids, transcripts, findSafe, drives: drivesOut, sync, rules, demoVan: { source: "index.html demo.emulate(), seeded", periodSec: 70, init, series } };
});
await browser.close();

// One entry per line keeps diffs readable.
const pretty = d => Array.isArray(d) ? "[\n" + d.map(x => JSON.stringify(x)).join(",\n") + "\n]"
  : "{\n" + Object.entries(d).map(([k, v]) => JSON.stringify(k) + ": " + (v && typeof v === "object" && !Array.isArray(v) ? pretty(v) : JSON.stringify(v))).join(",\n") + "\n}";
const write = (file, data) => { mkdirSync(dirname(file), { recursive: true }); writeFileSync(file, pretty(data) + "\n"); };
write(resolve(OBD, "pids.json"), out.pids);
write(resolve(OBD, "transcripts.json"), out.transcripts);
write(resolve(OBD, "find_safe.json"), out.findSafe);
write(DEMO, out.demoVan);
write(resolve(DRIVES, "drives.json"), out.drives);
write(resolve(SYNC, "sync.json"), out.sync);
write(resolve(DRIVES, "rules.json"), out.rules);
console.log(`✓ fixtures: ${out.pids.length} PID decoders, ${out.transcripts.length} transcripts, ${out.findSafe.accept.length} + ${out.findSafe.reject.length} finder examples, ${out.drives.length} drives, demo van with ${Object.keys(out.demoVan.series).length} series`);
