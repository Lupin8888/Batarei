/* Нить — Concept B · Battery Intelligence
   Uses ../shared/metrics.js + ../shared/demo-data.js without modification. */
(function () {
  "use strict";

  const SCENARIOS = [
    { id: "overview", label: "Обзор" },
    { id: "health", label: "Здоровье" },
    { id: "charge", label: "Зарядка" },
    { id: "drain", label: "Разрядка" },
    { id: "temp", label: "Температура" },
    { id: "chargers", label: "Зарядные" },
    { id: "compare", label: "Сравнение" },
    { id: "diagnostics", label: "Диагностика" },
    { id: "alerts", label: "Алерты" },
  ];

  const METRIC_OPTS = [
    { id: "nightDrainRate", label: "Ночной расход, %/ч" },
    { id: "capEst", label: "capEst, мАч" },
    { id: "avgW", label: "Ср. мощность, Вт" },
    { id: "care", label: "Бережность" },
    { id: "tMax", label: "T макс, °C" },
  ];

  const MODE_OPTS = [
    { id: "all", label: "Все режимы" },
    { id: "active", label: "Активная зарядка" },
    { id: "hold", label: "Удержание порога" },
    { id: "wireless", label: "Беспроводная" },
    { id: "wired", label: "Провод" },
  ];

  const state = {
    scenario: "overview",
    ownerId: "all",
    deviceId: "all",
    period: { from: "2026-12-05", to: "2026-12-12" },
    metric: "nightDrainRate",
    chargerType: "all",
    mode: "all",
    comparePeriod: false,
    showCorridor: true,
    showSeries: { night: true, charge: true, alerts: true },
    whatIfHold: 85,
    selectedEventId: null,
    charts: {},
  };

  const $ = (sel, root = document) => root.querySelector(sel);
  const $$ = (sel, root = document) => [...root.querySelectorAll(sel)];

  function ready(fn) {
    if (window.BatteryDemoData && window.BatteryMetrics && window.echarts) fn();
    else setTimeout(() => ready(fn), 20);
  }

  function data() {
    return window.BatteryDemoData;
  }
  function M() {
    return window.BatteryMetrics;
  }

  function parseTs(s) {
    return s ? new Date(s).getTime() : null;
  }

  function fmtDay(iso) {
    if (!iso) return "—";
    const d = new Date(iso);
    return d.toLocaleString("ru-RU", { day: "2-digit", month: "short", hour: "2-digit", minute: "2-digit" });
  }

  function fmtNum(v, digits = 1) {
    if (v == null || Number.isNaN(v)) return "н/д";
    return Number(v).toLocaleString("ru-RU", { maximumFractionDigits: digits });
  }

  function inPeriod(iso) {
    const t = parseTs(iso);
    if (t == null) return false;
    const from = parseTs(state.period.from + "T00:00:00+03:00");
    const to = parseTs(state.period.to + "T23:59:59+03:00");
    return t >= from && t <= to;
  }

  function deviceById(id) {
    return data().devices.find((d) => d.id === id);
  }

  function ownerById(id) {
    return data().owners.find((o) => o.id === id);
  }

  function matchesOwnerDevice(ownerId, deviceId) {
    if (state.ownerId !== "all" && ownerId !== state.ownerId) return false;
    if (state.deviceId !== "all" && deviceId !== state.deviceId) return false;
    if (state.ownerId !== "all" && state.deviceId === "all") {
      const dev = deviceById(deviceId);
      if (dev && dev.ownerId !== state.ownerId) return false;
    }
    return true;
  }

  function sessionModeOk(s) {
    const hold = !!(s.hold && String(s.hold).length);
    const active = M().isActiveCharge(s);
    if (state.mode === "hold") return hold;
    if (state.mode === "active") return active;
    if (state.mode === "wireless") return String(s.type).includes("беспровод");
    if (state.mode === "wired") return String(s.type).includes("провод");
    return true;
  }

  function filteredSessions() {
    return data().sessions.filter((s) => {
      if (!matchesOwnerDevice(s.ownerId, s.deviceId)) return false;
      if (!inPeriod(s.start)) return false;
      if (state.chargerType !== "all" && s.type !== state.chargerType) return false;
      if (!sessionModeOk(s)) return false;
      return true;
    });
  }

  function filteredNights() {
    return data().nightDrain.filter((n) => {
      if (!matchesOwnerDevice(deviceById(n.deviceId)?.ownerId, n.deviceId)) return false;
      if (!inPeriod(n.date + "T12:00:00+03:00")) return false;
      if (state.mode === "wireless" || state.mode === "wired" || state.mode === "hold" || state.mode === "active") {
        /* night rows ignore charger mode except charging flag for context */
      }
      return true;
    });
  }

  function filteredAlerts() {
    return data().alerts.filter((a) => {
      if (!matchesOwnerDevice(deviceById(a.deviceId)?.ownerId, a.deviceId)) return false;
      if (!inPeriod(a.ts)) return false;
      return true;
    });
  }

  function filteredTemps() {
    return data().temperatureSeries.filter((t) => {
      if (!matchesOwnerDevice(deviceById(t.deviceId)?.ownerId, t.deviceId)) return false;
      if (!inPeriod(t.ts)) return false;
      return true;
    });
  }

  function filteredHealth() {
    return data().healthSnapshots.filter((h) => matchesOwnerDevice(deviceById(h.deviceId)?.ownerId, h.deviceId));
  }

  function filteredBaselines() {
    return data().baselines.filter((b) => matchesOwnerDevice(deviceById(b.deviceId)?.ownerId, b.deviceId));
  }

  function buildTimelineEvents() {
    const events = [];
    for (const s of filteredSessions()) {
      events.push({
        id: "ev-" + s.id,
        kind: "charge",
        sort: parseTs(s.start),
        title: `Зарядка · ${deviceById(s.deviceId)?.name || s.deviceId}`,
        time: s.start,
        body: `${s.pct0}→${s.pct1}% · ${s.type}` + (s.mah == null ? " · мАч н/д" : ` · ${s.mah} мАч`),
        tags: [
          { text: "измерение", cls: "" },
          s.capEst != null ? { text: `capEst ${s.capEst}`, cls: "estimate" } : null,
          s.hold ? { text: "hold", cls: "" } : null,
          s.gapReason ? { text: "пропуск поля", cls: "gap" } : null,
        ].filter(Boolean),
        ref: s,
      });
    }
    for (const n of filteredNights()) {
      const isGap = n.ratePctPerHour == null;
      events.push({
        id: "ev-" + n.id,
        kind: isGap ? "gap" : "night",
        sort: parseTs(n.date + "T23:00:00+03:00"),
        title: isGap ? `Пропуск ночи · ${deviceById(n.deviceId)?.name}` : `Ночь · ${deviceById(n.deviceId)?.name}`,
        time: n.date + "T23:00:00+03:00",
        body: isGap
          ? n.gapReason || "нет измерения"
          : `${fmtNum(n.ratePctPerHour, 2)} %/ч` + (n.charging ? " · на ЗУ (не в baseline разряда)" : ""),
        tags: [
          isGap ? { text: "пропуск", cls: "gap" } : { text: "расчёт", cls: "" },
          n.charging ? { text: "charging night", cls: "" } : null,
        ].filter(Boolean),
        ref: n,
      });
    }
    for (const a of filteredAlerts()) {
      events.push({
        id: "ev-" + a.id,
        kind: "alert",
        sort: parseTs(a.ts),
        title: a.title,
        time: a.ts,
        body: a.detected,
        tags: [{ text: a.level, cls: "level-" + a.level }, { text: "алерт", cls: "" }],
        ref: a,
      });
    }
    events.sort((a, b) => b.sort - a.sort);
    return events;
  }

  function disposeCharts() {
    Object.values(state.charts).forEach((c) => c && c.dispose && c.dispose());
    state.charts = {};
  }

  function chartTheme() {
    return {
      backgroundColor: "transparent",
      textStyle: { fontFamily: "IBM Plex Sans, sans-serif", color: "#9a9286" },
    };
  }

  function ensureChart(el, key) {
    if (!el) return null;
    if (state.charts[key]) state.charts[key].dispose();
    const c = echarts.init(el, null, { renderer: "canvas" });
    state.charts[key] = c;
    return c;
  }

  function baselineFor(deviceId, metric) {
    return filteredBaselines().find((b) => b.deviceId === deviceId && b.metric === metric);
  }

  function renderScenarios() {
    const nav = $("#scenarios");
    nav.innerHTML = SCENARIOS.map(
      (s) =>
        `<button type="button" class="scenario-chip" data-scenario="${s.id}" aria-pressed="${
          state.scenario === s.id
        }">${s.label}</button>`
    ).join("");
  }

  function renderContext() {
    const owner = state.ownerId === "all" ? "все владельцы" : ownerById(state.ownerId)?.name;
    const device = state.deviceId === "all" ? "все устройства" : deviceById(state.deviceId)?.name;
    const ch = state.chargerType === "all" ? "все ЗУ" : state.chargerType;
    $("#contextSummary").textContent = `${owner} · ${device} · ${state.period.from}–${state.period.to} · ${ch}`;
    $("#provenanceBadge").textContent = data().provenance.kind;
    $("#footMeta").textContent = `${data().provenance.label} · ${data().provenance.generatedAt} · Concept B «Нить»`;
  }

  function renderFilters() {
    const body = $("#filterBody");
    const owners = [{ id: "all", name: "Все владельцы" }, ...data().owners];
    const devices = [
      { id: "all", name: "Все устройства" },
      ...data().devices.filter((d) => state.ownerId === "all" || d.ownerId === state.ownerId),
    ];
    const chargers = [{ id: "all", label: "Все типы ЗУ" }, ...data().chargers];
    body.innerHTML = `
      <div class="field"><label for="fOwner">Владелец</label>
        <select id="fOwner">${owners
          .map((o) => `<option value="${o.id}" ${state.ownerId === o.id ? "selected" : ""}>${o.name}</option>`)
          .join("")}</select></div>
      <div class="field"><label for="fDevice">Устройство</label>
        <select id="fDevice">${devices
          .map((d) => `<option value="${d.id}" ${state.deviceId === d.id ? "selected" : ""}>${d.name}</option>`)
          .join("")}</select></div>
      <div class="field"><label for="fFrom">Период с</label>
        <select id="fFrom">${dateOptions(state.period.from)}</select></div>
      <div class="field"><label for="fTo">Период по</label>
        <select id="fTo">${dateOptions(state.period.to)}</select></div>
      <div class="field"><label for="fMetric">Метрика</label>
        <select id="fMetric">${METRIC_OPTS.map(
          (m) => `<option value="${m.id}" ${state.metric === m.id ? "selected" : ""}>${m.label}</option>`
        ).join("")}</select></div>
      <div class="field"><label for="fCharger">Зарядное устройство</label>
        <select id="fCharger">${chargers
          .map(
            (c) =>
              `<option value="${c.id === "all" ? "all" : c.label}" ${
                (c.id === "all" ? state.chargerType === "all" : state.chargerType === c.label) ? "selected" : ""
              }>${c.label}</option>`
          )
          .join("")}</select></div>
      <div class="field"><label for="fMode">Режим эксплуатации</label>
        <select id="fMode">${MODE_OPTS.map(
          (m) => `<option value="${m.id}" ${state.mode === m.id ? "selected" : ""}>${m.label}</option>`
        ).join("")}</select></div>
    `;
  }

  function dateOptions(selected) {
    const days = [];
    for (let i = 5; i <= 12; i++) {
      const v = `2026-12-${String(i).padStart(2, "0")}`;
      days.push(`<option value="${v}" ${selected === v ? "selected" : ""}>${v}</option>`);
    }
    return days.join("");
  }

  function readFiltersFromSheet() {
    state.ownerId = $("#fOwner").value;
    state.deviceId = $("#fDevice").value;
    state.period.from = $("#fFrom").value;
    state.period.to = $("#fTo").value;
    state.metric = $("#fMetric").value;
    state.chargerType = $("#fCharger").value;
    state.mode = $("#fMode").value;
    if (state.deviceId !== "all") {
      const d = deviceById(state.deviceId);
      if (d && state.ownerId !== "all" && d.ownerId !== state.ownerId) state.deviceId = "all";
    }
  }

  function openSheet() {
    renderFilters();
    $("#filterSheet").hidden = false;
    $("#btnFilters").setAttribute("aria-expanded", "true");
  }
  function closeSheet() {
    $("#filterSheet").hidden = true;
    $("#btnFilters").setAttribute("aria-expanded", "false");
  }
  function openDrawer(html) {
    $("#drawerContent").innerHTML = html;
    $("#eventDrawer").hidden = false;
  }
  function closeDrawer() {
    $("#eventDrawer").hidden = true;
    state.selectedEventId = null;
  }

  function kpi(label, value, meta, tag) {
    return `<div class="kpi"><span class="kpi-label">${label}</span>
      <div class="kpi-value">${value}${tag ? `<span class="tag">${tag}</span>` : ""}</div>
      <div class="kpi-meta">${meta || ""}</div></div>`;
  }

  function timelineHTML(events, corridorText) {
    if (!events.length) return `<div class="empty">Нет событий при текущих фильтрах</div>`;
    return `<div class="timeline-wrap"><div class="timeline">
      <div class="corridor-hint">${corridorText}</div>
      ${events
        .map(
          (e) => `<button type="button" class="event" data-kind="${e.kind}" data-event="${e.id}">
        <div class="event-top"><span class="event-title">${e.title}</span><span class="event-time">${fmtDay(
            e.time
          )}</span></div>
        <div class="event-body">${e.body}</div>
        <div class="event-tags">${e.tags.map((t) => `<span class="tag-chip ${t.cls}">${t.text}</span>`).join("")}</div>
      </button>`
        )
        .join("")}
    </div></div>`;
  }

  function corridorText() {
    const b =
      filteredBaselines().find((x) => x.metric === "nightDrainRate") ||
      filteredBaselines().find((x) => x.metric === state.metric);
    if (!b || !state.showCorridor) return "Коридор нормы скрыт · включите в панели графика";
    return `Коридор нормы (${b.metric}): ${fmtNum(b.normalBand.low, 2)}–${fmtNum(b.normalBand.high, 2)} ${
      b.unit
    } · long-term median ${fmtNum(b.longTerm.median, 2)} (n=${b.longTerm.n})`;
  }

  /* —— scenario renderers —— */
  function renderOverview() {
    const sessions = filteredSessions();
    const nights = filteredNights();
    const alerts = filteredAlerts();
    const events = buildTimelineEvents();
    const mahSum = sessions.reduce((a, s) => a + (s.mah || 0), 0);
    const careVals = sessions.map((s) => s.care).filter((v) => v != null);
    const careMed = M().median(careVals);
    const nightRates = nights.filter((n) => n.ratePctPerHour != null && !nCharging(n)).map((n) => n.ratePctPerHour);
    const nightMed = M().median(nightRates);
    const stage = $("#stage");
    stage.innerHTML = `
      <div class="kpi-row">
        ${kpi("События", String(events.length), "зарядки · ночи · алерты", "поток")}
        ${kpi("Энергия", sessions.some((s) => s.mah != null) ? fmtNum(mahSum, 0) + " мАч" : "н/д", "сумма mah сессий", "измерение")}
        ${kpi("Ночной расход", nightMed == null ? "н/д" : fmtNum(nightMed, 2) + " %/ч", "медиана без ночей на ЗУ", "расчёт")}
        ${kpi("Алерты", String(alerts.length), "в выбранном периоде")}
      </div>
      <div class="stage-split">
        <section class="panel">
          <h2 class="panel-title">Хроника</h2>
          <p class="panel-note">Композиционный центр — временная ось. Касание события открывает drill-down.</p>
          ${timelineHTML(events, corridorText())}
        </section>
        <section class="panel">
          <h2 class="panel-title">Нить метрики</h2>
          <p class="panel-note">Baseline-коридор и пропуски как разрывы ряда (null ≠ 0).</p>
          <div class="chart-toolbar">
            <button type="button" class="toggle-btn" id="btnCorridor" aria-pressed="${state.showCorridor}">Коридор</button>
            <button type="button" class="toggle-btn" id="btnCompare" aria-pressed="${state.comparePeriod}">Сравнить период</button>
            <button type="button" class="ghost-btn" id="btnZoomReset">Сброс масштаба</button>
          </div>
          <div class="chart-box tall" id="chartMain"></div>
        </section>
      </div>`;
    bindTimeline();
    drawMetricThread("chartMain", "main");
    $("#btnCorridor")?.addEventListener("click", () => {
      state.showCorridor = !state.showCorridor;
      render();
    });
    $("#btnCompare")?.addEventListener("click", () => {
      state.comparePeriod = !state.comparePeriod;
      render();
    });
    $("#btnZoomReset")?.addEventListener("click", () => {
      state.charts.main?.dispatchAction({ type: "dataZoom", start: 0, end: 100 });
    });
  }

  function nCharging(n) {
    return !!n.charging;
  }

  function metricSeriesPoints() {
    if (state.metric === "nightDrainRate") {
      return filteredNights()
        .map((n) => ({
          t: n.date,
          v: n.charging ? null : n.ratePctPerHour,
          deviceId: n.deviceId,
        }))
        .sort((a, b) => a.t.localeCompare(b.t));
    }
    if (state.metric === "capEst") {
      return filteredSessions()
        .filter((s) => s.capEst != null || true)
        .map((s) => ({ t: s.start.slice(0, 10), v: s.capEst, deviceId: s.deviceId }))
        .sort((a, b) => a.t.localeCompare(b.t));
    }
    if (state.metric === "avgW") {
      return filteredSessions()
        .filter((s) => M().isActiveCharge(s))
        .map((s) => ({ t: s.start.slice(0, 10), v: s.avgW, deviceId: s.deviceId }));
    }
    if (state.metric === "care") {
      return filteredSessions().map((s) => ({ t: s.start.slice(0, 10), v: s.care, deviceId: s.deviceId }));
    }
    if (state.metric === "tMax") {
      return filteredSessions().map((s) => ({ t: s.start.slice(0, 10), v: s.tmax, deviceId: s.deviceId }));
    }
    return [];
  }

  function drawMetricThread(domId, key) {
    const el = document.getElementById(domId);
    const chart = ensureChart(el, key);
    if (!chart) return;
    const pts = metricSeriesPoints();
    const byDev = {};
    for (const p of pts) {
      (byDev[p.deviceId] ||= []).push(p);
    }
    const devices = Object.keys(byDev);
    const colors = ["#b8956a", "#8fa3b8", "#7d9b7a", "#c0756a", "#9a9286"];
    const series = devices.map((id, i) => {
      const rows = byDev[id];
      return {
        name: deviceById(id)?.name || id,
        type: "line",
        showSymbol: true,
        symbolSize: 8,
        connectNulls: false,
        data: rows.map((r) => [r.t, r.v]),
        lineStyle: { width: 2, color: colors[i % colors.length] },
        itemStyle: { color: colors[i % colors.length] },
      };
    });

    let markArea = undefined;
    const focusDev = state.deviceId !== "all" ? state.deviceId : devices[0];
    const metricKey = state.metric === "capEst" ? "capEstMedian" : state.metric === "nightDrainRate" ? "nightDrainRate" : null;
    const b = metricKey && focusDev ? baselineFor(focusDev, metricKey) : null;
    if (state.showCorridor && b) {
      markArea = {
        itemStyle: { color: "rgba(184,149,106,0.10)" },
        data: [[{ yAxis: b.normalBand.low }, { yAxis: b.normalBand.high }]],
      };
      series.push({
        name: "baseline",
        type: "line",
        markArea,
        data: [],
        lineStyle: { opacity: 0 },
        tooltip: { show: false },
      });
    }

    if (state.comparePeriod) {
      const mid = "2026-12-09";
      series.forEach((s) => {
        if (!s.data || !s.data.length) return;
        const early = s.data.filter((d) => d[0] < mid);
        const late = s.data.filter((d) => d[0] >= mid);
        s.data = late;
        series.push({
          ...s,
          name: (s.name || "") + " · ранее",
          lineStyle: { ...(s.lineStyle || {}), type: "dashed", opacity: 0.65 },
          data: early,
        });
      });
    }

    chart.setOption({
      ...chartTheme(),
      legend: { top: 0, textStyle: { color: "#9a9286" }, type: "scroll" },
      grid: { left: 48, right: 28, top: 40, bottom: 72, containLabel: true },
      tooltip: {
        trigger: "axis",
        valueFormatter: (v) => (v == null ? "пропуск" : fmtNum(v, 2)),
      },
      dataZoom: [
        { type: "inside", xAxisIndex: 0 },
        { type: "slider", height: 18, bottom: 8, borderColor: "#12171c", fillerColor: "rgba(184,149,106,0.2)" },
      ],
      xAxis: {
        type: "category",
        boundaryGap: false,
        axisLine: { lineStyle: { color: "#3a3530" } },
        axisLabel: { hideOverlap: true, fontSize: 10 },
      },
      yAxis: {
        type: "value",
        splitLine: { lineStyle: { color: "rgba(232,224,210,0.06)" } },
        scale: true,
      },
      series,
    });
    chart.off("legendselectchanged");
    chart.on("legendselectchanged", () => {});
  }

  function renderHealth() {
    const health = filteredHealth();
    const stage = $("#stage");
    stage.innerHTML = `
      <section class="panel">
        <h2 class="panel-title">Здоровье как оценка</h2>
        <p class="panel-note">SOH — derived (не поле приложения). capEst только при Δ% ≥ 30. Бережность ≠ SOH.</p>
        <div class="kpi-row">
          ${health
            .map((h) => {
              const d = deviceById(h.deviceId);
              const soh = h.sohPct == null ? "н/д" : fmtNum(h.sohPct, 1) + "%";
              return kpi(d?.name || h.deviceId, soh, `median capEst ${fmtNum(h.capEstMedian, 0)} · n=${h.sampleSize} · ${h.confidence}`, "оценка");
            })
            .join("")}
        </div>
      </section>
      <div class="stage-split">
        <section class="panel">
          <h2 class="panel-title">События ёмкости</h2>
          ${timelineHTML(
            buildTimelineEvents().filter((e) => (e.kind === "charge" && e.ref.capEst != null) || e.kind === "alert"),
            "Qualifying sessions с capEst; остальное — пропуски оценки"
          )}
        </section>
        <section class="panel">
          <h2 class="panel-title">Тренд capEst</h2>
          <div class="chart-box tall" id="chartHealth"></div>
        </section>
      </div>`;
    const prev = state.metric;
    state.metric = "capEst";
    bindTimeline();
    drawMetricThread("chartHealth", "health");
    state.metric = prev;
  }

  function renderCharge() {
    const sessions = filteredSessions();
    const stage = $("#stage");
    stage.innerHTML = `
      <div class="kpi-row">
        ${kpi("Сессии", String(sessions.length), "после фильтров режима/ЗУ")}
        ${kpi(
          "Активные",
          String(sessions.filter((s) => M().isActiveCharge(s)).length),
          "hold исключается из «активных»"
        )}
        ${kpi(
          "Ср. пик Вт",
          fmtNum(M().median(sessions.filter((s) => M().isActiveCharge(s)).map((s) => s.peakW)), 1),
          "медиана активных",
          "расчёт"
        )}
        ${kpi(
          "Бережность",
          fmtNum(M().median(sessions.map((s) => s.care)), 0),
          "алгоритм, не здоровье АКБ",
          "расчёт"
        )}
      </div>
      <div class="stage-split">
        <section class="panel">
          <h2 class="panel-title">Лента зарядок</h2>
          ${timelineHTML(
            buildTimelineEvents().filter((e) => e.kind === "charge"),
            "Drill-down: мощность, температура, калибровка, capEst"
          )}
        </section>
        <section class="panel">
          <h2 class="panel-title">Мощность / бережность</h2>
          <div class="chart-toolbar">
            <button type="button" class="toggle-btn" data-metric-switch="avgW" aria-pressed="${
              state.metric === "avgW"
            }">Вт</button>
            <button type="button" class="toggle-btn" data-metric-switch="care" aria-pressed="${
              state.metric === "care"
            }">Care</button>
          </div>
          <div class="chart-box tall" id="chartCharge"></div>
          <section class="panel whatif-box" style="margin-top:12px;padding:12px">
            <h2 class="panel-title">Что, если?</h2>
            <p class="panel-note">Прогнозный слой: доля сессий с удержанием порога ≥ выбранного %. Не факт и не срок службы.</p>
            <div class="field">
              <label for="whatIfHold">Порог удержания: <strong id="whatIfVal">${state.whatIfHold}%</strong></label>
              <input type="range" id="whatIfHold" min="80" max="100" step="5" value="${state.whatIfHold}" />
            </div>
            <div id="whatIfResult" class="kpi-meta"></div>
          </section>
        </section>
      </div>`;
    if (state.metric !== "avgW" && state.metric !== "care") state.metric = "avgW";
    bindTimeline();
    drawMetricThread("chartCharge", "charge");
    $$("[data-metric-switch]").forEach((btn) =>
      btn.addEventListener("click", () => {
        state.metric = btn.getAttribute("data-metric-switch");
        render();
      })
    );
    const updateWhatIf = () => {
      state.whatIfHold = Number($("#whatIfHold").value);
      $("#whatIfVal").textContent = state.whatIfHold + "%";
      const all = filteredSessions();
      const withHold = all.filter((s) => {
        if (!s.hold) return false;
        const m = String(s.hold).match(/(\d+)%/);
        return m && Number(m[1]) >= state.whatIfHold;
      });
      const share = all.length ? Math.round((withHold.length / all.length) * 100) : 0;
      $("#whatIfResult").innerHTML = `При пороге ≥ ${state.whatIfHold}%: <strong>${withHold.length}</strong> из ${all.length} сессий (${share}%). <span class="tag-chip estimate">прогноз/сценарий</span> Допущение: hold-строка отражает целевой порог устройства.`;
    };
    $("#whatIfHold")?.addEventListener("input", updateWhatIf);
    updateWhatIf();
  }

  function renderDrain() {
    const nights = filteredNights();
    const stage = $("#stage");
    state.metric = "nightDrainRate";
    stage.innerHTML = `
      <div class="kpi-row">
        ${kpi("Ночей", String(nights.length), "включая пропуски")}
        ${kpi(
          "Пропуски",
          String(nights.filter((n) => n.ratePctPerHour == null).length),
          "null, не ноль",
          "пропуск"
        )}
        ${kpi(
          "Медиана %/ч",
          fmtNum(
            M().median(nights.filter((n) => n.ratePctPerHour != null && !n.charging).map((n) => n.ratePctPerHour)),
            2
          ),
          "без ночей на ЗУ",
          "расчёт"
        )}
        ${kpi(
          "На ЗУ ночью",
          String(nights.filter((n) => n.charging).length),
          "исключены из baseline разряда"
        )}
      </div>
      <div class="stage-split">
        <section class="panel">
          <h2 class="panel-title">Ночная лента</h2>
          ${timelineHTML(
            buildTimelineEvents().filter((e) => e.kind === "night" || e.kind === "gap"),
            corridorText()
          )}
        </section>
        <section class="panel">
          <h2 class="panel-title">Расход и коридор</h2>
          <div class="chart-toolbar">
            <button type="button" class="toggle-btn" id="btnCorridor2" aria-pressed="${state.showCorridor}">Коридор нормы</button>
          </div>
          <div class="chart-box tall" id="chartDrain"></div>
        </section>
      </div>`;
    bindTimeline();
    drawMetricThread("chartDrain", "drain");
    $("#btnCorridor2")?.addEventListener("click", () => {
      state.showCorridor = !state.showCorridor;
      render();
    });
  }

  function renderTemp() {
    const temps = filteredTemps();
    const sessions = filteredSessions();
    const stage = $("#stage");
    stage.innerHTML = `
      <div class="kpi-row">
        ${kpi(
          "T макс сессий",
          fmtNum(Math.max(...sessions.map((s) => s.tmax).filter((v) => v != null)), 1) + "°",
          "измерение в сессии",
          "измерение"
        )}
        ${kpi("Точек ряда", String(temps.length), "в т.ч. gaps")}
        ${kpi(
          "Пропуски T",
          String(temps.filter((t) => t.tC == null).length),
          "датчик/журнал"
        )}
        ${kpi("Пороги UI", "38 / 41°", "Palette + Critical", "ui")}
      </div>
      <div class="stage-split">
        <section class="panel">
          <h2 class="panel-title">Температурные события</h2>
          ${timelineHTML(
            [
              ...temps.map((t) => ({
                id: "ev-temp-" + t.ts + t.deviceId,
                kind: t.tC == null ? "gap" : t.tC >= 38 ? "alert" : "night",
                sort: parseTs(t.ts),
                title: `${deviceById(t.deviceId)?.name} · ${t.state}`,
                time: t.ts,
                body: t.tC == null ? t.gapReason || "нет температуры" : `${fmtNum(t.tC, 1)} °C`,
                tags: [
                  t.tC == null ? { text: "пропуск", cls: "gap" } : { text: "измерение", cls: "" },
                  t.tC != null && t.tC >= 41 ? { text: "critical", cls: "level-critical" } : null,
                  t.tC != null && t.tC >= 38 && t.tC < 41 ? { text: "warm", cls: "level-warning" } : null,
                ].filter(Boolean),
                ref: t,
              })),
              ...buildTimelineEvents().filter((e) => e.kind === "alert" && /темп|жар|холод|Нагрев/i.test(e.title)),
            ].sort((a, b) => b.sort - a.sort),
            "Красный ≥41° · жёлтый ≥38° · пропуски пунктиром"
          )}
        </section>
        <section class="panel">
          <h2 class="panel-title">Ряд температуры</h2>
          <div class="chart-box tall" id="chartTemp"></div>
        </section>
      </div>`;
    bindTimeline();
    const el = $("#chartTemp");
    const chart = ensureChart(el, "temp");
    const byDev = {};
    for (const t of temps) {
      (byDev[t.deviceId] ||= []).push([t.ts.slice(0, 16).replace("T", " "), t.tC]);
    }
    chart.setOption({
      ...chartTheme(),
      legend: { top: 0, textStyle: { color: "#9a9286" } },
      grid: { left: 44, right: 12, top: 36, bottom: 40 },
      tooltip: { trigger: "axis", valueFormatter: (v) => (v == null ? "пропуск" : fmtNum(v, 1) + "°") },
      dataZoom: [{ type: "inside" }, { type: "slider", height: 16, bottom: 6 }],
      xAxis: { type: "category" },
      yAxis: {
        type: "value",
        min: 15,
        max: 45,
        splitLine: { lineStyle: { color: "rgba(232,224,210,0.06)" } },
      },
      series: Object.keys(byDev).map((id) => ({
        name: deviceById(id)?.name || id,
        type: "line",
        connectNulls: false,
        data: byDev[id],
        markLine: {
          symbol: "none",
          data: [
            { yAxis: 38, lineStyle: { color: "#c4a35a" }, label: { formatter: "38°" } },
            { yAxis: 41, lineStyle: { color: "#c0756a" }, label: { formatter: "41°" } },
          ],
        },
      })),
    });
  }

  function renderChargers() {
    const sessions = filteredSessions().filter((s) => M().isActiveCharge(s));
    const byType = {};
    for (const s of sessions) {
      (byType[s.type] ||= []).push(s);
    }
    const stage = $("#stage");
    stage.innerHTML = `
      <section class="panel">
        <h2 class="panel-title">Зарядные устройства</h2>
        <p class="panel-note">Сравнение только активных зарядок; hold не смешивается с мощностью.</p>
        <div class="kpi-row">
          ${Object.keys(byType)
            .map((t) => {
              const arr = byType[t];
              return kpi(t, String(arr.length), `мед. пик ${fmtNum(M().median(arr.map((s) => s.peakW)), 1)} Вт · Tmax ${fmtNum(M().median(arr.map((s) => s.tmax)), 1)}°`);
            })
            .join("")}
        </div>
        <div class="chart-box tall" id="chartChargers" style="margin-top:12px"></div>
      </section>
      <section class="panel">
        <h2 class="panel-title">События по типу ЗУ</h2>
        ${timelineHTML(
          buildTimelineEvents().filter((e) => e.kind === "charge"),
          "Фильтр типа ЗУ в панели фильтров"
        )}
      </section>`;
    bindTimeline();
    const chart = ensureChart($("#chartChargers"), "chargers");
    const types = Object.keys(byType);
    chart.setOption({
      ...chartTheme(),
      tooltip: { trigger: "axis" },
      legend: { data: ["мед. avgW", "мед. peakW", "мед. care"], textStyle: { color: "#9a9286" } },
      grid: { left: 44, right: 12, top: 40, bottom: 48 },
      xAxis: { type: "category", data: types, axisLabel: { interval: 0, rotate: types.length > 2 ? 20 : 0 } },
      yAxis: { type: "value", splitLine: { lineStyle: { color: "rgba(232,224,210,0.06)" } } },
      series: [
        {
          name: "мед. avgW",
          type: "bar",
          data: types.map((t) => M().median(byType[t].map((s) => s.avgW))),
          itemStyle: { color: "#8fa3b8" },
        },
        {
          name: "мед. peakW",
          type: "bar",
          data: types.map((t) => M().median(byType[t].map((s) => s.peakW))),
          itemStyle: { color: "#b8956a" },
        },
        {
          name: "мед. care",
          type: "line",
          yAxisIndex: 0,
          data: types.map((t) => M().median(byType[t].map((s) => s.care))),
          itemStyle: { color: "#7d9b7a" },
        },
      ],
    });
  }

  function renderCompare() {
    state.comparePeriod = true;
    const stage = $("#stage");
    stage.innerHTML = `
      <section class="panel">
        <h2 class="panel-title">Сравнение периодов</h2>
        <p class="panel-note">Пунктир — ранняя половина окна (&lt; 09.12), сплошная — поздняя. Одинаковые фильтры.</p>
        <div class="chart-toolbar">
          <button type="button" class="toggle-btn" data-metric-switch="nightDrainRate" aria-pressed="${
            state.metric === "nightDrainRate"
          }">Ночь</button>
          <button type="button" class="toggle-btn" data-metric-switch="capEst" aria-pressed="${
            state.metric === "capEst"
          }">capEst</button>
          <button type="button" class="toggle-btn" data-metric-switch="avgW" aria-pressed="${
            state.metric === "avgW"
          }">Вт</button>
        </div>
        <div class="chart-box tall" id="chartCompare"></div>
      </section>
      <div class="compare-grid">
        <section class="panel">
          <h2 class="panel-title">Ранний поток</h2>
          ${timelineHTML(
            buildTimelineEvents().filter((e) => e.time && e.time < "2026-12-09"),
            "До 09.12"
          )}
        </section>
        <section class="panel">
          <h2 class="panel-title">Поздний поток</h2>
          ${timelineHTML(
            buildTimelineEvents().filter((e) => e.time && e.time >= "2026-12-09"),
            "С 09.12"
          )}
        </section>
      </div>`;
    bindTimeline();
    drawMetricThread("chartCompare", "compare");
    $$("[data-metric-switch]").forEach((btn) =>
      btn.addEventListener("click", () => {
        state.metric = btn.getAttribute("data-metric-switch");
        render();
      })
    );
  }

  function renderDiagnostics() {
    const sessions = filteredSessions();
    const stage = $("#stage");
    stage.innerHTML = `
      <div class="kpi-row">
        ${kpi(
          "Без mah",
          String(sessions.filter((s) => s.mah == null).length),
          "пропуск счётчика"
        )}
        ${kpi(
          "Без T",
          String(sessions.filter((s) => s.tmin == null || s.tmax == null).length),
          "пропуск температуры"
        )}
        ${kpi(
          "Cal drift",
          String(sessions.filter((s) => /сбилась|откл/i.test(s.cal || "")).length),
          "по тексту калибровки"
        )}
        ${kpi(
          "Версии",
          [...new Set(sessions.map((s) => s.ver))].join(", ") || "—",
          "качество ряда"
        )}
      </div>
      <div class="stage-split">
        <section class="panel">
          <h2 class="panel-title">Диагностическая лента</h2>
          ${timelineHTML(
            buildTimelineEvents().filter(
              (e) =>
                e.kind === "gap" ||
                e.kind === "alert" ||
                (e.kind === "charge" && (e.ref.mah == null || /сбилась|откл/i.test(e.ref.cal || "") || e.ref.gapReason))
            ),
            "Только аномалии качества данных и алерты"
          )}
        </section>
        <section class="panel">
          <h2 class="panel-title">Живые индикаторы</h2>
          <div class="kpi-row">
            ${data()
              .liveGauges.filter((g) => matchesOwnerDevice(deviceById(g.deviceId)?.ownerId, g.deviceId))
              .map((g) => {
                const d = deviceById(g.deviceId);
                return kpi(
                  d?.name || g.deviceId,
                  g.pct + "%",
                  `T ${g.tempC == null ? "н/д" : fmtNum(g.tempC, 1) + "°"} · ${g.charging ? "заряжается" : "простой"}`,
                  g.tempC == null ? "пропуск" : "измерение"
                );
              })
              .join("")}
          </div>
          <p class="panel-note" style="margin-top:12px">Качество устройств: ${filteredHealth()
            .map((h) => `${deviceById(h.deviceId)?.name}: ${h.sohNote}`)
            .join(" · ")}</p>
        </section>
      </div>`;
    bindTimeline();
  }

  function renderAlerts() {
    const alerts = filteredAlerts();
    const stage = $("#stage");
    stage.innerHTML = `
      <div class="kpi-row">
        ${kpi("Всего", String(alerts.length), "в фильтрах")}
        ${kpi("Critical", String(alerts.filter((a) => a.level === "critical").length), "без baseline для temp")}
        ${kpi("Warning", String(alerts.filter((a) => a.level === "warning").length), "")}
        ${kpi("Observation/Info", String(alerts.filter((a) => a.level === "observation" || a.level === "info").length), "")}
      </div>
      <section class="panel">
        <h2 class="panel-title">Лента алертов</h2>
        <p class="panel-note">Каждый алерт объясняет сравнение, отклонение, выборку и действие — drill-down.</p>
        ${timelineHTML(
          buildTimelineEvents().filter((e) => e.kind === "alert"),
          "Критическая температура не зависит от baseline"
        )}
      </section>`;
    bindTimeline();
  }

  function bindTimeline() {
    $$(".event").forEach((btn) =>
      btn.addEventListener("click", () => {
        const id = btn.getAttribute("data-event");
        const ev = buildTimelineEvents()
          .concat(
            // temp synthetic events re-query
            []
          )
          .find((e) => e.id === id);
        // rebuild including temp events if needed
        let found = null;
        const all = [];
        // search in DOM-built set by re-running scenario-agnostic builders
        for (const e of buildTimelineEvents()) if (e.id === id) found = e;
        if (!found) {
          for (const t of filteredTemps()) {
            const eid = "ev-temp-" + t.ts + t.deviceId;
            if (eid === id) {
              found = {
                id: eid,
                kind: t.tC == null ? "gap" : "night",
                title: `${deviceById(t.deviceId)?.name} · ${t.state}`,
                time: t.ts,
                body: t.tC == null ? t.gapReason : `${t.tC} °C`,
                ref: t,
              };
            }
          }
        }
        if (!found) return;
        state.selectedEventId = id;
        openDrawer(eventDetailHTML(found));
      })
    );
  }

  function eventDetailHTML(ev) {
    const r = ev.ref || {};
    if (ev.kind === "charge" || r.pct0 != null) {
      const capCheck = M().computeCapEst(r.mah, r.pct0, r.pct1);
      return `
        <h3>${ev.title}</h3>
        <div class="drawer-meta">${fmtDay(ev.time)} · ${r.ver || ""} · provenance: demo</div>
        <div class="detail-grid">
          <div class="detail-item"><span>% </span><strong>${r.pct0}→${r.pct1}</strong></div>
          <div class="detail-item"><span>мАч</span><strong>${r.mah == null ? "н/д" : r.mah}</strong></div>
          <div class="detail-item"><span>Тип ЗУ</span><strong>${r.type}</strong></div>
          <div class="detail-item"><span>Вт ср/пик</span><strong>${fmtNum(r.avgW, 1)} / ${fmtNum(r.peakW, 1)}</strong></div>
          <div class="detail-item"><span>T°</span><strong>${r.tmin == null ? "н/д" : fmtNum(r.tmin, 1)}–${
        r.tmax == null ? "н/д" : fmtNum(r.tmax, 1)
      }</strong></div>
          <div class="detail-item"><span>Бережность</span><strong>${r.care}</strong></div>
          <div class="detail-item"><span>capEst</span><strong>${
            r.capEst == null ? "н/д" : r.capEst
          }</strong></div>
          <div class="detail-item"><span>Проверка формулы</span><strong>${
            capCheck == null ? "н/д" : capCheck
          }</strong></div>
        </div>
        <p class="panel-note" style="margin-top:12px">Hold: ${r.hold || "—"}<br/>Cal: ${r.cal || "—"}<br/>${
        r.gapReason ? "Gap: " + r.gapReason : ""
      }</p>
        <div class="chart-box" id="chartDrill"></div>`;
    }
    if (r.ratePctPerHour != null || r.gapReason) {
      const b = baselineFor(r.deviceId, "nightDrainRate");
      return `
        <h3>${ev.title}</h3>
        <div class="drawer-meta">${r.date || fmtDay(ev.time)}</div>
        <div class="detail-grid">
          <div class="detail-item"><span>Расход</span><strong>${
            r.ratePctPerHour == null ? "пропуск" : fmtNum(r.ratePctPerHour, 2) + " %/ч"
          }</strong></div>
          <div class="detail-item"><span>Окно</span><strong>${r.hours == null ? "н/д" : r.hours + " ч"}</strong></div>
          <div class="detail-item"><span>% вечером</span><strong>${r.startPct == null ? "н/д" : r.startPct}</strong></div>
          <div class="detail-item"><span>% утром</span><strong>${r.endPct == null ? "н/д" : r.endPct}</strong></div>
        </div>
        <p class="panel-note" style="margin-top:12px">${
          b
            ? `Baseline long-term ${fmtNum(b.longTerm.median, 2)} (полоса ${fmtNum(b.normalBand.low, 2)}–${fmtNum(
                b.normalBand.high,
                2
              )})`
            : "Baseline недоступен для устройства"
        }${r.gapReason ? "<br/>Причина пропуска: " + r.gapReason : ""}</p>`;
    }
    if (r.level) {
      return `
        <h3>${r.title}</h3>
        <div class="drawer-meta">${fmtDay(r.ts)} · ${r.level}</div>
        <div class="detail-grid">
          <div class="detail-item"><span>Обнаружено</span><strong>${r.detected}</strong></div>
          <div class="detail-item"><span>Сравнение</span><strong>${r.comparedTo}</strong></div>
          <div class="detail-item"><span>Отклонение</span><strong>${r.deviation}</strong></div>
          <div class="detail-item"><span>Выборка</span><strong>n=${r.sampleSize} · ${r.confidence}</strong></div>
        </div>
        <p class="panel-note" style="margin-top:12px">Длительность: ${r.duration}<br/>Действия:<br/>${(
          r.actions || []
        )
          .map((a) => "• " + a)
          .join("<br/>")}</p>`;
    }
    return `<h3>${ev.title}</h3><p class="panel-note">${ev.body}</p>`;
  }

  function afterDrawerCharts() {
    const drill = $("#chartDrill");
    if (!drill || !state.selectedEventId) return;
    const ev = buildTimelineEvents().find((e) => e.id === state.selectedEventId);
    if (!ev || !ev.ref || ev.ref.pct0 == null) return;
    const s = ev.ref;
    const chart = ensureChart(drill, "drill");
    chart.setOption({
      ...chartTheme(),
      grid: { left: 36, right: 10, top: 16, bottom: 28 },
      xAxis: { type: "category", data: ["старт", "конец"] },
      yAxis: { type: "value", min: 0, max: 100 },
      series: [
        {
          type: "bar",
          data: [s.pct0, s.pct1],
          itemStyle: { color: "#8fa3b8" },
          name: "%",
        },
      ],
      tooltip: { trigger: "item" },
    });
  }

  // Patch openDrawer to draw drill chart
  const _openDrawer = openDrawer;
  openDrawer = function (html) {
    _openDrawer(html);
    requestAnimationFrame(afterDrawerCharts);
  };

  function render() {
    disposeCharts();
    renderScenarios();
    renderContext();
    const map = {
      overview: renderOverview,
      health: renderHealth,
      charge: renderCharge,
      drain: renderDrain,
      temp: renderTemp,
      chargers: renderChargers,
      compare: renderCompare,
      diagnostics: renderDiagnostics,
      alerts: renderAlerts,
    };
    (map[state.scenario] || renderOverview)();
    // scroll active scenario into view
    const active = $(`.scenario-chip[data-scenario="${state.scenario}"]`);
    active?.scrollIntoView({ inline: "center", block: "nearest", behavior: "smooth" });
  }

  function bindGlobal() {
    $("#scenarios").addEventListener("click", (e) => {
      const btn = e.target.closest("[data-scenario]");
      if (!btn) return;
      state.scenario = btn.getAttribute("data-scenario");
      if (state.scenario !== "compare") state.comparePeriod = false;
      render();
    });
    $("#btnFilters").addEventListener("click", openSheet);
    $("#filterSheet").addEventListener("click", (e) => {
      if (e.target.hasAttribute("data-close-sheet")) {
        readFiltersFromSheet();
        closeSheet();
        render();
      }
    });
    $("#btnResetFilters").addEventListener("click", () => {
      Object.assign(state, {
        ownerId: "all",
        deviceId: "all",
        period: { ...data().filterDefaults.period },
        metric: "nightDrainRate",
        chargerType: "all",
        mode: "all",
      });
      renderFilters();
    });
    $("#filterBody").addEventListener("change", (e) => {
      if (e.target.id === "fOwner") {
        state.ownerId = e.target.value;
        state.deviceId = "all";
        renderFilters();
      }
    });
    $("#eventDrawer").addEventListener("click", (e) => {
      if (e.target.hasAttribute("data-close-drawer")) closeDrawer();
    });
    window.addEventListener("resize", () => {
      Object.values(state.charts).forEach((c) => c && c.resize && c.resize());
    });
  }

  ready(() => {
    if (!data()?.sessions || !M()?.computeCapEst) {
      document.body.innerHTML = "<p style='padding:24px;color:#eee'>Не загружены shared-модули.</p>";
      return;
    }
    bindGlobal();
    render();
  });
})();
