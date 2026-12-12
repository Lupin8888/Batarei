#!/usr/bin/env python3
"""Build self-contained battery-hub.html (gzip ECharts + inline fonts/CSS/JS)."""
from __future__ import annotations

import base64
import gzip
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "dist" / "battery-hub.html"


def b64(path: Path) -> str:
    return base64.b64encode(path.read_bytes()).decode("ascii")


def css_with_fonts(css: str) -> str:
    fonts = ROOT / "vendor" / "fonts"
    repl = {
        'url("vendor/fonts/IBMPlexSans-Regular-cyr.woff2")': f'url("data:font/woff2;base64,{b64(fonts / "IBMPlexSans-Regular-cyr.woff2")}")',
        'url("vendor/fonts/IBMPlexSans-Regular.woff2")': f'url("data:font/woff2;base64,{b64(fonts / "IBMPlexSans-Regular.woff2")}")',
        'url("vendor/fonts/IBMPlexSans-Medium-cyr.woff2")': f'url("data:font/woff2;base64,{b64(fonts / "IBMPlexSans-Medium-cyr.woff2")}")',
        'url("vendor/fonts/IBMPlexSans-Medium.woff2")': f'url("data:font/woff2;base64,{b64(fonts / "IBMPlexSans-Medium.woff2")}")',
        'url("vendor/fonts/IBMPlexSans-SemiBold-cyr.woff2")': f'url("data:font/woff2;base64,{b64(fonts / "IBMPlexSans-SemiBold-cyr.woff2")}")',
        'url("vendor/fonts/IBMPlexSans-SemiBold.woff2")': f'url("data:font/woff2;base64,{b64(fonts / "IBMPlexSans-SemiBold.woff2")}")',
        'url("vendor/fonts/IBMPlexSans-Bold-cyr.woff2")': f'url("data:font/woff2;base64,{b64(fonts / "IBMPlexSans-Bold-cyr.woff2")}")',
        'url("vendor/fonts/IBMPlexSans-Bold.woff2")': f'url("data:font/woff2;base64,{b64(fonts / "IBMPlexSans-Bold.woff2")}")',
        'url("vendor/fonts/IBMPlexMono-Regular-cyr.woff2")': f'url("data:font/woff2;base64,{b64(fonts / "IBMPlexMono-Regular-cyr.woff2")}")',
        'url("vendor/fonts/IBMPlexMono-Regular.woff2")': f'url("data:font/woff2;base64,{b64(fonts / "IBMPlexMono-Regular.woff2")}")',
        'url("vendor/fonts/IBMPlexMono-Medium-cyr.woff2")': f'url("data:font/woff2;base64,{b64(fonts / "IBMPlexMono-Medium-cyr.woff2")}")',
        'url("vendor/fonts/IBMPlexMono-Medium.woff2")': f'url("data:font/woff2;base64,{b64(fonts / "IBMPlexMono-Medium.woff2")}")',
        'url("vendor/fonts/IBMPlexMono-SemiBold-cyr.woff2")': f'url("data:font/woff2;base64,{b64(fonts / "IBMPlexMono-SemiBold-cyr.woff2")}")',
        'url("vendor/fonts/IBMPlexMono-SemiBold.woff2")': f'url("data:font/woff2;base64,{b64(fonts / "IBMPlexMono-SemiBold.woff2")}")',
    }
    out = css
    for a, b in repl.items():
        out = out.replace(a, b)
    return out


def main() -> None:
    css = css_with_fonts((ROOT / "styles.css").read_text("utf-8"))
    body = """
  <div id="app" class="app">
    <header class="topbar">
      <button type="button" class="icon-btn back-btn" id="btnBack" hidden aria-label="Назад">←</button>
      <div class="brand">
        <span class="brand-mark" aria-hidden="true"></span>
        <div class="brand-text">
          <strong id="topTitle">Battery Hub</strong>
          <span class="brand-sub">точнее · объяснимее · мультиустройство</span>
        </div>
      </div>
      <button type="button" class="icon-btn" id="btnDevices" title="Устройства">Устр.</button>
      <button type="button" class="icon-btn" id="btnFilters" title="Фильтры">
        <span class="filter-dot" id="filterDot" hidden></span>
        Фильтры
      </button>
    </header>
    <div class="provenance" id="provenance" role="note"></div>
    <div class="context-bar" id="contextBar"></div>
    <main class="stage" id="stage"></main>
    <nav class="dock" id="dock" aria-label="Навигация"></nav>
  </div>
  <div class="sheet-backdrop" id="sheetBackdrop" hidden></div>
  <aside class="sheet" id="sheet" role="dialog" aria-modal="true" hidden>
    <div class="sheet-handle"></div>
    <div class="sheet-head">
      <h2 id="sheetTitle">Фильтры</h2>
      <button type="button" class="text-btn" id="btnSheetClose">Закрыть</button>
    </div>
    <div class="sheet-body" id="sheetBody"></div>
    <div class="sheet-foot" id="sheetFoot"></div>
  </aside>
  <div class="toast" id="toast" hidden role="status"></div>
"""
    echarts_gz = gzip.compress((ROOT / "vendor" / "echarts.min.js").read_bytes(), compresslevel=9)
    echarts_b64 = base64.b64encode(echarts_gz).decode("ascii")
    def esc_js(s: str) -> str:
        # Prevent HTML parser from closing <script> on literal </script> in comments/strings.
        return s.replace("</script>", "<\\/script>").replace("</Script>", "<\\/Script>")

    metrics = esc_js((ROOT / "shared" / "metrics.js").read_text("utf-8"))
    demo = esc_js((ROOT / "shared" / "demo-data.js").read_text("utf-8"))
    series = esc_js((ROOT / "hub-series.js").read_text("utf-8"))
    app = esc_js((ROOT / "app.js").read_text("utf-8"))

    html = f"""<!DOCTYPE html>
<html lang="ru">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover" />
  <meta name="color-scheme" content="dark" />
  <title>Battery Hub · Battery Intelligence (offline)</title>
  <meta name="offline" content="self-contained" />
<style>
{css}
</style>
</head>
<body>
{body}
<script>
(async function () {{
  function b64ToU8(b64) {{
    var bin = atob(b64);
    var u8 = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) u8[i] = bin.charCodeAt(i);
    return u8;
  }}
  if (typeof DecompressionStream === "undefined") {{
    document.body.insertAdjacentHTML("afterbegin",
      '<p style="padding:1rem;font:16px sans-serif">Нужен браузер с gzip (Chrome/Edge/Firefox/Safari).</p>');
    return;
  }}
  var bin = b64ToU8("{echarts_b64}");
  var js = await new Response(new Blob([bin]).stream().pipeThrough(new DecompressionStream("gzip"))).text();
  (0, eval)(js);
}})().then(function () {{
{metrics}
{demo}
{series}
{app}
}});
</script>
</body>
</html>
"""
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(html, "utf-8")
    print(f"wrote {OUT} ({OUT.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
