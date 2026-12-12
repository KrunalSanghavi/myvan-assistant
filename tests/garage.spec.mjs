import { test, expect, tab, readStorage } from "./fixtures.mjs";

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
  await tab(page, "More");
  await expect(page.getByText("On the van phone, cloud sync is in MyVan's Settings.")).toBeVisible();
  await expect(page.locator("#syncOut")).toBeHidden();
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
