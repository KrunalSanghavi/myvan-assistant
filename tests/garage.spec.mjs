import { test, expect, readStorage } from "./fixtures.mjs";

// #85: inside the Android app the page is the parked-only Garage. A fake app channel (myvanNative) answers
// through the demo emulator, shares the phone's saved data and records what the page sends back.
async function fakeApp(page, { connected = true, drives = [] } = {}) {
  await page.addInitScript(({ connected, drives }) => {
    let buf = "";
    const sent = window.__sent = [];
    const app = {
      onmessage: null,
      reply(m) { setTimeout(() => this.onmessage && this.onmessage({ data: JSON.stringify(m) }), 3); },
      postMessage(text) {
        const m = JSON.parse(text);
        sent.push(m);
        if (m.t === "hello") { this.reply({ t: "data", d: { drives: JSON.stringify(drives) } }); this.reply({ t: "state", connected }); }
        if (m.t === "tx") {
          buf += m.s;
          if (buf.includes("\r")) { const cmd = buf.trim(); buf = ""; this.reply({ t: "rx", s: demo.emulate(cmd) + "\r\r>" }); }
        }
      },
    };
    window.myvanNative = app;
    window.__app = app;
  }, { connected, drives });
}

test("reads the van through the app, and hides what the app does itself", async ({ page }) => {
  await fakeApp(page);
  await page.goto("index.html");
  await expect(page.locator("#connText")).toHaveText("Connected · the van phone", { timeout: 15000 });
  await expect(page.locator("html")).toHaveClass(/native/);
  await expect(page.locator("#driveRow")).toBeHidden();
  await expect(page.locator("#clearBtn")).toBeHidden();
  const cmds = await page.evaluate(() => window.__sent.filter(m => m.t === "tx").map(m => m.s.trim()));
  expect(cmds).toContain("ATZ");
  expect(cmds).toContain("0100");
  await page.evaluate(() => window.__app.reply({ t: "show", v: "more" }));
  await expect(page.locator("#view-more")).toBeVisible();
  for (const id of ["#syncGroup", "#backupPanel", "#installBtn", "#appearGroup", "#logRow", "#speakNavRow"]) await expect(page.locator(id)).toBeHidden();
  await expect(page.locator("#recallForm")).toBeVisible();
});

test("has no bars of its own: the app's title, tabs and back button drive it", async ({ page }) => {
  await fakeApp(page, { connected: false });
  await page.goto("index.html");
  const views = () => page.evaluate(() => window.__sent.filter(m => m.t === "view"));
  const last = async () => (await views()).at(-1);
  // It opens on Health, with the web app's header and tab bar hidden.
  await expect(page.locator("#view-health")).toBeVisible();
  await expect(page.locator("header.top")).toBeHidden();
  await expect(page.locator("nav.tabs")).toBeHidden();
  await expect.poll(last).toMatchObject({ v: "health", tab: "health", back: false });
  // The app's Codes tab.
  await page.evaluate(() => window.__app.reply({ t: "show", v: "codes" }));
  await expect(page.locator("#view-codes")).toBeVisible();
  await expect.poll(last).toMatchObject({ v: "codes", back: false });
  await page.locator("#readBtn").click();
  await expect(page.locator("#codesOut")).toContainText("Start recording on MyVan's Home first");
  // A screen inside Health asks for the app's back button, and the app's back returns to Health.
  await page.evaluate(() => window.__app.reply({ t: "show", v: "health" }));
  await page.locator('#view-health [data-go="history"]').click();
  await expect(page.locator("#view-history")).toBeVisible();
  await expect.poll(last).toMatchObject({ v: "history", title: "Drive history", back: true });
  await page.evaluate(() => window.__app.reply({ t: "back" }));
  await expect(page.locator("#view-health")).toBeVisible();
  await expect.poll(last).toMatchObject({ v: "health", back: false });
  // A panel asks for back too, and back closes it first.
  await page.evaluate(() => window.__app.reply({ t: "show", v: "codes" }));
  await page.locator("#lookupIn").fill("P0171");
  await page.locator("#lookupForm button").click();
  await expect(page.locator(".sheet")).toBeVisible();
  await expect.poll(last).toMatchObject({ v: "codes", back: true });
  await page.evaluate(() => window.__app.reply({ t: "back" }));
  await expect(page.locator(".sheet")).toHaveCount(0);
  await expect(page.locator("#view-codes")).toBeVisible();
  await expect.poll(last).toMatchObject({ v: "codes", back: false });
  // "Connect" sends the owner to the app's Home, where recording starts.
  await page.evaluate(() => window.__app.reply({ t: "show", v: "health" }));
  await page.locator("#m06Btn").click();
  await expect.poll(() => page.evaluate(() => window.__sent.some(m => m.t === "home"))).toBe(true);
  await expect(page.locator("#view-health")).toBeVisible();
});

