/**
 * Playwright smoke for Battery Hub: viewports, non-empty charts, no H-overflow, filters.
 * Usage: node tests/playwright-hub.mjs  (expects server on BASE_URL)
 */
import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { join, extname } from "node:path";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright";

const __dirname = fileURLToPath(new URL(".", import.meta.url));
const ROOT = join(__dirname, "..");
const PORT = Number(process.env.HUB_PORT || 8765);
const BASE = process.env.BASE_URL || `http://127.0.0.1:${PORT}`;

const MIME = {
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".svg": "image/svg+xml",
  ".woff2": "font/woff2",
  ".map": "application/json",
};

async function startStatic() {
  const server = createServer(async (req, res) => {
    try {
      let path = decodeURIComponent((req.url || "/").split("?")[0]);
      if (path === "/") path = "/index.html";
      const file = join(ROOT, path.replace(/^\//, ""));
      if (!file.startsWith(ROOT)) {
        res.writeHead(403); res.end("forbidden"); return;
      }
      const data = await readFile(file);
      res.writeHead(200, { "Content-Type": MIME[extname(file)] || "application/octet-stream" });
      res.end(data);
    } catch {
      res.writeHead(404); res.end("not found");
    }
  });
  await new Promise((resolve) => server.listen(PORT, "127.0.0.1", resolve));
  return server;
}

const VIEWPORTS = [
  { name: "fold-280", width: 280, height: 653 },
  { name: "phone-360", width: 360, height: 800 },
  { name: "tablet-768", width: 768, height: 1024 },
  { name: "desktop-1280", width: 1280, height: 800 },
];

const SCREEN_DIR = process.env.SCREEN_DIR || join(ROOT, "../../../..", "cursor/stores/bc-48af6d4e-4eb8-4845-a02f-18dd0ea1bc7e/media/battery-hub");

async function main() {
  let server = null;
  if (!process.env.BASE_URL) server = await startStatic();

  const browser = await chromium.launch({ headless: true });
  const errors = [];
  const report = [];

  for (const vp of VIEWPORTS) {
    const page = await browser.newPage({ viewport: { width: vp.width, height: vp.height } });
    const pageErrors = [];
    page.on("pageerror", (e) => pageErrors.push(String(e)));
    page.on("console", (msg) => {
      if (msg.type() === "error") pageErrors.push(msg.text());
    });

    await page.goto(BASE + "/", { waitUntil: "networkidle" });
    await page.waitForTimeout(600);

    const overflow = await page.evaluate(() => {
      const doc = document.documentElement;
      const dock = document.getElementById("dock");
      return {
        page: doc.scrollWidth > doc.clientWidth + 1,
        dock: dock ? dock.scrollWidth > dock.clientWidth + 1 : false,
        scrollWidth: doc.scrollWidth,
        clientWidth: doc.clientWidth,
      };
    });

    const canvases = await page.locator("canvas").count();
    const emptyCharts = await page.evaluate(() => {
      const boxes = [...document.querySelectorAll(".chart-box, .spark, .ring")];
      return boxes.filter((b) => {
        const c = b.querySelector("canvas");
        return !c || c.width < 2 || c.height < 2;
      }).length;
    });

    const chip = await page.locator(".context-chip").first().textContent();
    const hasTrend = (await page.locator(".trend").count()) > 0;

    // temp filters via Ещё sheet
    await page.locator(".dock-btn", { hasText: "Ещё" }).click();
    await page.locator(".sheet .fleet-item", { hasText: "Температура" }).click();
    await page.waitForTimeout(400);
    for (const h of ["1ч", "6ч", "12ч", "24ч"]) {
      await page.locator(".seg button", { hasText: h }).click();
      await page.waitForTimeout(250);
    }
    const tempCanvas = await page.locator("#tempChart canvas").count();

    // device switch via filters
    await page.locator("#btnFilters").click();
    await page.waitForTimeout(200);
    await page.selectOption("#fOwner", "owner_b");
    await page.waitForTimeout(150);
    await page.locator(".sheet-foot .primary-btn").click();
    await page.waitForTimeout(400);
    const chipAfter = await page.locator(".context-chip").first().textContent();

    const shotPath = join(
      process.env.ARTIFACT_DIR || "/opt/cursor/artifacts",
      `battery-hub-${vp.name}.png`
    );
    await page.screenshot({ path: shotPath, fullPage: true });
    try {
      const { mkdir, copyFile } = await import("node:fs/promises");
      await mkdir(SCREEN_DIR, { recursive: true });
      await copyFile(shotPath, join(SCREEN_DIR, `battery-hub-${vp.name}.png`));
    } catch (e) {
      report.push({ vp: vp.name, screenCopy: String(e) });
    }

    const entry = {
      vp: vp.name,
      overflow,
      canvases,
      emptyCharts,
      tempCanvas,
      chip: (chip || "").trim(),
      chipAfter: (chipAfter || "").trim(),
      hasTrend,
      pageErrors,
      shotPath,
    };
    report.push(entry);

    if (overflow.page || overflow.dock) errors.push(`${vp.name}: H-overflow`);
    if (canvases < 1) errors.push(`${vp.name}: no canvas`);
    if (emptyCharts > 0) errors.push(`${vp.name}: empty chart boxes ${emptyCharts}`);
    if (tempCanvas < 1) errors.push(`${vp.name}: temp chart empty`);
    if (!chipAfter.includes("Катя")) errors.push(`${vp.name}: filter owner not applied (${chipAfter})`);
    if (pageErrors.length) errors.push(`${vp.name}: pageerror ${pageErrors.join(" | ")}`);

    await page.close();
  }

  await browser.close();
  if (server) server.close();

  console.log(JSON.stringify({ ok: errors.length === 0, errors, report }, null, 2));
  if (errors.length) process.exit(1);
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
