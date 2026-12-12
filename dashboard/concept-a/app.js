/**
 * Кластер — Concept A (приборная панель)
 * Данные и формулы только из ../shared/{demo-data,metrics}.js без правок.
 */
(function () {
  "use strict";

  const D = window.BatteryDemoData;
  const M = window.BatteryMetrics;
  if (!D || !M) {
    document.body.innerHTML = "<p style='padding:24px;color:#c45c5c'>Не загружены shared metrics/demo-data.</p>";
    return;
  }

  const SCENES = [
    { id: "overview", label: "Обзор", ico: "◉" },
    { id: "health", label: "Здоровье", ico: "◎" },
    { id: "charge", label: "Зарядка", ico: "⚡" },
    { id: "drain", label: "Разряд", ico: "↓" },
    { id: "temp", label: "Темп.", ico: "°" },
    { id: "chargers", label: "ЗУ", ico: "⌁" },
    { id: "compare", label: "Сравн.", ico: "⇄" },
    { id: "diag", label: "Диагн.", ico: "⧉" },
    { id: "alerts", label: "Алерты", ico: "!" },
  ];

  const METRIC_OPTS = [
    { id: "session.capEst", label: "capEst" },
    { id: "session.avgW", label: "Ср. Вт" },
    { id: "session.care", label: "Бережность" },
    { id: "metric.nightDrainRate", label: "Ночь %/ч" },
    { id: "session.tMax", label: "T max" },
  ];

  const MODE_OPTS = [
    { id: "all", label: "Все режимы" },
    { id: "active", label: "Активная зарядка" },
    { id: "hold", label: "Удержание порога" },
    { id: "idle_night", label: "Ночь без ЗУ" },
  ];

  const state = {
    scene: "overview",
    ownerId: "all",
    deviceId: "all",
    period: { from: D.filterDefaults.period.from, to: D.filterDefaults.period.to },
    metric: "session.capEst",
    chargerType: "all",
    mode: "all",
    comparePeriods: false,
    draft: null,
    hiddenSeries: {},
  };

  const els = {
    stage: document.getElementById("stage"),
    dock: document.getElementById("dock"),
    provenance: document.getElementById("provenance"),
    sheet: document.getElementById("filterSheet"),
    backdrop: document.getElementById("sheetBackdrop"),
    filterBody: document.getElementById("filterBody"),
    filterDot: document.getElementById("filterDot"),
    btnFilters: document.getElementById("btnFilters"),
    btnCompare: document.getElementById("btnCompare"),
    btnReset: document.getElementById("btnResetFilters"),
    btnApply: document.getElementById("btnApplyFilters"),
    toast: document.getElementById("toast"),
  };

  const charts = new Map();
  let toastTimer = 0;

  function toast(msg) {
    els.toast.hidden = false;
    els.toast.textContent = msg;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => { els.toast.hidden = true; }, 2400);
  }

  function parseDay(iso) {
    return iso.slice(0, 10);
  }

  function inPeriod(iso, period) {
    if (!iso) return false;
    const d = parseDay(iso);
    return d >= period.from && d <= period.to;
  }

  function midDate(from, to) {
    const a = new Date(from + "T12:00:00");
    const b = new Date(to + "T12:00:00");
    const m = new Date((a.getTime() + b.getTime()) / 2);
    return m.toISOString().slice(0, 10);
  }

  function periodB(period) {
    // предыдущее окно той же длины
    const a = new Date(period.from + "T12:00:00");
    const b = new Date(period.to + "T12:00:00");
    const days = Math.max(1, Math.round((b - a) / 86400000));
    const to = new Date(a.getTime() - 86400000);
    const from = new Date(to.getTime() - days * 86400000);
    return { from: from.toISOString().slice(0, 10), to: to.toISOString().slice(0, 10) };
  }

  function deviceById(id) {
    return D.devices.find((d) => d.id === id);
  }

  function ownerById(id) {
    return D.owners.find((o) => o.id === id);
  }

  function filtersActive() {
    return state.ownerId !== "all" || state.deviceId !== "all" || state.chargerType !== "all" ||
      state.mode !== "all" || state.metric !== "session.capEst" ||
      state.period.from !== D.filterDefaults.period.from || state.period.to !== D.filterDefaults.period.to;
  }

  function matchOwnerDevice(row) {
    if (state.ownerId !== "all" && row.ownerId && row.ownerId !== state.ownerId) return false;
    if (state.deviceId !== "all" && row.deviceId && row.deviceId !== state.deviceId) return false;
    if (state.ownerId !== "all" && row.deviceId && !row.ownerId) {
      const dev = deviceById(row.deviceId);
      if (!dev || dev.ownerId !== state.ownerId) return false;
    }
    return true;
  }

  function isHoldSession(s) {
    return !!(s.hold && String(s.hold).length) && (s.deltaPct == null ? s.pct1 - s.pct0 : s.deltaPct) < 2;
  }

  function filteredSessions(period) {
    const p = period || state.period;
    return D.sessions.filter((s) => {
      if (!matchOwnerDevice(s)) return false;
      if (!inPeriod(s.start, p)) return false;
      if (state.chargerType !== "all" && s.type !== state.chargerType) return false;
      if (state.mode === "active" && !M.isActiveCharge(s)) return false;
      if (state.mode === "hold" && !isHoldSession(s)) return false;
      if (state.mode === "idle_night") return false;
      return true;
    });
  }

  function filteredNights(period) {
    const p = period || state.period;
    return D.nightDrain.filter((n) => {
      if (!matchOwnerDevice(n)) return false;
      if (n.date < p.from || n.date > p.to) return false;
      if (state.mode === "idle_night" && n.charging) return false;
      if (state.mode === "active" || state.mode === "hold") return false;
      return true;
    });
  }

  function filteredAlerts() {
    return D.alerts.filter((a) => {
      if (!matchOwnerDevice(a)) return false;
      return inPeriod(a.ts, state.period);
    });
  }

  function filteredTemps() {
    return D.temperatureSeries.filter((t) => matchOwnerDevice(t) && inPeriod(t.ts, state.period));
  }

  function filteredHealth() {
    return D.healthSnapshots.filter((h) => {
      const d = deviceById(h.deviceId);
      if (!d) return false;
      if (state.deviceId !== "all" && h.deviceId !== state.deviceId) return false;
      if (state.ownerId !== "all" && d.ownerId !== state.ownerId) return false;
      return true;
    });
  }

  function primaryDevice() {
    if (state.deviceId !== "all") return deviceById(state.deviceId);
    const live = D.liveGauges.filter((g) => matchOwnerDevice(g));
    const id = (live[0] && live[0].deviceId) || D.devices[0].id;
    return deviceById(id);
  }

  function liveFor(deviceId) {
    return D.liveGauges.find((g) => g.deviceId === deviceId) || null;
  }

  function disposeCharts() {
    charts.forEach((c) => c.dispose());
    charts.clear();
  }

  function chart(el, option) {
    if (!el || !window.echarts) return null;
    let c = charts.get(el);
    if (!c) {
      c = echarts.init(el, null, { renderer: "canvas" });
      charts.set(el, c);
    }
    c.setOption(option, true);
    return c;
  }

  function baseTooltip() {
    return {
      trigger: "axis",
      backgroundColor: "rgba(16,20,27,0.95)",
      borderColor: "rgba(196,210,230,0.2)",
      textStyle: { color: "#e8eef6", fontSize: 12, fontFamily: "IBM Plex Sans" },
    };
  }

  function darkAxis() {
    return {
      axisLine: { lineStyle: { color: "rgba(196,210,230,0.2)" } },
      axisLabel: { color: "#93a0b4", fontSize: 10, fontFamily: "IBM Plex Mono" },
      splitLine: { lineStyle: { color: "rgba(196,210,230,0.08)" } },
    };
  }

  /* ——— gauges ——— */
  function renderArcGauge(el, { value, max, name, sub, color }) {
    const v = value == null ? null : value;
    chart(el, {
      series: [{
        type: "gauge",
        startAngle: 210,
        endAngle: -30,
        min: 0,
        max: max || 100,
        radius: "92%",
        center: ["50%", "58%"],
        pointer: { show: false },
        progress: {
          show: true,
          width: 14,
          itemStyle: { color: color || "#b08d57" },
        },
        axisLine: {
          lineStyle: {
            width: 14,
            color: [[1, "rgba(196,210,230,0.1)"]],
          },
        },
        axisTick: { show: false },
        splitLine: {
          length: 8,
          distance: 4,
          lineStyle: { width: 1, color: "rgba(196,210,230,0.25)" },
        },
        axisLabel: { show: false },
        anchor: { show: false },
        detail: {
          valueAnimation: true,
          offsetCenter: [0, "4%"],
          formatter: () => (v == null ? "н/д" : String(Math.round(v * 10) / 10)),
          color: "#e8eef6",
          fontSize: 36,
          fontFamily: "IBM Plex Mono",
          fontWeight: 600,
        },
        title: {
          offsetCenter: [0, "28%"],
          color: "#93a0b4",
          fontSize: 12,
          fontFamily: "IBM Plex Sans",
        },
        data: [{ value: v == null ? 0 : v, name: name || "" }],
      }],
      graphic: v == null ? [{
        type: "text",
        left: "center",
        top: "42%",
        style: { text: "нет данных", fill: "#6b778c", font: "12px IBM Plex Sans" },
      }] : [],
    });
  }

  function kindTag(kind) {
    const map = { measured: "измерение", calc: "расчёт", estimate: "оценка", forecast: "сценарий" };
    return `<span class="kind-tag">${map[kind] || kind}</span>`;
  }

  function panel(title, body, extraClass) {
    return `<section class="panel ${extraClass || ""}"><div class="panel-h"><h2>${title}</h2></div>${body}</section>`;
  }

  /* ——— scenes ——— */
  function sceneOverview() {
    const focusId = state.deviceId !== "all" ? state.deviceId : primaryDevice().id;
    const dev = deviceById(focusId) || primaryDevice();
    const live = liveFor(dev.id);
    const sessions = filteredSessions().filter((s) => s.deviceId === dev.id);
    const nights = filteredNights().filter((n) => n.deviceId === dev.id);
    const alerts = filteredAlerts().filter((a) => a.deviceId === dev.id);
    const active = sessions.filter((s) => M.isActiveCharge(s));
    const mahSum = active.reduce((a, s) => a + (s.mah == null ? 0 : s.mah), 0);
    const careMed = M.median(active.map((s) => s.care));
    const nightClean = nights.filter((n) => !n.charging && n.ratePctPerHour != null).map((n) => n.ratePctPerHour);
    const nightMed = M.median(nightClean);
    const fleet = D.devices.filter((d) => matchOwnerDevice(d));

    els.stage.innerHTML = `
      <div class="scene-title"><h1>Обзор · ${esc(dev.name)}</h1>${kindTag("measured")}</div>
      <div class="pill-row" id="focusDev"></div>
      <div class="cluster">
        <div class="gauge-hero">
          <div class="gauge-chart" id="gMain"></div>
          <div class="gauge-meta">
            <div class="meta-cell"><div class="v">${live && live.tempC != null ? live.tempC.toFixed(1) + "°" : "н/д"}</div><div class="l">Температура</div></div>
            <div class="meta-cell"><div class="v">${live && live.charging ? "ЗУ" : "разр."}</div><div class="l">Режим</div></div>
            <div class="meta-cell"><div class="v">${alerts.length}</div><div class="l">Алерты</div></div>
          </div>
        </div>
        <div class="side-stack">
          <div class="kpi-strip" style="grid-template-columns:1fr 1fr">
            <div class="kpi"><div class="label">Сессии</div><div class="value">${sessions.length}</div><div class="hint">устройство · период</div></div>
            <div class="kpi"><div class="label">Энергия</div><div class="value">${mahSum || "—"}</div><div class="hint">мАч · измерение</div></div>
            <div class="kpi"><div class="label">Бережность</div><div class="value">${careMed == null ? "н/д" : careMed}</div><div class="hint">медиана · расчёт</div></div>
            <div class="kpi ${nightMed != null && nightMed > 2.5 ? "warn" : ""}"><div class="label">Ночь</div><div class="value">${nightMed == null ? "н/д" : nightMed.toFixed(2)}</div><div class="hint">%/ч · оценка</div></div>
          </div>
          ${panel("Сигналы", alerts.length ? `<div class="list" id="alertMini"></div>` : `<div class="empty">Нет алертов по устройству</div>`)}
        </div>
      </div>
      ${panel("Ночной расход", `<div class="legend-kinds"><span class="measured">факт</span><span class="estimate">baseline</span></div><div class="chart-box short" id="cNight"></div>`)}
    `;

    const focus = document.getElementById("focusDev");
    focus.innerHTML = fleet.map((d) => {
      const g = liveFor(d.id);
      return `<button type="button" class="chip ${d.id === dev.id ? "active" : ""}" data-dev="${esc(d.id)}"><span class="swatch" style="background:${esc(ownerById(d.ownerId)?.color || "#888")}"></span>${esc(d.name)}${g && g.pct != null ? " · " + g.pct + "%" : ""}</button>`;
    }).join("");
    focus.querySelectorAll("[data-dev]").forEach((b) => b.addEventListener("click", () => {
      state.deviceId = b.getAttribute("data-dev");
      render();
    }));

    renderArcGauge(document.getElementById("gMain"), {
      value: live ? live.pct : null,
      max: 100,
      name: live && live.pct != null ? "% заряд" : "",
      color: live ? pctColor(live.pct) : "#b08d57",
    });

    const mini = document.getElementById("alertMini");
    if (mini) {
      mini.innerHTML = alerts.slice(0, 3).map((a) => `
        <button type="button" class="list-item" data-goto="alerts">
          <span class="badge ${esc(a.level)}">${esc(a.level)}</span>
          <span><div class="t">${esc(a.title)}</div><div class="s">${esc(a.detected)}</div></span>
          <span class="r">→</span>
        </button>`).join("");
      mini.querySelectorAll("[data-goto]").forEach((b) => b.addEventListener("click", () => setScene("alerts")));
    }

    drawNightChart(document.getElementById("cNight"), nights, dev.id, true);
  }

  function sceneHealth() {
    const rows = filteredHealth();
    const dev = primaryDevice();
    const h = rows.find((x) => x.deviceId === dev.id) || rows[0];
    const sessions = filteredSessions().filter((s) => s.deviceId === (h ? h.deviceId : dev.id) && s.capEst != null);
    els.stage.innerHTML = `
      <div class="scene-title"><h1>Здоровье аккумулятора</h1>${kindTag("estimate")}</div>
      <div class="cluster">
        <div class="gauge-hero">
          <div class="gauge-chart" id="gSoh"></div>
          <div class="gauge-meta">
            <div class="meta-cell"><div class="v">${h && h.capEstMedian != null ? Math.round(h.capEstMedian) : "н/д"}</div><div class="l">медиана capEst</div></div>
            <div class="meta-cell"><div class="v">${h && h.passportMah != null ? h.passportMah : "н/д"}</div><div class="l">паспорт</div></div>
            <div class="meta-cell"><div class="v">${h ? h.confidence : "—"}</div><div class="l">уверенность</div></div>
          </div>
        </div>
        <div class="side-stack">
          ${panel("Пояснение", `<p style="margin:0;color:var(--text-dim);font-size:12px;line-height:1.45">${esc(h?.sohNote || "Нет снимка здоровья для фильтра.")}</p>
            <p style="margin:8px 0 0;font-size:11px;color:var(--text-faint);font-family:var(--mono)">SOH = median(capEst)/passport · не поле приложения · care ≠ SOH</p>`)}
          <div class="pill-row" id="healthDevices"></div>
        </div>
      </div>
      ${panel("Оценки capEst по сессиям", `<div class="legend-kinds"><span class="estimate">оценка</span><span class="calc">медиана</span></div><div class="chart-box" id="cCap"></div>`)}
    `;

    const soh = h ? h.sohPct : null;
    renderArcGauge(document.getElementById("gSoh"), {
      value: soh,
      max: 120,
      name: soh == null ? "" : "SOH % · оценка",
      color: soh == null ? "#6b778c" : soh >= 90 ? "#3f8f72" : soh >= 80 ? "#c4923a" : "#c45c5c",
    });

    const pills = document.getElementById("healthDevices");
    pills.innerHTML = rows.map((r) => {
      const d = deviceById(r.deviceId);
      const active = d && d.id === (h && h.deviceId);
      return `<button type="button" class="chip ${active ? "active" : ""}" data-dev="${esc(r.deviceId)}">${esc(d?.name || r.deviceId)} · ${r.sohPct == null ? "н/д" : r.sohPct + "%"}</button>`;
    }).join("");
    pills.querySelectorAll("[data-dev]").forEach((b) => b.addEventListener("click", () => {
      state.deviceId = b.getAttribute("data-dev");
      render();
    }));

    const el = document.getElementById("cCap");
    const dates = sessions.map((s) => parseDay(s.start));
    const vals = sessions.map((s) => s.capEst);
    const med = h ? h.capEstMedian : null;
    chart(el, {
      tooltip: { ...baseTooltip(), formatter: (p) => {
        const i = p[0].dataIndex;
        const v = vals[i];
        return `${dates[i]}<br/>capEst: <b>${v == null ? "н/д" : v + " мАч"}</b><br/><span style="color:#b08d57">оценка</span>`;
      }},
      grid: { left: 44, right: 12, top: 24, bottom: 28 },
      xAxis: { type: "category", data: dates, ...darkAxis() },
      yAxis: { type: "value", name: "мАч", nameTextStyle: { color: "#6b778c", fontSize: 10 }, ...darkAxis() },
      legend: { data: ["capEst", "медиана"], textStyle: { color: "#93a0b4", fontSize: 11 }, top: 0 },
      dataZoom: [{ type: "inside" }, { type: "slider", height: 18, bottom: 0, borderColor: "#161c26", fillerColor: "rgba(176,141,87,0.25)", textStyle: { color: "#6b778c", fontSize: 9 } }],
      series: [
        {
          name: "capEst",
          type: "line",
          data: vals,
          connectNulls: false,
          showSymbol: true,
          symbolSize: 8,
          lineStyle: { color: "#b08d57", width: 2 },
          itemStyle: { color: "#b08d57" },
        },
        med == null ? null : {
          name: "медиана",
          type: "line",
          data: dates.map(() => med),
          symbol: "none",
          lineStyle: { type: "dashed", color: "#7f9bb8", width: 1.5 },
        },
      ].filter(Boolean),
    });
  }

  function sceneCharge() {
    const sessions = filteredSessions();
    const metricKey = state.metric.startsWith("session.") ? state.metric.slice(8) : "avgW";
    els.stage.innerHTML = `
      <div class="scene-title"><h1>Зарядка</h1>${kindTag("measured")}</div>
      <div class="pill-row" id="metricChips"></div>
      <div class="kpi-strip">
        <div class="kpi"><div class="label">Сессий</div><div class="value">${sessions.length}</div></div>
        <div class="kpi"><div class="label">Активных</div><div class="value">${sessions.filter(M.isActiveCharge).length}</div></div>
        <div class="kpi"><div class="label">Hold</div><div class="value">${sessions.filter(isHoldSession).length}</div></div>
        <div class="kpi"><div class="label">Ср. care</div><div class="value">${M.median(sessions.map(s=>s.care)) ?? "н/д"}</div><div class="hint">расчёт</div></div>
      </div>
      ${panel("Мощность и температура", `<div class="legend-kinds"><span class="measured">пик Вт</span><span class="estimate">Tmax</span></div><div class="chart-box tall" id="cCharge"></div>`)}
      ${panel("Сессии", `<div class="list" id="sessList"></div>`)}
    `;
    const chips = document.getElementById("metricChips");
    chips.innerHTML = METRIC_OPTS.filter((m) => m.id.startsWith("session.")).map((m) =>
      `<button type="button" class="chip ${state.metric === m.id ? "active" : ""}" data-m="${m.id}">${m.label}</button>`
    ).join("");
    chips.querySelectorAll("[data-m]").forEach((b) => b.addEventListener("click", () => {
      state.metric = b.getAttribute("data-m");
      render();
    }));

    const labels = sessions.map((s) => parseDay(s.start) + " " + (deviceById(s.deviceId)?.name || "").slice(0, 6));
    chart(document.getElementById("cCharge"), {
      tooltip: baseTooltip(),
      legend: {
        data: ["peakW", "tMax", metricKey],
        selected: Object.assign({ peakW: !state.hiddenSeries.peakW, tMax: !state.hiddenSeries.tMax }, { [metricKey]: !state.hiddenSeries[metricKey] }),
        textStyle: { color: "#93a0b4", fontSize: 11 },
      },
      grid: { left: 40, right: 40, top: 36, bottom: 48 },
      dataZoom: [{ type: "inside" }, { type: "slider", height: 16, bottom: 4, borderColor: "#161c26", fillerColor: "rgba(127,155,184,0.25)", textStyle: { color: "#6b778c", fontSize: 9 } }],
      xAxis: { type: "category", data: labels, axisLabel: { rotate: 30, fontSize: 9, color: "#6b778c" } },
      yAxis: [
        { type: "value", name: "Вт", ...darkAxis() },
        { type: "value", name: "°C / мАч", ...darkAxis() },
      ],
      series: [
        { name: "peakW", type: "bar", data: sessions.map((s) => s.peakW), itemStyle: { color: "rgba(127,155,184,0.75)" } },
        { name: "tMax", type: "line", yAxisIndex: 1, data: sessions.map((s) => s.tmax), connectNulls: false, lineStyle: { color: "#c4923a" }, itemStyle: { color: "#c4923a" } },
        { name: metricKey, type: "line", yAxisIndex: 1, data: sessions.map((s) => s[metricKey] == null ? null : s[metricKey]), connectNulls: false, lineStyle: { color: "#b08d57", width: 2 }, itemStyle: { color: "#b08d57" } },
      ],
    });
    const c = charts.get(document.getElementById("cCharge"));
    if (c) {
      c.off("legendselectchanged");
      c.on("legendselectchanged", (e) => {
        state.hiddenSeries = Object.assign({}, state.hiddenSeries);
        Object.keys(e.selected).forEach((k) => { state.hiddenSeries[k] = !e.selected[k]; });
      });
    }

    const list = document.getElementById("sessList");
    list.innerHTML = sessions.slice().reverse().slice(0, 12).map((s) => `
      <div class="list-item" role="listitem">
        <span class="badge info">${esc((s.type || "").split(" ")[0])}</span>
        <span><div class="t">${esc(deviceById(s.deviceId)?.name)} · ${s.pct0}→${s.pct1}%</div>
        <div class="s">${esc(parseDay(s.start))} · ${s.min} мин · mah ${s.mah == null ? "н/д" : s.mah}${s.hold ? " · hold" : ""}</div></span>
        <span class="r">${s.care}</span>
      </div>`).join("") || `<div class="empty">Нет сессий</div>`;
  }

  function sceneDrain() {
    const nights = filteredNights();
    const dev = primaryDevice();
    const base = D.baselines.find((b) => b.deviceId === dev.id && b.metric === "nightDrainRate");
    els.stage.innerHTML = `
      <div class="scene-title"><h1>Разрядка и автономность</h1>${kindTag("estimate")}</div>
      <div class="kpi-strip">
        <div class="kpi"><div class="label">Ночей</div><div class="value">${nights.length}</div></div>
        <div class="kpi"><div class="label">С пропусками</div><div class="value">${nights.filter(n=>n.ratePctPerHour==null).length}</div><div class="hint">null ≠ 0</div></div>
        <div class="kpi"><div class="label">Baseline</div><div class="value">${base ? base.longTerm.median.toFixed(2) : "н/д"}</div><div class="hint">%/ч long-term</div></div>
        <div class="kpi"><div class="label">Автономность</div><div class="value">н/д</div><div class="hint">planned в app</div></div>
      </div>
      ${panel("Ночной расход vs норма", `<div class="chart-box tall" id="cDrain"></div>`)}
      ${whatIfBlock("drain")}
    `;
    drawNightChart(document.getElementById("cDrain"), nights, dev.id, true);
    wireWhatIf();
  }

  function sceneTemp() {
    const temps = filteredTemps();
    const sessions = filteredSessions();
    els.stage.innerHTML = `
      <div class="scene-title"><h1>Температура</h1>${kindTag("measured")}</div>
      <div class="kpi-strip">
        <div class="kpi"><div class="label">Точек</div><div class="value">${temps.length}</div></div>
        <div class="kpi"><div class="label">Пропуски</div><div class="value">${temps.filter(t=>t.tC==null).length}</div></div>
        <div class="kpi warn"><div class="label">Жёлтый</div><div class="value">≥38°</div><div class="hint">палитра app</div></div>
        <div class="kpi crit"><div class="label">Critical</div><div class="value">≥41° / &lt;0°</div></div>
      </div>
      ${panel("Ряд температуры", `<div class="chart-box" id="cTemp"></div>`)}
      ${panel("Tmax сессий зарядки", `<div class="chart-box short" id="cTSess"></div>`)}
    `;
    chart(document.getElementById("cTemp"), {
      tooltip: baseTooltip(),
      grid: { left: 40, right: 12, top: 20, bottom: 28 },
      xAxis: { type: "category", data: temps.map((t) => t.ts.slice(5, 16).replace("T", " ")), axisLabel: { fontSize: 9, color: "#6b778c" } },
      yAxis: { type: "value", ...darkAxis() },
      visualMap: {
        show: false,
        pieces: [
          { lte: 0, color: "#3B82F6" },
          { gt: 0, lte: 10, color: "#7CC4FA" },
          { gt: 10, lt: 38, color: "#7f9bb8" },
          { gte: 38, lt: 41, color: "#c4923a" },
          { gte: 41, color: "#c45c5c" },
        ],
      },
      series: [{
        type: "line",
        data: temps.map((t) => t.tC),
        connectNulls: false,
        showSymbol: true,
        symbolSize: 7,
        areaStyle: { color: "rgba(127,155,184,0.08)" },
        markLine: {
          silent: true,
          symbol: "none",
          lineStyle: { type: "dashed", color: "rgba(196,146,58,0.5)" },
          data: [{ yAxis: 38 }, { yAxis: 41, lineStyle: { color: "rgba(196,92,92,0.6)" } }],
        },
      }],
    });
    chart(document.getElementById("cTSess"), {
      tooltip: baseTooltip(),
      grid: { left: 40, right: 8, top: 12, bottom: 24 },
      xAxis: { type: "category", data: sessions.map((s) => parseDay(s.start)), axisLabel: { fontSize: 9, color: "#6b778c" } },
      yAxis: { type: "value", ...darkAxis() },
      series: [{ type: "bar", data: sessions.map((s) => s.tmax), itemStyle: { color: (p) => {
        const v = p.value; if (v == null) return "#333"; if (v >= 41) return "#c45c5c"; if (v >= 38) return "#c4923a"; return "#5b87ad";
      } } }],
    });
  }

  function sceneChargers() {
    const sessions = filteredSessions().filter(M.isActiveCharge);
    const byType = {};
    sessions.forEach((s) => {
      const k = s.type || "—";
      if (!byType[k]) byType[k] = { n: 0, peak: [], care: [], t: [] };
      byType[k].n += 1;
      byType[k].peak.push(s.peakW);
      byType[k].care.push(s.care);
      if (s.tmax != null) byType[k].t.push(s.tmax);
    });
    const types = Object.keys(byType);
    els.stage.innerHTML = `
      <div class="scene-title"><h1>Зарядные устройства</h1>${kindTag("calc")}</div>
      ${panel("Сравнение типов ЗУ", `<div class="chart-box" id="cChg"></div>`)}
      <div class="kpi-strip">${types.map((t) => {
        const x = byType[t];
        return `<div class="kpi"><div class="label">${esc(t)}</div><div class="value">${x.n}</div><div class="hint">пик ${M.median(x.peak) ?? "н/д"} Вт · care ${M.median(x.care) ?? "н/д"}</div></div>`;
      }).join("") || `<div class="empty">Нет активных сессий</div>`}</div>
      ${whatIfBlock("charger")}
    `;
    chart(document.getElementById("cChg"), {
      tooltip: baseTooltip(),
      legend: { data: ["сессии", "мед. пик Вт", "мед. Tmax"], textStyle: { color: "#93a0b4", fontSize: 11 } },
      grid: { left: 40, right: 40, top: 36, bottom: 48 },
      xAxis: { type: "category", data: types, axisLabel: { fontSize: 10, color: "#93a0b4", interval: 0, rotate: types.length > 2 ? 20 : 0 } },
      yAxis: [{ type: "value", ...darkAxis() }, { type: "value", ...darkAxis() }],
      series: [
        { name: "сессии", type: "bar", data: types.map((t) => byType[t].n), itemStyle: { color: "rgba(176,141,87,0.7)" } },
        { name: "мед. пик Вт", type: "line", yAxisIndex: 1, data: types.map((t) => M.median(byType[t].peak)), lineStyle: { color: "#7f9bb8" }, itemStyle: { color: "#7f9bb8" } },
        { name: "мед. Tmax", type: "line", yAxisIndex: 1, data: types.map((t) => M.median(byType[t].t)), lineStyle: { color: "#c4923a" }, itemStyle: { color: "#c4923a" } },
      ],
    });
    wireWhatIf();
  }

  function sceneCompare() {
    const a = filteredSessions(state.period);
    const pb = periodB(state.period);
    const b = filteredSessions(pb);
    const metric = state.metric === "metric.nightDrainRate" ? null : (state.metric.startsWith("session.") ? state.metric.slice(8) : "care");
    const valA = metric ? M.median(a.map((s) => s[metric]).filter((v) => v != null)) : M.median(filteredNights(state.period).filter((n) => n.ratePctPerHour != null).map((n) => n.ratePctPerHour));
    const valB = metric ? M.median(b.map((s) => s[metric]).filter((v) => v != null)) : M.median(filteredNights(pb).filter((n) => n.ratePctPerHour != null).map((n) => n.ratePctPerHour));
    els.stage.innerHTML = `
      <div class="scene-title"><h1>Сравнение периодов</h1>${kindTag("calc")}</div>
      <div class="kpi-strip">
        <div class="kpi ok"><div class="label">Период A</div><div class="value">${valA == null ? "н/д" : (typeof valA === "number" ? Math.round(valA * 100) / 100 : valA)}</div><div class="hint">${esc(state.period.from)} → ${esc(state.period.to)}</div></div>
        <div class="kpi"><div class="label">Период B</div><div class="value">${valB == null ? "н/д" : (typeof valB === "number" ? Math.round(valB * 100) / 100 : valB)}</div><div class="hint">${esc(pb.from)} → ${esc(pb.to)}</div></div>
        <div class="kpi"><div class="label">Сессий A/B</div><div class="value">${a.length}/${b.length}</div></div>
        <div class="kpi"><div class="label">Метрика</div><div class="value" style="font-size:14px">${esc(state.metric)}</div></div>
      </div>
      ${panel("Ряды A vs B", `<div class="chart-box tall" id="cCmp"></div>`)}
      <p style="margin:0;font-size:11px;color:var(--text-faint)">B — предыдущее окно той же длины. Переключатель A|B в шапке дублирует режим сравнения на графиках обзора.</p>
    `;
    const daysA = enumerateDays(state.period);
    const seriesA = daysA.map((d) => {
      if (metric) {
        const ss = a.filter((s) => parseDay(s.start) === d).map((s) => s[metric]).filter((v) => v != null);
        return M.median(ss);
      }
      const nn = filteredNights(state.period).filter((n) => n.date === d && n.ratePctPerHour != null).map((n) => n.ratePctPerHour);
      return M.median(nn);
    });
    const daysB = enumerateDays(pb);
    const seriesB = daysB.map((d) => {
      if (metric) {
        const ss = b.filter((s) => parseDay(s.start) === d).map((s) => s[metric]).filter((v) => v != null);
        return M.median(ss);
      }
      const nn = filteredNights(pb).filter((n) => n.date === d && n.ratePctPerHour != null).map((n) => n.ratePctPerHour);
      return M.median(nn);
    });
    chart(document.getElementById("cCmp"), {
      tooltip: baseTooltip(),
      legend: { data: ["A", "B"], textStyle: { color: "#93a0b4" } },
      grid: { left: 40, right: 12, top: 36, bottom: 28 },
      xAxis: { type: "category", data: daysA.map((_, i) => "д" + (i + 1)), ...darkAxis() },
      yAxis: { type: "value", ...darkAxis() },
      series: [
        { name: "A", type: "line", data: seriesA, connectNulls: false, lineStyle: { color: "#b08d57", width: 2 }, itemStyle: { color: "#b08d57" } },
        { name: "B", type: "line", data: seriesB, connectNulls: false, lineStyle: { color: "#7f9bb8", type: "dashed" }, itemStyle: { color: "#7f9bb8" } },
      ],
    });
  }

  function sceneDiag() {
    const sessions = filteredSessions();
    const calIssues = sessions.filter((s) => /сбилась|откл/i.test(s.cal || ""));
    const gaps = sessions.filter((s) => s.mah == null || s.tmin == null);
    els.stage.innerHTML = `
      <div class="scene-title"><h1>Диагностика</h1>${kindTag("calc")}</div>
      <div class="kpi-strip">
        <div class="kpi ${calIssues.length ? "warn" : "ok"}"><div class="label">Калибровка</div><div class="value">${calIssues.length}</div><div class="hint">сессий с откл.</div></div>
        <div class="kpi"><div class="label">Пропуски полей</div><div class="value">${gaps.length}</div></div>
        <div class="kpi"><div class="label">Версии</div><div class="value" style="font-size:13px">${[...new Set(sessions.map(s=>s.ver))].join(", ") || "—"}</div></div>
        <div class="kpi"><div class="label">Качество</div><div class="value" style="font-size:13px">${esc(primaryDevice()?.quality?.note ? "флаг" : "ok")}</div></div>
      </div>
      ${panel("Заметки калибровки", `<div class="list">${calIssues.map((s)=>`
        <div class="list-item"><span class="badge warning">cal</span><span><div class="t">${esc(deviceById(s.deviceId)?.name)} · ${esc(parseDay(s.start))}</div><div class="s">${esc(s.cal)}</div></span><span class="r"></span></div>`).join("") || `<div class="empty">Нет аномалий калибровки в фильтре</div>`}</div>`)}
      ${panel("Качество устройств", `<div class="list">${D.devices.filter(d=>matchOwnerDevice(d)).map((d)=>`
        <div class="list-item"><span class="badge ${d.quality.calStable ? "info" : "warning"}">${d.quality.calStable ? "stable" : "warn"}</span>
        <span><div class="t">${esc(d.name)} · ${esc(d.cal.text)}</div><div class="s">${esc(d.quality.note || "без замечаний")}</div></span><span class="r">${esc(ownerById(d.ownerId)?.letter || "")}</span></div>`).join("")}</div>`)}
    `;
  }

  function sceneAlerts() {
    const alerts = filteredAlerts();
    els.stage.innerHTML = `
      <div class="scene-title"><h1>Алерты</h1>${kindTag("calc")}</div>
      <div class="list" style="max-height:none">${alerts.map((a) => `
        <button type="button" class="list-item" data-alert="${esc(a.id)}" style="grid-template-columns:auto 1fr">
          <span class="badge ${esc(a.level)}">${esc(a.level)}</span>
          <span><div class="t">${esc(a.title)}</div>
          <div class="s">${esc(deviceById(a.deviceId)?.name)} · ${esc(parseDay(a.ts))}<br/>${esc(a.detected)} · vs ${esc(a.comparedTo)}</div></span>
        </button>`).join("") || `<div class="empty">Нет алертов</div>`}</div>
      <div class="panel" id="alertDetail" hidden></div>
    `;
    els.stage.querySelectorAll("[data-alert]").forEach((btn) => btn.addEventListener("click", () => {
      const a = D.alerts.find((x) => x.id === btn.getAttribute("data-alert"));
      const box = document.getElementById("alertDetail");
      if (!a || !box) return;
      box.hidden = false;
      box.innerHTML = `<div class="panel-h"><h2>Разбор</h2></div>
        <p style="margin:0 0 8px;font-size:13px">${esc(a.title)}</p>
        <div style="font-family:var(--mono);font-size:11px;color:var(--text-dim);display:grid;gap:4px">
          <div>обнаружено: ${esc(a.detected)}</div>
          <div>сравнение: ${esc(a.comparedTo)}</div>
          <div>отклонение: ${esc(a.deviation)}</div>
          <div>длительность: ${esc(a.duration)} · n=${esc(String(a.sampleSize))} · conf=${esc(a.confidence)}</div>
        </div>
        <ul style="margin:10px 0 0;padding-left:18px;color:var(--text-dim);font-size:12px">${(a.actions || []).map((x) => `<li>${esc(x)}</li>`).join("")}</ul>`;
    }));
  }

  function whatIfBlock(kind) {
    return `<section class="whatif" id="whatif">
      <h2>Что, если? · сценарий</h2>
      <p>Не факт и не прогноз срока службы. Допущения упрощены для прототипа.</p>
      <div class="whatif-controls">
        <div class="field"><label>Тип зарядки (гипотеза)</label>
          <select id="wfCharger"><option value="провод (сеть)">провод (сеть)</option><option value="беспроводная">беспроводная</option></select>
        </div>
        <div class="field"><label>Порог удержания: <span id="wfHoldLabel">85</span>%</label>
          <input type="range" id="wfHold" min="80" max="100" step="5" value="85" />
        </div>
        <div class="field"><label>Ночной расход: <span id="wfNightLabel">1.8</span> %/ч</label>
          <input type="range" id="wfNight" min="8" max="40" step="1" value="18" />
        </div>
      </div>
      <div class="whatif-out" id="wfOut"></div>
    </section>`;
  }

  function wireWhatIf() {
    const ch = document.getElementById("wfCharger");
    const hold = document.getElementById("wfHold");
    const night = document.getElementById("wfNight");
    const out = document.getElementById("wfOut");
    if (!ch || !out) return;
    const update = () => {
      document.getElementById("wfHoldLabel").textContent = hold.value;
      const n = (Number(night.value) / 10).toFixed(1);
      document.getElementById("wfNightLabel").textContent = n;
      const sessions = filteredSessions().filter(M.isActiveCharge);
      const sameType = sessions.filter((s) => s.type === ch.value);
      const peak = M.median(sameType.map((s) => s.peakW));
      const tmax = M.median(sameType.map((s) => s.tmax).filter((v) => v != null));
      const hoursTo20 = (20 / Number(n)).toFixed(1);
      out.innerHTML = `При ЗУ «${esc(ch.value)}» в выборке: пик ≈ <b>${peak == null ? "н/д" : peak + " Вт"}</b>, Tmax ≈ <b>${tmax == null ? "н/д" : tmax + "°"}</b>.<br/>
        Порог ${hold.value}%: сессии с hold на ${hold.value}% в данных — <b>${sessions.filter((s) => s.hold && s.hold.startsWith(hold.value)).length}</b>.<br/>
        Если ночь ${n} %/ч, запас 20 п.п. хватит ≈ <b>${hoursTo20} ч</b> (грубая оценка).
        <div class="assume">Допущения: медиана прошлых сессий того же типа; линейный разряд без учёта экрана; не модель деградации.</div>`;
    };
    [ch, hold, night].forEach((el) => el.addEventListener("input", update));
    update();
  }

  function drawNightChart(el, nights, deviceId, withBand) {
    if (!el) return;
    const rows = nights.filter((n) => !deviceId || n.deviceId === deviceId || state.deviceId === "all");
    const base = D.baselines.find((b) => b.deviceId === (state.deviceId !== "all" ? state.deviceId : deviceId) && b.metric === "nightDrainRate");
    const dates = rows.map((n) => n.date.slice(5));
    const vals = rows.map((n) => n.ratePctPerHour);
    chart(el, {
      tooltip: {
        ...baseTooltip(),
        formatter: (p) => {
          const i = p[0].dataIndex;
          const r = rows[i];
          if (r.ratePctPerHour == null) return `${r.date}<br/><b>пропуск</b>${r.gapReason ? " · " + r.gapReason : ""}`;
          return `${r.date}<br/>${r.ratePctPerHour} %/ч${r.charging ? " · на ЗУ" : ""}`;
        },
      },
      grid: { left: 44, right: 12, top: 28, bottom: 28 },
      legend: { data: ["%/ч", "норма"].filter(Boolean), textStyle: { color: "#93a0b4", fontSize: 11 } },
      xAxis: { type: "category", data: dates, ...darkAxis() },
      yAxis: { type: "value", name: "%/ч", ...darkAxis() },
      series: [
        {
          name: "%/ч",
          type: "line",
          data: vals,
          connectNulls: false,
          showSymbol: true,
          symbolSize: 8,
          lineStyle: { color: "#7f9bb8", width: 2 },
          itemStyle: { color: "#7f9bb8" },
        },
        withBand && base ? {
          name: "норма",
          type: "line",
          data: dates.map(() => base.longTerm.median),
          symbol: "none",
          lineStyle: { type: "dashed", color: "#b08d57" },
          markArea: {
            itemStyle: { color: "rgba(176,141,87,0.08)" },
            data: [[{ yAxis: base.normalBand.low }, { yAxis: base.normalBand.high }]],
          },
        } : null,
      ].filter(Boolean),
    });
  }

  function enumerateDays(period) {
    const out = [];
    let d = new Date(period.from + "T12:00:00");
    const end = new Date(period.to + "T12:00:00");
    while (d <= end) {
      out.push(d.toISOString().slice(0, 10));
      d = new Date(d.getTime() + 86400000);
    }
    return out;
  }

  function pctColor(p) {
    if (p == null) return "#6b778c";
    if (p <= 15) return "#c45c5c";
    if (p <= 30) return "#c4923a";
    return "#3f8f72";
  }

  function esc(s) {
    return String(s == null ? "" : s)
      .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
  }

  /* ——— navigation / filters ——— */
  function setScene(id) {
    state.scene = id;
    render();
  }

  function renderDock() {
    els.dock.innerHTML = SCENES.map((s) => `
      <button type="button" class="dock-btn" data-scene="${s.id}" aria-current="${state.scene === s.id ? "page" : "false"}">
        <span class="ico" aria-hidden="true">${s.ico}</span>${s.label}
      </button>`).join("");
    els.dock.querySelectorAll("[data-scene]").forEach((b) => b.addEventListener("click", () => setScene(b.getAttribute("data-scene"))));
  }

  function openSheet() {
    state.draft = {
      ownerId: state.ownerId,
      deviceId: state.deviceId,
      period: { ...state.period },
      metric: state.metric,
      chargerType: state.chargerType,
      mode: state.mode,
    };
    paintFilterForm();
    els.sheet.hidden = false;
    els.backdrop.hidden = false;
  }

  function closeSheet() {
    els.sheet.hidden = true;
    els.backdrop.hidden = true;
  }

  function paintFilterForm() {
    const d = state.draft;
    const devices = D.devices.filter((dev) => d.ownerId === "all" || dev.ownerId === d.ownerId);
    els.filterBody.innerHTML = `
      <div class="field"><label>Владелец</label>
        <div class="seg" id="fOwner">
          <button type="button" aria-pressed="${d.ownerId === "all"}" data-v="all">Все</button>
          ${D.owners.map((o) => `<button type="button" aria-pressed="${d.ownerId === o.id}" data-v="${o.id}">${esc(o.name)}</button>`).join("")}
        </div>
      </div>
      <div class="field"><label>Устройство</label>
        <div class="seg" id="fDev">
          <button type="button" aria-pressed="${d.deviceId === "all"}" data-v="all">Все</button>
          ${devices.map((dev) => `<button type="button" aria-pressed="${d.deviceId === dev.id}" data-v="${dev.id}">${esc(dev.name)}</button>`).join("")}
        </div>
      </div>
      <div class="field"><label>Период</label>
        <div class="seg" id="fPeriod">
          <button type="button" data-p="full" aria-pressed="${d.period.from === D.filterDefaults.period.from}">05–12.12</button>
          <button type="button" data-p="late" aria-pressed="${d.period.from === "2026-12-09"}">09–12.12</button>
          <button type="button" data-p="mid" aria-pressed="${d.period.from === "2026-12-07" && d.period.to === "2026-12-09"}">07–09.12</button>
        </div>
      </div>
      <div class="field"><label>Сценарий (dock)</label>
        <p style="margin:0;color:var(--text-faint);font-size:12px">Текущий: <b style="color:var(--text)">${esc(SCENES.find(s=>s.id===state.scene)?.label)}</b> — меняется нижней панелью</p>
      </div>
      <div class="field"><label>Метрика</label>
        <select id="fMetric">${METRIC_OPTS.map((m) => `<option value="${m.id}" ${d.metric === m.id ? "selected" : ""}>${m.label}</option>`).join("")}</select>
      </div>
      <div class="field"><label>Зарядное устройство</label>
        <select id="fCharger">
          <option value="all">Все</option>
          ${D.chargers.map((c) => `<option value="${esc(c.label)}" ${d.chargerType === c.label ? "selected" : ""}>${esc(c.label)}</option>`).join("")}
        </select>
      </div>
      <div class="field"><label>Режим эксплуатации</label>
        <select id="fMode">${MODE_OPTS.map((m) => `<option value="${m.id}" ${d.mode === m.id ? "selected" : ""}>${m.label}</option>`).join("")}</select>
      </div>
    `;
    wireSeg("fOwner", (v) => { d.ownerId = v; if (d.deviceId !== "all") {
      const dev = deviceById(d.deviceId);
      if (dev && v !== "all" && dev.ownerId !== v) d.deviceId = "all";
    } paintFilterForm(); });
    wireSeg("fDev", (v) => { d.deviceId = v; });
    document.getElementById("fPeriod").querySelectorAll("button").forEach((b) => b.addEventListener("click", () => {
      const p = b.getAttribute("data-p");
      if (p === "full") d.period = { ...D.filterDefaults.period };
      if (p === "late") d.period = { from: "2026-12-09", to: "2026-12-12" };
      if (p === "mid") d.period = { from: "2026-12-07", to: "2026-12-09" };
      paintFilterForm();
    }));
  }

  function wireSeg(id, fn) {
    const root = document.getElementById(id);
    if (!root) return;
    root.querySelectorAll("button").forEach((b) => b.addEventListener("click", () => fn(b.getAttribute("data-v"))));
  }

  function applyFilters() {
    const d = state.draft;
    state.ownerId = d.ownerId;
    state.deviceId = d.deviceId;
    state.period = { ...d.period };
    state.metric = document.getElementById("fMetric").value;
    state.chargerType = document.getElementById("fCharger").value;
    state.mode = document.getElementById("fMode").value;
    closeSheet();
    render();
    toast("Фильтры применены");
  }

  function resetFilters() {
    state.draft = {
      ownerId: "all",
      deviceId: "all",
      period: { ...D.filterDefaults.period },
      metric: "session.capEst",
      chargerType: "all",
      mode: "all",
    };
    paintFilterForm();
  }

  function render() {
    disposeCharts();
    els.provenance.textContent = `${D.provenance.label} · ${D.provenance.kind} · ${D.provenance.generatedAt}` +
      (state.comparePeriods ? " · сравнение периодов ON" : "");
    els.filterDot.hidden = !filtersActive();
    els.btnCompare.setAttribute("aria-pressed", state.comparePeriods ? "true" : "false");
    renderDock();
    const map = {
      overview: sceneOverview,
      health: sceneHealth,
      charge: sceneCharge,
      drain: sceneDrain,
      temp: sceneTemp,
      chargers: sceneChargers,
      compare: sceneCompare,
      diag: sceneDiag,
      alerts: sceneAlerts,
    };
    (map[state.scene] || sceneOverview)();
    requestAnimationFrame(() => charts.forEach((c) => c.resize()));
  }

  els.btnFilters.addEventListener("click", openSheet);
  els.backdrop.addEventListener("click", closeSheet);
  els.btnApply.addEventListener("click", applyFilters);
  els.btnReset.addEventListener("click", resetFilters);
  els.btnCompare.addEventListener("click", () => {
    state.comparePeriods = !state.comparePeriods;
    if (state.comparePeriods) setScene("compare");
    else render();
    toast(state.comparePeriods ? "Сравнение периодов включено" : "Сравнение выключено");
  });
  window.addEventListener("resize", () => charts.forEach((c) => c.resize()));

  render();
})();