test("prints and shares the health report through the phone", async ({ page }) => {
  await fakeApp(page, { connected: false });
  await page.goto("index.html");
  await page.locator('#view-health [data-go="report"]').click();
  await expect(page.locator("#repShare")).toHaveText("Share");
  await page.locator("#repPrint").click();
  await page.locator("#repShare").click();
  const sent = await page.evaluate(() => window.__sent.filter(m => m.t === "print" || m.t === "share"));
  expect(sent.map(m => m.t)).toEqual(["print", "share"]);
  expect(sent[1].text).toContain("SUMMARY");
});

test("listens and speaks through the phone, not the WebView", async ({ page }) => {
  await fakeApp(page, { connected: false });
  await page.goto("index.html");
  await page.locator('#view-health [data-go="ask"]').click();
  const mic = page.locator("#askForm .mic");
  await expect(mic).toBeVisible();
  // The app opens the phone's speech-to-text; what it heard is asked, and the answer is said by the app.
  await mic.click();
  await expect.poll(() => page.evaluate(() => window.__sent.some(m => m.t === "listen"))).toBe(true);
  await page.evaluate(() => window.__app.reply({ t: "heard", text: "What maintenance is due?" }));
  await expect(page.locator("#askOut")).not.toBeEmpty();
  await expect.poll(() => page.evaluate(() => (window.__sent.find(m => m.t === "say") || {}).s || "")).not.toBe("");
  // Nothing heard: a plain message, never a Chrome setting.
  await mic.click();
  await page.evaluate(() => window.__app.reply({ t: "heard", error: "unavailable" }));
  await expect(page.locator("#askOut")).toContainText("no speech-to-text");
  await expect(page.locator("#askOut")).not.toContainText("Chrome");
  await page.locator("#askSpeak").check();
  await page.locator("#askSpeak").uncheck();
  expect(await page.evaluate(() => window.__sent.some(m => m.t === "hush"))).toBe(true);
});

test("answers the app's hands-free assistant from the van's data", async ({ page }) => {
  await fakeApp(page, { connected: false });
  await page.goto("index.html");
  const answer = id => page.evaluate(id => (window.__sent.find(m => m.t === "answer" && m.id === id) || null), id);
  await page.evaluate(() => window.__app.reply({ t: "ask", id: 1, q: "What maintenance is due?" }));
  await expect.poll(() => answer(1)).not.toBeNull();
  const a = await answer(1);
  expect(a.from).toBe("van");
  expect(a.text.length).toBeGreaterThan(10);
  expect(a.text).not.toMatch(/\*\*|<[a-z]/);   // plain words to speak, no markdown or HTML
  // No built-in answer and no AI key: the app is told, so it can say how to add one. Nothing is sent anywhere.
  await page.evaluate(() => window.__app.reply({ t: "ask", id: 2, q: "Tell me a story about otters" }));
  await expect.poll(() => answer(2)).toMatchObject({ text: "", from: "none" });
});

test("shares the phone's drives, and passes changes back to the phone", async ({ page }) => {
  const t = Date.now() - 3600e3;
  await fakeApp(page, { connected: false, drives: [{ t, dur: 900, km: 12.5, fuelL: 1.1, maxRpm: 3100, maxEct: 92, avgSpeed: 50, idleSec: 60 }] });
  await page.goto("index.html");
  await expect.poll(async () => ((await readStorage(page)).drives || []).length).toBe(1);
  await page.evaluate(() => store.set("fuelPrice", { v: 3.59, u: "gal" }));
  const sets = await page.evaluate(() => window.__sent.filter(m => m.t === "set"));
  expect(sets.map(m => m.k)).toContain("fuelPrice");
  expect(JSON.parse(sets.find(m => m.k === "fuelPrice").v)).toEqual({ v: 3.59, u: "gal" });
  await page.evaluate(() => store.set("theme", "dark"));
  expect(await page.evaluate(() => window.__sent.filter(m => m.t === "set" && m.k === "theme").length)).toBe(0);
});

test("says when the app isn't connected, and follows it when it connects and drops", async ({ page }) => {
  await fakeApp(page, { connected: false });
  await page.goto("index.html");
  await expect(page.locator("#nativeNote")).toContainText("isn't connected to the adapter");
  await expect(page.getByRole("button", { name: /Bluetooth LE adapter/ })).toHaveCount(0);
  await page.evaluate(() => window.__app.reply({ t: "state", connected: true }));
  await expect(page.locator("#connText")).toHaveText("Connected · the van phone", { timeout: 15000 });
  await page.evaluate(() => window.__app.reply({ t: "state", connected: false }));
  await expect(page.locator("#connText")).toHaveText("Not connected");
  await expect(page.locator("#nativeNote")).toContainText("isn't connected to the adapter");
});

test("in a browser nothing changes", async ({ page }) => {
  await page.goto("index.html");
  await expect(page.locator("html")).not.toHaveClass(/native/);
  await expect(page.getByRole("button", { name: /Bluetooth LE adapter/ })).toBeVisible();
});
