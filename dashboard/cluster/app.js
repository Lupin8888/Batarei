/**
 * Кластер final — A каркас + TraceBench (baseline/cmp/what-if) + optional Нить.
 * Shared metrics/demo без правок. Без CDN. Без innerHTML с данными (XSS-hardening).
 */
(function () {
  "use strict";

  const D = window.BatteryDemoData;
  const M = window.BatteryMetrics;
  if (!D || !M || !window.echarts) {
    document.body.textContent = "Не загружены shared metrics/demo-data или vendor/echarts.min.js.";
    return;
  }

  /* ——— safe DOM helpers (no innerHTML with data) ——— */
  function el(tag, attrs, kids) {
    const node = document.createElement(tag);
    if (attrs) {
      Object.keys(attrs).forEach((k) => {
        const v = attrs[k];
        if (v == null || v === false) return;
        if (k === "className") node.className = v;
        else if (k === "text") node.textContent = String(v);
        else if (k === "dataset") Object.keys(v).forEach((dk) => { node.dataset[dk] = String(v[dk]); });
        else if (k.startsWith("on") && typeof v === "function") node.addEventListener(k.slice(2).toLowerCase(), v);
        else if (k === "checked" || k === "hidden" || k === "disabled") node[k] = !!v;
        else node.setAttribute(k, v === true ? "" : String(v));
      });
    }
    if (kids != null) {
      const list = Array.isArray(kids) ? kids : [kids];
      list.forEach((c) => {
        if (c == null || c === false) return;
        node.appendChild(typeof c === "string" ? document.createTextNode(c) : c);
      });
    }
    return node;
  }
  function clear(node) {
    while (node.firstChild) node.removeChild(node.firstChild);
  }
  function txt(s) { return document.createTextNode(s == null ? "" : String(s)); }

  const PRIMARY_DOCK = [
    { id: "overview", label: "Обзор", ico: "◉" },
    { id: "health", label: "Здоровье", ico: "◎" },
    { id: "charge", label: "Зарядка", ico: "⚡" },
    { id: "drain", label: "Разряд", ico: "↓" },
    { id: "more", label: "Ещё", ico: "···" },
  ];
  const MORE_SCENES = [
    { id: "temp", label: "Температура" },
    { id: "chargers", label: "Зарядные" },
    { id: "compare", label: "Сравнение" },
    { id: "diag", label: "Диагностика" },
    { id: "alerts", label: "Алерты" },
    { id: "chronicle", label: "Хроника (Нить)" },
  ];
  const ALL_SCENES = PRIMARY_DOCK.filter((s) => s.id !== "more").concat(MORE_SCENES);
  const METRIC_OPTS = [
    { id: "session.avgW", label: "Ср. Вт", field: "avgW", unit: "Вт", kind: "calc" },
    { id: "session.peakW", label: "Пик Вт", field: "peakW", unit: "Вт", kind: "calc" },
    { id: "session.care", label: "Бережность", field: "care", unit: "", kind: "calc" },
    { id: "session.capEst", label: "capEst", field: "capEst", unit: "мАч", kind: "estimate" },
    { id: "session.tMax", label: "T max", field: "tmax", unit: "°C", kind: "measure" },
    { id: "metric.nightDrainRate", label: "Ночь %/ч", field: "ratePctPerHour", unit: "%/ч", kind: "calc", source: "night" },
  ];

  const state = {
    scene: "overview",
    ownerId: "all",
    deviceId: "all",
    period: { from: D.filterDefaults.period.from, to: D.filterDefaults.period.to },
    metric: "session.avgW",
    chargerType: "all",
    mode: "all",
    seriesOn: { primary: true, baseline: true, compare: false, whatif: false },
    whatIfHold: 85,
    whatIfNightFactor: 1,
    whatIfCharger: "all",
    draft: null,
    sheetKind: null,
  };

  const ui = {
    stage: document.getElementById("stage"),
    dock: document.getElementById("dock"),
    provenance: document.getElementById("provenance"),
    labBar: document.getElementById("labBar"),
    sheet: document.getElementById("sheet"),
    backdrop: document.getElementById("sheetBackdrop"),
    sheetTitle: document.getElementById("sheetTitle"),
    sheetBody: document.getElementById("sheetBody"),
    sheetFoot: document.getElementById("sheetFoot"),
    filterDot: document.getElementById("filterDot"),
    btnFilters: document.getElementById("btnFilters"),
    btnLab: document.getElementById("btnLab"),
    btnSheetClose: document.getElementById("btnSheetClose"),
    toast: document.getElementById("toast"),
  };

  const charts = new Map();
  let toastTimer = 0;

  function toast(msg) {
    ui.toast.hidden = false;
    ui.toast.textContent = msg;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => { ui.toast.hidden = true; }, 2200);
  }

  function parseDay(iso) { return String(iso).slice(0, 10); }
  function inPeriod(iso, p) {
    const d = parseDay(iso);
    return d >= p.from && d <= p.to;
  }
  function deviceById(id) { return D.devices.find((d) => d.id === id); }
  function ownerById(id) { return D.owners.find((o) => o.id === id); }
  function sceneLabel(id) {
    const s = ALL_SCENES.find((x) => x.id === id);
    return s ? s.label : id;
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

  function isHold(s) {
    return !!(s.hold && String(s.hold).length) && (s.deltaPct == null ? s.pct1 - s.pct0 : s.deltaPct) < 2;
  }

  function filteredSessions(period) {
    const p = period || state.period;
    return D.sessions.filter((s) => {
      if (!matchOwnerDevice(s) || !inPeriod(s.start, p)) return false;
      if (state.chargerType !== "all" && s.type !== state.chargerType) return false;
      if (state.mode === "active" && !M.isActiveCharge(s)) return false;
      if (state.mode === "hold" && !isHold(s)) return false;
      return true;
    });
  }

  function filteredNights(period) {
    const p = period || state.period;
    return D.nightDrain.filter((n) => {
      if (!matchOwnerDevice(n)) return false;
      if (n.date < p.from || n.date > p.to) return false;
      return true;
    });
  }

  function filteredAlerts() {
    return D.alerts.filter((a) => matchOwnerDevice(a) && inPeriod(a.ts, state.period));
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
    const live = D.liveGauges.find((g) => matchOwnerDevice(g));
    return deviceById((live && live.deviceId) || D.devices[0].id);
  }

  function liveFor(id) { return D.liveGauges.find((g) => g.deviceId === id) || null; }

  function periodB(period) {
    const a = new Date(period.from + "T12:00:00");
    const b = new Date(period.to + "T12:00:00");
    const days = Math.max(1, Math.round((b - a) / 86400000));
    const to = new Date(a.getTime() - 86400000);
    const from = new Date(to.getTime() - days * 86400000);
    return { from: from.toISOString().slice(0, 10), to: to.toISOString().slice(0, 10) };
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

  function baselineFor(deviceId, metric) {
    const rows = D.baselines.filter((b) => b.metric === metric && (deviceId === "all" || b.deviceId === deviceId));
    return rows[0] || null;
  }

  function metricOpt() {
    return METRIC_OPTS.find((m) => m.id === state.metric) || METRIC_OPTS[0];
  }

  function filtersActive() {
    return state.ownerId !== "all" || state.deviceId !== "all" || state.chargerType !== "all" ||
      state.mode !== "all" || state.metric !== "session.avgW" ||
      state.period.from !== D.filterDefaults.period.from || state.period.to !== D.filterDefaults.period.to;
  }

  function disposeCharts() {
    charts.forEach((c) => c.dispose());
    charts.clear();
  }

  function chart(dom, option) {
    if (!dom) return null;
    let c = charts.get(dom);
    if (!c) {
      c = echarts.init(dom, null, { renderer: "canvas" });
      charts.set(dom, c);
    }
    c.setOption(option, true);
    return c;
  }

  function darkAxis() {
    return {
      axisLine: { lineStyle: { color: "rgba(196,210,230,0.2)" } },
      axisLabel: { color: "#93a0b4", fontSize: 10, fontFamily: "IBM Plex Mono" },
      splitLine: { lineStyle: { color: "rgba(196,210,230,0.08)" } },
    };
  }

  /** Plain-text tooltips only (no HTML → no XSS via formatter). */
  function plainTooltip() {
    return {
      trigger: "axis",
      renderMode: "richText",
      backgroundColor: "rgba(16,20,27,0.95)",
      borderColor: "rgba(196,210,230,0.2)",
      textStyle: { color: "#e8eef6", fontSize: 12, fontFamily: "IBM Plex Sans" },
    };
  }

  function pctColor(p) {
    if (p == null) return "#6b778c";
    if (p <= 15) return "#c45c5c";
    if (p <= 30) return "#c4923a";
    return "#3f8f72";
  }

  /** Hero charge ring without ECharts gauge (common builds omit gauge → empty canvas). */
  function renderArc(dom, value, max, name, color) {
    if (!dom) return;
    const prev = charts.get(dom);
    if (prev) {
      prev.dispose();
      charts.delete(dom);
    }
    clear(dom);
    const v = value == null ? null : Number(value);
    const cap = max || 100;
    const pct = v == null || !Number.isFinite(v) ? 0 : Math.max(0, Math.min(1, v / cap));
    const stroke = color || "#b08d57";
    const r = 54;
    const c = 2 * Math.PI * r;
    const arcLen = c * 0.75;
    const dash = arcLen * pct;
    const svgNS = "http://www.w3.org/2000/svg";
    const svg = document.createElementNS(svgNS, "svg");
    svg.setAttribute("viewBox", "0 0 140 120");
    svg.setAttribute("class", "gauge-svg");
    svg.setAttribute("aria-hidden", "true");
    function ring(dasharray, strokeColor, opacity) {
      const circle = document.createElementNS(svgNS, "circle");
      circle.setAttribute("cx", "70");
      circle.setAttribute("cy", "68");
      circle.setAttribute("r", String(r));
      circle.setAttribute("fill", "none");
      circle.setAttribute("stroke", strokeColor);
      circle.setAttribute("stroke-width", "12");
      circle.setAttribute("stroke-linecap", "round");
      circle.setAttribute("stroke-dasharray", dasharray);
      circle.setAttribute("transform", "rotate(135 70 68)");
      if (opacity != null) circle.setAttribute("stroke-opacity", String(opacity));
      svg.appendChild(circle);
    }
    ring(String(arcLen) + " " + String(c), "rgba(196,210,230,0.12)");
    ring(String(dash) + " " + String(c), stroke);
    const readout = el("div", { className: "gauge-readout" }, [
      el("div", {
        className: "gauge-value",
        text: v == null || !Number.isFinite(v) ? "н/д" : String(Math.round(v * 10) / 10),
      }),
      el("div", { className: "gauge-name", text: name || "" }),
    ]);
    dom.appendChild(svg);
    dom.appendChild(readout);
  }

  function kindTag(kind) {
    const map = { measure: "измерение", calc: "расчёт", estimate: "оценка", scenario: "сценарий" };
    return el("span", { className: "kind-tag", text: map[kind] || kind });
  }

  function panel(title, bodyNode) {
    return el("section", { className: "panel" }, [
      el("div", { className: "panel-h" }, [el("h2", { text: title })]),
      bodyNode,
    ]);
  }

  function kpi(label, value, hint, cls) {
    return el("div", { className: "kpi" + (cls ? " " + cls : "") }, [
      el("div", { className: "label", text: label }),
      el("div", { className: "value", text: value == null ? "н/д" : String(value) }),
      hint ? el("div", { className: "hint", text: hint }) : null,
    ]);
  }

  /* ——— what-if (honest, non-causal) ——— */
  function whatIfSeries(values, pointsMeta) {
    if (!state.seriesOn.whatif) return null;
    const hold = state.whatIfHold;
    const opt = metricOpt();
    return values.map((v, i) => {
      if (v == null) return null;
      let out = v;
      if (opt.source === "night" || state.scene === "drain") {
        out = v * state.whatIfNightFactor;
      } else if (opt.field === "avgW" || opt.field === "peakW" || state.scene === "charge" || state.scene === "chargers") {
        const meta = pointsMeta && pointsMeta[i];
        if (meta && meta.hold) out = v * (0.4 + (hold / 100) * 0.6);
        if (state.whatIfCharger !== "all" && meta && meta.type &&
          !String(meta.type).startsWith(state.whatIfCharger.split(" ")[0])) return null;
      } else if (opt.field === "capEst" || state.scene === "health") {
        out = v * (0.97 + (hold - 80) / 500);
      }
      return Math.round(out * 100) / 100;
    });
  }

  function buildLabChart(dom, opts) {
    const {
      labels, values, meta, title, unit, baselineMetric, useBars,
    } = opts;
    const bl = baselineMetric ? baselineFor(state.deviceId === "all" ? primaryDevice().id : state.deviceId, baselineMetric) : null;
    const series = [];
    if (state.seriesOn.primary) {
      series.push({
        name: title,
        type: useBars ? "bar" : "line",
        data: values,
        connectNulls: false,
        showSymbol: !useBars,
        symbolSize: 7,
        lineStyle: { width: 2, color: "#7f9bb8" },
        itemStyle: { color: "#7f9bb8" },
        markArea: bl ? {
          itemStyle: { color: "rgba(63,143,114,0.08)" },
          data: [[{ yAxis: bl.normalBand.low }, { yAxis: bl.normalBand.high }]],
        } : undefined,
      });
    }
    if (state.seriesOn.baseline && bl && bl.longTerm.median != null) {
      series.push({
        name: "baseline",
        type: "line",
        data: labels.map(() => bl.longTerm.median),
        symbol: "none",
        lineStyle: { type: "dashed", width: 1.5, color: "#3f8f72" },
      });
    }
    if (state.seriesOn.compare) {
      const pb = periodB(state.period);
      const shifted = values.map((_, i) => {
        const j = Math.max(0, i - Math.ceil(values.length / 2));
        return values[j];
      });
      series.push({
        name: "сравнение (сдвиг окна ≈ " + pb.from + ")",
        type: "line",
        data: shifted,
        connectNulls: false,
        lineStyle: { width: 1.5, color: "#8f9bb3", type: "dashed" },
        itemStyle: { color: "#8f9bb3" },
      });
    }
    const wi = whatIfSeries(values, meta);
    if (wi) {
      series.push({
        name: "что если",
        type: "line",
        data: wi,
        connectNulls: false,
        lineStyle: { width: 2, color: "#8a7bb8", type: "dotted" },
        itemStyle: { color: "#8a7bb8" },
      });
    }
    chart(dom, {
      tooltip: {
        ...plainTooltip(),
        formatter: (params) => {
          const p = Array.isArray(params) ? params : [params];
          const lines = [String(p[0].axisValueLabel || p[0].name || "")];
          p.forEach((x) => {
            const val = x.data == null ? "пропуск" : x.data + (unit ? " " + unit : "");
            lines.push(x.seriesName + ": " + val);
          });
          return lines.join("\n");
        },
      },
      legend: { data: series.map((s) => s.name), textStyle: { color: "#93a0b4", fontSize: 11 }, top: 0 },
      grid: { left: 44, right: 14, top: 36, bottom: 44 },
      dataZoom: [
        { type: "inside" },
        { type: "slider", height: 16, bottom: 4, borderColor: "#161c26", fillerColor: "rgba(176,141,87,0.25)", textStyle: { color: "#6b778c", fontSize: 9 } },
      ],
      xAxis: { type: "category", data: labels, ...darkAxis(), axisLabel: { fontSize: 9, color: "#6b778c", rotate: labels.length > 8 ? 30 : 0 } },
      yAxis: { type: "value", name: unit || "", nameTextStyle: { color: "#6b778c", fontSize: 10 }, ...darkAxis() },
      series,
    });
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
    const nightMed = M.median(nights.filter((n) => !n.charging && n.ratePctPerHour != null).map((n) => n.ratePctPerHour));
    const fleet = D.devices.filter((d) => matchOwnerDevice(d));

    const focus = el("div", { className: "pill-row" });
    fleet.forEach((d) => {
      const g = liveFor(d.id);
      const chip = el("button", {
        type: "button",
        className: "chip" + (d.id === dev.id ? " active" : ""),
        onClick: () => { state.deviceId = d.id; render(); },
      }, [
        el("span", { className: "swatch", style: "background:" + (ownerById(d.ownerId)?.color || "#888") }),
        txt(d.name + (g && g.pct != null ? " · " + g.pct + "%" : "")),
      ]);
      focus.appendChild(chip);
    });

    const gauge = el("div", { className: "gauge-hero" }, [
      el("div", { className: "gauge-chart", id: "gMain" }),
      el("div", { className: "gauge-meta" }, [
        el("div", { className: "meta-cell" }, [
          el("div", { className: "v", text: live && live.tempC != null ? live.tempC.toFixed(1) + "°" : "н/д" }),
          el("div", { className: "l", text: "Температура" }),
        ]),
        el("div", { className: "meta-cell" }, [
          el("div", { className: "v", text: live && live.charging ? "ЗУ" : "разр." }),
          el("div", { className: "l", text: "Режим" }),
        ]),
        el("div", { className: "meta-cell" }, [
          el("div", { className: "v", text: String(alerts.length) }),
          el("div", { className: "l", text: "Алерты" }),
        ]),
      ]),
    ]);

    const kpis = el("div", { className: "kpi-strip", style: "grid-template-columns:1fr 1fr" }, [
      kpi("Сессии", sessions.length, "устройство · период"),
      kpi("Энергия", mahSum || "—", "мАч · измерение"),
      kpi("Бережность", careMed, "медиана · расчёт"),
      kpi("Ночь", nightMed == null ? "н/д" : nightMed.toFixed(2), "%/ч · оценка", nightMed != null && nightMed > 2.5 ? "warn" : ""),
    ]);

    const alertList = el("div", { className: "list" });
    if (!alerts.length) alertList.appendChild(el("div", { className: "empty", text: "Нет алертов по устройству" }));
    alerts.slice(0, 3).forEach((a) => {
      alertList.appendChild(el("button", {
        type: "button", className: "list-item",
        onClick: () => { state.scene = "alerts"; render(); },
      }, [
        el("span", { className: "badge " + a.level, text: a.level }),
        el("span", null, [
          el("div", { className: "t", text: a.title }),
          el("div", { className: "s", text: a.detected }),
        ]),
        el("span", { className: "r", text: "→" }),
      ]));
    });

    const nightBox = el("div", { className: "chart-box short", id: "cNight" });
    const legend = el("div", { className: "legend-kinds" }, [
      el("span", { className: "measured", text: "факт" }),
      el("span", { className: "baseline", text: "baseline" }),
      state.seriesOn.whatif ? el("span", { className: "scenario", text: "что если" }) : null,
    ]);

    clear(ui.stage);
    ui.stage.appendChild(el("div", { className: "scene-title" }, [
      el("h1", { text: "Обзор · " + dev.name }),
      kindTag("measure"),
    ]));
    ui.stage.appendChild(focus);
    ui.stage.appendChild(el("div", { className: "cluster" }, [
      gauge,
      el("div", { className: "side-stack", style: "display:grid;gap:8px" }, [
        kpis,
        panel("Сигналы", alertList),
      ]),
    ]));
    ui.stage.appendChild(panel("Ночной расход", el("div", null, [legend, nightBox])));

    renderArc(
      document.getElementById("gMain"),
      live ? live.pct : null,
      100,
      live && live.pct != null ? ("% заряд · " + dev.name) : ("заряд · " + dev.name),
      live ? pctColor(live.pct) : "#b08d57"
    );

    const nightRows = nights;
    const labels = nightRows.map((n) => n.date.slice(5));
    const values = nightRows.map((n) => n.ratePctPerHour);
    const meta = nightRows.map((n) => ({ charging: n.charging }));
    buildLabChart(nightBox, {
      labels, values, meta, title: "%/ч", unit: "%/ч", baselineMetric: "nightDrainRate",
    });
  }

  function sceneHealth() {
    const rows = filteredHealth();
    const dev = primaryDevice();
    const h = rows.find((x) => x.deviceId === (state.deviceId !== "all" ? state.deviceId : dev.id)) || rows[0];
    const deviceId = h ? h.deviceId : dev.id;
    const sessions = filteredSessions().filter((s) => s.deviceId === deviceId && s.capEst != null);
    const gauge = el("div", { className: "gauge-hero" }, [
      el("div", { className: "gauge-chart", id: "gSoh" }),
      el("div", { className: "gauge-meta" }, [
        el("div", { className: "meta-cell" }, [
          el("div", { className: "v", text: h && h.capEstMedian != null ? String(Math.round(h.capEstMedian)) : "н/д" }),
          el("div", { className: "l", text: "медиана capEst" }),
        ]),
        el("div", { className: "meta-cell" }, [
          el("div", { className: "v", text: h && h.passportMah != null ? String(h.passportMah) : "н/д" }),
          el("div", { className: "l", text: "паспорт" }),
        ]),
        el("div", { className: "meta-cell" }, [
          el("div", { className: "v", text: h ? h.confidence : "—" }),
          el("div", { className: "l", text: "уверенность" }),
        ]),
      ]),
    ]);
    const note = el("p", {
      style: "margin:0;color:var(--text-dim);font-size:12px;line-height:1.45",
      text: h?.sohNote || "Нет снимка здоровья для фильтра.",
    });
    const note2 = el("p", {
      style: "margin:8px 0 0;font-size:11px;color:var(--text-faint);font-family:var(--mono)",
      text: "SOH = median(capEst)/passport · не поле app · care ≠ SOH",
    });
    const chartBox = el("div", { className: "chart-box", id: "cCap" });
    clear(ui.stage);
    ui.stage.appendChild(el("div", { className: "scene-title" }, [el("h1", { text: "Здоровье аккумулятора" }), kindTag("estimate")]));
    ui.stage.appendChild(el("div", { className: "cluster" }, [
      gauge,
      panel("Пояснение", el("div", null, [note, note2])),
    ]));
    ui.stage.appendChild(panel("capEst по сессиям", chartBox));
    renderArc(document.getElementById("gSoh"), h ? h.sohPct : null, 120, h && h.sohPct != null ? "SOH % · оценка" : "",
      h && h.sohPct != null ? (h.sohPct >= 90 ? "#3f8f72" : h.sohPct >= 80 ? "#c4923a" : "#c45c5c") : "#6b778c");
    buildLabChart(chartBox, {
      labels: sessions.map((s) => parseDay(s.start)),
      values: sessions.map((s) => s.capEst),
      meta: sessions.map((s) => ({ hold: s.hold, type: s.type })),
      title: "capEst", unit: "мАч", baselineMetric: "capEstMedian",
    });
  }

  function sceneCharge() {
    const sessions = filteredSessions();
    const opt = metricOpt();
    const field = opt.source === "night" ? "avgW" : opt.field;
    const chartBox = el("div", { className: "chart-box tall", id: "cCharge" });
    const chips = el("div", { className: "pill-row" });
    METRIC_OPTS.filter((m) => !m.source).forEach((m) => {
      chips.appendChild(el("button", {
        type: "button",
        className: "chip" + (state.metric === m.id ? " active" : ""),
        onClick: () => { state.metric = m.id; render(); },
      }, [txt(m.label)]));
    });
    clear(ui.stage);
    ui.stage.appendChild(el("div", { className: "scene-title" }, [el("h1", { text: "Зарядка" }), kindTag("calc")]));
    ui.stage.appendChild(chips);
    ui.stage.appendChild(el("div", { className: "kpi-strip" }, [
      kpi("Сессий", sessions.length),
      kpi("Активных", sessions.filter(M.isActiveCharge).length),
      kpi("Hold", sessions.filter(isHold).length),
      kpi("Ср. care", M.median(sessions.map((s) => s.care)), "расчёт"),
    ]));
    ui.stage.appendChild(panel("След сессий · lab-режимы", chartBox));
    if (state.seriesOn.whatif) ui.stage.appendChild(whatIfAssumptions());

    buildLabChart(chartBox, {
      labels: sessions.map((s) => {
        const d = deviceById(s.deviceId);
        const tag = d ? (d.name.includes("·") ? d.name.split("·").pop().trim().slice(0, 1) + "·" + d.name.split("·")[0].trim() : d.name) : s.deviceId;
        return parseDay(s.start) + " " + tag;
      }),
      values: sessions.map((s) => s[field] == null ? null : s[field]),
      meta: sessions.map((s) => ({ hold: s.hold, type: s.type })),
      title: field, unit: opt.unit, useBars: field === "peakW" || field === "avgW",
    });
  }

  function sceneDrain() {
    const nights = filteredNights();
    const chartBox = el("div", { className: "chart-box tall", id: "cDrain" });
    clear(ui.stage);
    ui.stage.appendChild(el("div", { className: "scene-title" }, [el("h1", { text: "Разрядка" }), kindTag("estimate")]));
    ui.stage.appendChild(el("div", { className: "kpi-strip" }, [
      kpi("Ночей", nights.length),
      kpi("Пропуски", nights.filter((n) => n.ratePctPerHour == null).length, "null ≠ 0"),
      kpi("На ЗУ", nights.filter((n) => n.charging).length, "не в baseline разряда"),
      kpi("Автономность", "н/д", "planned в app"),
    ]));
    ui.stage.appendChild(panel("Ночной %/ч vs baseline", chartBox));
    if (state.seriesOn.whatif) ui.stage.appendChild(whatIfAssumptions());
    buildLabChart(chartBox, {
      labels: nights.map((n) => n.date.slice(5)),
      values: nights.map((n) => n.ratePctPerHour),
      meta: nights.map((n) => ({ charging: n.charging })),
      title: "%/ч", unit: "%/ч", baselineMetric: "nightDrainRate",
    });
  }

  function sceneTemp() {
    const temps = filteredTemps();
    const sessions = filteredSessions();
    const c1 = el("div", { className: "chart-box", id: "cTemp" });
    const c2 = el("div", { className: "chart-box short", id: "cTSess" });
    clear(ui.stage);
    ui.stage.appendChild(el("div", { className: "scene-title" }, [el("h1", { text: "Температура" }), kindTag("measure")]));
    ui.stage.appendChild(el("div", { className: "kpi-strip" }, [
      kpi("Точек", temps.length),
      kpi("Пропуски", temps.filter((t) => t.tC == null).length),
      kpi("Жёлтый", "≥38°", "палитра app", "warn"),
      kpi("Critical", "≥41° / <0°", "без baseline", "crit"),
    ]));
    ui.stage.appendChild(panel("Ряд температуры", c1));
    ui.stage.appendChild(panel("Tmax сессий", c2));
    chart(c1, {
      tooltip: plainTooltip(),
      grid: { left: 40, right: 12, top: 16, bottom: 28 },
      xAxis: { type: "category", data: temps.map((t) => t.ts.slice(5, 16).replace("T", " ")), axisLabel: { fontSize: 9, color: "#6b778c" } },
      yAxis: { type: "value", ...darkAxis() },
      series: [{
        type: "line", data: temps.map((t) => t.tC), connectNulls: false, showSymbol: true, symbolSize: 7,
        itemStyle: { color: "#7f9bb8" },
        markLine: { silent: true, symbol: "none", data: [
          { yAxis: 38, lineStyle: { type: "dashed", color: "rgba(196,146,58,0.5)" } },
          { yAxis: 41, lineStyle: { type: "dashed", color: "rgba(196,92,92,0.6)" } },
        ] },
      }],
    });
    chart(c2, {
      tooltip: plainTooltip(),
      grid: { left: 40, right: 8, top: 12, bottom: 24 },
      xAxis: { type: "category", data: sessions.map((s) => parseDay(s.start)), axisLabel: { fontSize: 9, color: "#6b778c" } },
      yAxis: { type: "value", ...darkAxis() },
      series: [{ type: "bar", data: sessions.map((s) => s.tmax), itemStyle: { color: "#5b87ad" } }],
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
    const chartBox = el("div", { className: "chart-box", id: "cChg" });
    clear(ui.stage);
    ui.stage.appendChild(el("div", { className: "scene-title" }, [el("h1", { text: "Зарядные устройства" }), kindTag("calc")]));
    ui.stage.appendChild(panel("Сравнение типов ЗУ", chartBox));
    const strip = el("div", { className: "kpi-strip" });
    if (!types.length) strip.appendChild(el("div", { className: "empty", text: "Нет активных сессий" }));
    types.forEach((t) => {
      const x = byType[t];
      strip.appendChild(kpi(t, x.n, "пик " + (M.median(x.peak) ?? "н/д") + " Вт · care " + (M.median(x.care) ?? "н/д")));
    });
    ui.stage.appendChild(strip);
    if (state.seriesOn.whatif) ui.stage.appendChild(whatIfAssumptions());
    chart(chartBox, {
      tooltip: plainTooltip(),
      legend: { data: ["сессии", "мед. пик Вт"], textStyle: { color: "#93a0b4", fontSize: 11 } },
      grid: { left: 40, right: 40, top: 36, bottom: 48 },
      xAxis: { type: "category", data: types, axisLabel: { fontSize: 10, color: "#93a0b4", interval: 0, rotate: types.length > 2 ? 20 : 0 } },
      yAxis: [{ type: "value", ...darkAxis() }, { type: "value", ...darkAxis() }],
      series: [
        { name: "сессии", type: "bar", data: types.map((t) => byType[t].n), itemStyle: { color: "rgba(176,141,87,0.7)" } },
        { name: "мед. пик Вт", type: "line", yAxisIndex: 1, data: types.map((t) => M.median(byType[t].peak)), lineStyle: { color: "#7f9bb8" }, itemStyle: { color: "#7f9bb8" } },
      ],
    });
  }

  function sceneCompare() {
    const a = filteredSessions(state.period);
    const pb = periodB(state.period);
    const b = filteredSessions(pb);
    const field = metricOpt().source === "night" ? null : metricOpt().field;
    const valA = field
      ? M.median(a.map((s) => s[field]).filter((v) => v != null))
      : M.median(filteredNights(state.period).filter((n) => n.ratePctPerHour != null).map((n) => n.ratePctPerHour));
    const valB = field
      ? M.median(b.map((s) => s[field]).filter((v) => v != null))
      : M.median(filteredNights(pb).filter((n) => n.ratePctPerHour != null).map((n) => n.ratePctPerHour));
    const chartBox = el("div", { className: "chart-box tall", id: "cCmp" });
    clear(ui.stage);
    ui.stage.appendChild(el("div", { className: "scene-title" }, [el("h1", { text: "Сравнение периодов" }), kindTag("calc")]));
    ui.stage.appendChild(el("div", { className: "kpi-strip" }, [
      kpi("Период A", valA == null ? "н/д" : Math.round(valA * 100) / 100, state.period.from + " → " + state.period.to, "ok"),
      kpi("Период B", valB == null ? "н/д" : Math.round(valB * 100) / 100, pb.from + " → " + pb.to),
      kpi("Сессий A/B", a.length + "/" + b.length),
      kpi("Метрика", metricOpt().label, "", ""),
    ]));
    ui.stage.appendChild(panel("A vs B по дням окна", chartBox));
    ui.stage.appendChild(el("p", {
      style: "margin:0;font-size:11px;color:var(--text-faint)",
      text: "B — предыдущее окно той же длины. Lab → Cmp включает сдвинутый ряд на других сценах.",
    }));

    const daysA = enumerateDays(state.period);
    const seriesA = daysA.map((d) => {
      if (field) return M.median(a.filter((s) => parseDay(s.start) === d).map((s) => s[field]).filter((v) => v != null));
      return M.median(filteredNights(state.period).filter((n) => n.date === d && n.ratePctPerHour != null).map((n) => n.ratePctPerHour));
    });
    const seriesB = daysA.map((_, i) => {
      const daysB = enumerateDays(pb);
      const d = daysB[i];
      if (!d) return null;
      if (field) return M.median(b.filter((s) => parseDay(s.start) === d).map((s) => s[field]).filter((v) => v != null));
      return M.median(filteredNights(pb).filter((n) => n.date === d && n.ratePctPerHour != null).map((n) => n.ratePctPerHour));
    });
    chart(chartBox, {
      tooltip: plainTooltip(),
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
    const list = el("div", { className: "list" });
    if (!calIssues.length) list.appendChild(el("div", { className: "empty", text: "Нет аномалий калибровки в фильтре" }));
    calIssues.forEach((s) => {
      list.appendChild(el("div", { className: "list-item" }, [
        el("span", { className: "badge warning", text: "cal" }),
        el("span", null, [
          el("div", { className: "t", text: (deviceById(s.deviceId)?.name || "") + " · " + parseDay(s.start) }),
          el("div", { className: "s", text: s.cal || "" }),
        ]),
        el("span", { className: "r", text: "" }),
      ]));
    });
    const qlist = el("div", { className: "list" });
    D.devices.filter((d) => matchOwnerDevice(d)).forEach((d) => {
      qlist.appendChild(el("div", { className: "list-item" }, [
        el("span", { className: "badge " + (d.quality.calStable ? "info" : "warning"), text: d.quality.calStable ? "stable" : "warn" }),
        el("span", null, [
          el("div", { className: "t", text: d.name + " · " + d.cal.text }),
          el("div", { className: "s", text: d.quality.note || "без замечаний" }),
        ]),
        el("span", { className: "r", text: ownerById(d.ownerId)?.letter || "" }),
      ]));
    });
    clear(ui.stage);
    ui.stage.appendChild(el("div", { className: "scene-title" }, [el("h1", { text: "Диагностика" }), kindTag("calc")]));
    ui.stage.appendChild(el("div", { className: "kpi-strip" }, [
      kpi("Калибровка", calIssues.length, "сессий с откл.", calIssues.length ? "warn" : "ok"),
      kpi("Пропуски полей", gaps.length),
      kpi("Версии", [...new Set(sessions.map((s) => s.ver))].join(", ") || "—"),
    ]));
    ui.stage.appendChild(panel("Заметки калибровки", list));
    ui.stage.appendChild(panel("Качество устройств", qlist));
  }

  function sceneAlerts() {
    const alerts = filteredAlerts();
    const list = el("div", { className: "list", style: "max-height:none" });
    const detail = el("div", { className: "panel", hidden: true, id: "alertDetail" });
    if (!alerts.length) list.appendChild(el("div", { className: "empty", text: "Нет алертов" }));
    alerts.forEach((a) => {
      list.appendChild(el("button", {
        type: "button", className: "list-item", style: "grid-template-columns:auto 1fr",
        onClick: () => {
          detail.hidden = false;
          clear(detail);
          detail.appendChild(el("div", { className: "panel-h" }, [el("h2", { text: "Разбор" })]));
          detail.appendChild(el("p", { style: "margin:0 0 8px;font-size:13px", text: a.title }));
          const mono = el("div", { style: "font-family:var(--mono);font-size:11px;color:var(--text-dim);display:grid;gap:4px" });
          [
            "обнаружено: " + a.detected,
            "сравнение: " + a.comparedTo,
            "отклонение: " + a.deviation,
            "длительность: " + a.duration + " · n=" + a.sampleSize + " · conf=" + a.confidence,
          ].forEach((line) => mono.appendChild(el("div", { text: line })));
          detail.appendChild(mono);
          const ul = el("ul", { style: "margin:10px 0 0;padding-left:18px;color:var(--text-dim);font-size:12px" });
          (a.actions || []).forEach((x) => ul.appendChild(el("li", { text: x })));
          detail.appendChild(ul);
        },
      }, [
        el("span", { className: "badge " + a.level, text: a.level }),
        el("span", null, [
          el("div", { className: "t", text: a.title }),
          el("div", { className: "s", text: (deviceById(a.deviceId)?.name || "") + " · " + parseDay(a.ts) + " · " + a.detected }),
        ]),
      ]));
    });
    clear(ui.stage);
    ui.stage.appendChild(el("div", { className: "scene-title" }, [el("h1", { text: "Алерты" }), kindTag("calc")]));
    ui.stage.appendChild(list);
    ui.stage.appendChild(detail);
  }

  function sceneChronicle() {
    const events = [];
    filteredSessions().forEach((s) => {
      events.push({
        id: "ev-" + s.id, kind: "charge", sort: new Date(s.start).getTime(),
        title: "Зарядка · " + (deviceById(s.deviceId)?.name || s.deviceId),
        time: s.start,
        body: s.pct0 + "→" + s.pct1 + "% · " + s.type + (s.mah == null ? " · мАч н/д" : " · " + s.mah + " мАч"),
        tags: [
          { text: "измерение" },
          s.capEst != null ? { text: "capEst " + s.capEst, cls: "estimate" } : null,
          s.hold ? { text: "hold" } : null,
          s.gapReason ? { text: "пропуск поля", cls: "gap" } : null,
        ].filter(Boolean),
      });
    });
    filteredNights().forEach((n) => {
      const isGap = n.ratePctPerHour == null;
      events.push({
        id: "ev-" + n.id, kind: isGap ? "gap" : "night",
        sort: new Date(n.date + "T23:00:00+03:00").getTime(),
        title: (isGap ? "Пропуск ночи · " : "Ночь · ") + (deviceById(n.deviceId)?.name || ""),
        time: n.date,
        body: isGap ? (n.gapReason || "нет измерения") : (n.ratePctPerHour + " %/ч" + (n.charging ? " · на ЗУ" : "")),
        tags: [isGap ? { text: "пропуск", cls: "gap" } : { text: "расчёт" }],
      });
    });
    filteredAlerts().forEach((a) => {
      events.push({
        id: "ev-" + a.id, kind: "alert", sort: new Date(a.ts).getTime(),
        title: a.title, time: a.ts, body: a.detected,
        tags: [{ text: a.level }, { text: "алерт" }],
      });
    });
    events.sort((a, b) => b.sort - a.sort);

    const bl = baselineFor(state.deviceId === "all" ? primaryDevice().id : state.deviceId, "nightDrainRate");
    const timeline = el("div", { className: "timeline" });
    timeline.appendChild(el("div", {
      className: "corridor-hint",
      text: bl
        ? "Коридор нормы ночи: " + bl.normalBand.low + "–" + bl.normalBand.high + " %/ч (long-term median " + bl.longTerm.median + ")"
        : "Хроника опциональна (из концепции «Нить»). Baseline ночи для текущего фильтра не найден.",
    }));
    if (!events.length) timeline.appendChild(el("div", { className: "empty", text: "Нет событий" }));
    events.forEach((e) => {
      const tags = el("div", { className: "event-tags" });
      e.tags.forEach((t) => tags.appendChild(el("span", { className: "tag-chip" + (t.cls ? " " + t.cls : ""), text: t.text })));
      timeline.appendChild(el("button", { type: "button", className: "event", dataset: { kind: e.kind } }, [
        el("div", { className: "event-top" }, [
          el("span", { className: "event-title", text: e.title }),
          el("span", { className: "event-time", text: parseDay(e.time) }),
        ]),
        el("div", { className: "event-body", text: e.body }),
        tags,
      ]));
    });

    clear(ui.stage);
    ui.stage.appendChild(el("div", { className: "scene-title" }, [
      el("h1", { text: "Хроника" }),
      kindTag("measure"),
    ]));
    ui.stage.appendChild(el("p", {
      style: "margin:0;font-size:12px;color:var(--text-dim)",
      text: "Опциональный слой из концепции B «Нить»: зарядки, ночи, пропуски и алерты на одной оси. Не заменяет приборный обзор.",
    }));
    ui.stage.appendChild(panel("Поток событий", timeline));
  }

  function whatIfAssumptions() {
    return el("section", { className: "assume-box" }, [
      el("div", { text: "Σ? сценарий · не факт и не прогноз срока службы" }),
      el("div", { text: "hold " + state.whatIfHold + "% · ночь ×" + state.whatIfNightFactor + " · ЗУ " + state.whatIfCharger }),
      el("div", {
        className: "note",
        text: "Допущения: масштаб прошлого ряда; hold снижает «эффективную» мощность только у сессий с удержанием порога; множитель ночи линеен. Границы: малые n и сбитая калибровка увеличивают неопределённость. Без причинных заявлений.",
      }),
      el("button", {
        type: "button", className: "chip", style: "margin-top:8px",
        onClick: () => openSheet("whatif"),
      }, [txt("Настроить Σ?")]),
    ]);
  }

  /* ——— dock / sheets ——— */
  function renderDock() {
    clear(ui.dock);
    PRIMARY_DOCK.forEach((s) => {
      const current = s.id === "more"
        ? MORE_SCENES.some((m) => m.id === state.scene)
        : state.scene === s.id;
      ui.dock.appendChild(el("button", {
        type: "button",
        className: "dock-btn",
        dataset: { scene: s.id },
        "aria-current": current ? "page" : "false",
        onClick: () => {
          if (s.id === "more") openSheet("more");
          else { state.scene = s.id; render(); }
        },
      }, [
        el("span", { className: "ico", "aria-hidden": "true", text: s.ico }),
        el("span", { className: "lbl", text: s.label }),
      ]));
    });
  }

  function syncLabBar() {
    const show = ["overview", "health", "charge", "drain", "chargers", "compare"].includes(state.scene);
    ui.labBar.hidden = !show;
    ui.btnLab.setAttribute("aria-expanded", show && !ui.labBar.hidden ? "true" : "false");
    ui.labBar.querySelectorAll("[data-lab]").forEach((btn) => {
      const key = btn.getAttribute("data-lab");
      const map = { primary: "primary", baseline: "baseline", compare: "compare", whatif: "whatif" };
      btn.setAttribute("aria-pressed", String(!!state.seriesOn[map[key]]));
    });
  }

  function openSheet(kind) {
    state.sheetKind = kind;
    ui.sheet.hidden = false;
    ui.backdrop.hidden = false;
    clear(ui.sheetBody);
    clear(ui.sheetFoot);
    if (kind === "filters") paintFilters();
    else if (kind === "more") paintMore();
    else if (kind === "whatif") paintWhatIf();
  }

  function closeSheet() {
    ui.sheet.hidden = true;
    ui.backdrop.hidden = true;
    state.sheetKind = null;
  }

  function paintMore() {
    ui.sheetTitle.textContent = "Ещё сценарии";
    const grid = el("div", { className: "more-grid" });
    MORE_SCENES.forEach((s) => {
      grid.appendChild(el("button", {
        type: "button", className: "more-item",
        onClick: () => { state.scene = s.id; closeSheet(); render(); },
      }, [txt(s.label), txt(state.scene === s.id ? "●" : "")]));
    });
    ui.sheetBody.appendChild(grid);
    ui.sheetBody.appendChild(el("p", {
      style: "margin:0;font-size:11px;color:var(--text-faint)",
      text: "На узком Fold основные 4 сценария в dock; остальные здесь — без горизонтального скролла dock.",
    }));
  }

  function paintFilters() {
    ui.sheetTitle.textContent = "Фильтры";
    const d = state.draft = {
      ownerId: state.ownerId,
      deviceId: state.deviceId,
      period: { ...state.period },
      metric: state.metric,
      chargerType: state.chargerType,
      mode: state.mode,
    };
    function rebuild() {
      clear(ui.sheetBody);
      const devices = D.devices.filter((dev) => d.ownerId === "all" || dev.ownerId === d.ownerId);

      const ownerSeg = el("div", { className: "seg" });
      [["all", "Все"]].concat(D.owners.map((o) => [o.id, o.name])).forEach(([v, label]) => {
        ownerSeg.appendChild(el("button", {
          type: "button", "aria-pressed": String(d.ownerId === v),
          onClick: () => {
            d.ownerId = v;
            if (d.deviceId !== "all") {
              const dev = deviceById(d.deviceId);
              if (dev && v !== "all" && dev.ownerId !== v) d.deviceId = "all";
            }
            rebuild();
          },
        }, [txt(label)]));
      });

      const devSeg = el("div", { className: "seg" });
      [["all", "Все"]].concat(devices.map((dev) => [dev.id, dev.name])).forEach(([v, label]) => {
        devSeg.appendChild(el("button", {
          type: "button", "aria-pressed": String(d.deviceId === v),
          onClick: () => { d.deviceId = v; rebuild(); },
        }, [txt(label)]));
      });

      const periodSeg = el("div", { className: "seg" });
      [
        ["full", "05–12.12", D.filterDefaults.period],
        ["late", "09–12.12", { from: "2026-12-09", to: "2026-12-12" }],
        ["mid", "07–09.12", { from: "2026-12-07", to: "2026-12-09" }],
      ].forEach(([key, label, p]) => {
        periodSeg.appendChild(el("button", {
          type: "button",
          "aria-pressed": String(d.period.from === p.from && d.period.to === p.to),
          onClick: () => { d.period = { ...p }; rebuild(); },
        }, [txt(label)]));
      });

      const metricSel = el("select", { id: "fMetric" });
      METRIC_OPTS.forEach((m) => {
        const o = el("option", { value: m.id, text: m.label });
        if (d.metric === m.id) o.selected = true;
        metricSel.appendChild(o);
      });

      const chgSel = el("select", { id: "fCharger" });
      chgSel.appendChild(el("option", { value: "all", text: "Все" }));
      D.chargers.forEach((c) => {
        const o = el("option", { value: c.label, text: c.label });
        if (d.chargerType === c.label) o.selected = true;
        chgSel.appendChild(o);
      });

      const modeSel = el("select", { id: "fMode" });
      [
        ["all", "Все режимы"],
        ["active", "Активная зарядка"],
        ["hold", "Удержание порога"],
      ].forEach(([v, label]) => {
        const o = el("option", { value: v, text: label });
        if (d.mode === v) o.selected = true;
        modeSel.appendChild(o);
      });

      ui.sheetBody.appendChild(el("div", { className: "field" }, [el("label", { text: "Владелец" }), ownerSeg]));
      ui.sheetBody.appendChild(el("div", { className: "field" }, [el("label", { text: "Устройство" }), devSeg]));
      ui.sheetBody.appendChild(el("div", { className: "field" }, [el("label", { text: "Период" }), periodSeg]));
      ui.sheetBody.appendChild(el("div", { className: "field" }, [
        el("label", { text: "Сценарий" }),
        el("p", { style: "margin:0;color:var(--text-faint);font-size:12px", text: "Текущий: " + sceneLabel(state.scene) + " (dock / Ещё)" }),
      ]));
      ui.sheetBody.appendChild(el("div", { className: "field" }, [el("label", { text: "Метрика" }), metricSel]));
      ui.sheetBody.appendChild(el("div", { className: "field" }, [el("label", { text: "Зарядное устройство" }), chgSel]));
      ui.sheetBody.appendChild(el("div", { className: "field" }, [el("label", { text: "Режим эксплуатации" }), modeSel]));
    }
    rebuild();
    clear(ui.sheetFoot);
    ui.sheetFoot.appendChild(el("button", {
      type: "button", className: "text-btn", style: "margin-bottom:8px",
      onClick: () => {
        state.draft = {
          ownerId: "all", deviceId: "all", period: { ...D.filterDefaults.period },
          metric: "session.avgW", chargerType: "all", mode: "all",
        };
        paintFilters();
      },
    }, [txt("Сброс")]));
    ui.sheetFoot.appendChild(el("button", {
      type: "button", className: "primary-btn",
      onClick: () => {
        const d2 = state.draft;
        state.ownerId = d2.ownerId;
        state.deviceId = d2.deviceId;
        state.period = { ...d2.period };
        state.metric = document.getElementById("fMetric").value;
        state.chargerType = document.getElementById("fCharger").value;
        state.mode = document.getElementById("fMode").value;
        closeSheet();
        render();
        toast("Фильтры применены");
      },
    }, [txt("Применить")]));
  }

  function paintWhatIf() {
    ui.sheetTitle.textContent = "Что, если?";
    clear(ui.sheetBody);
    ui.sheetBody.appendChild(el("p", {
      style: "margin:0;font-size:12px;color:var(--text-dim)",
      text: "Сценарий отделён от фактов. Фиолетовый/пунктирный ряд на графике — гипотеза, не измерение.",
    }));

    const hold = el("input", { type: "range", min: "80", max: "100", step: "5", value: String(state.whatIfHold) });
    const holdOut = el("div", { style: "font-family:var(--mono);font-size:12px", text: state.whatIfHold + "%" });
    hold.addEventListener("input", () => {
      state.whatIfHold = Number(hold.value);
      holdOut.textContent = state.whatIfHold + "%";
      state.seriesOn.whatif = true;
    });

    const night = el("input", { type: "range", min: "5", max: "20", step: "1", value: String(Math.round(state.whatIfNightFactor * 10)) });
    const nightOut = el("div", { style: "font-family:var(--mono);font-size:12px", text: "×" + state.whatIfNightFactor });
    night.addEventListener("input", () => {
      state.whatIfNightFactor = Number(night.value) / 10;
      nightOut.textContent = "×" + state.whatIfNightFactor;
      state.seriesOn.whatif = true;
    });

    const chg = el("select");
    [["all", "Любой тип ЗУ"], ["провод (сеть)", "провод (сеть)"], ["беспроводная", "беспроводная"]].forEach(([v, t]) => {
      const o = el("option", { value: v, text: t });
      if (state.whatIfCharger === v) o.selected = true;
      chg.appendChild(o);
    });
    chg.addEventListener("change", () => {
      state.whatIfCharger = chg.value;
      state.seriesOn.whatif = true;
    });

    const on = el("input", { type: "checkbox", checked: state.seriesOn.whatif, id: "wiOn" });
    on.addEventListener("change", () => { state.seriesOn.whatif = on.checked; });

    ui.sheetBody.appendChild(el("div", { className: "field" }, [el("label", { text: "Порог удержания (гипотеза)" }), hold, holdOut]));
    ui.sheetBody.appendChild(el("div", { className: "field" }, [el("label", { text: "Множитель ночного расхода" }), night, nightOut]));
    ui.sheetBody.appendChild(el("div", { className: "field" }, [el("label", { text: "Тип ЗУ в гипотезе" }), chg]));
    ui.sheetBody.appendChild(el("label", { style: "display:flex;gap:8px;align-items:center;min-height:44px" }, [
      on, txt(" Включить ряд «что если»"),
    ]));
    ui.sheetBody.appendChild(el("div", { className: "assume-box" }, [
      el("div", { text: "Неопределённость растёт при нестабильной калибровке и малых n." }),
      el("div", { className: "note", text: "Не используйте сценарий как причинный вывод или прогноз срока службы." }),
    ]));

    clear(ui.sheetFoot);
    ui.sheetFoot.appendChild(el("button", {
      type: "button", className: "primary-btn",
      onClick: () => { closeSheet(); render(); toast(state.seriesOn.whatif ? "Σ? включён" : "Σ? выключен"); },
    }, [txt("Применить к холсту")]));
  }

  function render() {
    disposeCharts();
    ui.provenance.textContent = D.provenance.label + " · " + D.provenance.kind + " · " + D.provenance.generatedAt +
      (state.seriesOn.compare ? " · Cmp" : "") + (state.seriesOn.whatif ? " · Σ?" : "");
    ui.filterDot.hidden = !filtersActive();
    renderDock();
    syncLabBar();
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
      chronicle: sceneChronicle,
    };
    (map[state.scene] || sceneOverview)();
    requestAnimationFrame(() => charts.forEach((c) => c.resize()));
  }

  /* ——— wire chrome ——— */
  ui.btnFilters.addEventListener("click", () => openSheet("filters"));
  ui.btnLab.addEventListener("click", () => {
    if (ui.labBar.hidden) {
      if (!["overview", "health", "charge", "drain", "chargers", "compare"].includes(state.scene)) {
        state.scene = "charge";
      }
      render();
    } else {
      ui.labBar.hidden = true;
      ui.btnLab.setAttribute("aria-expanded", "false");
    }
  });
  ui.btnSheetClose.addEventListener("click", closeSheet);
  ui.backdrop.addEventListener("click", closeSheet);
  ui.labBar.querySelectorAll("[data-lab]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const key = btn.getAttribute("data-lab");
      if (key === "whatif") {
        if (!state.seriesOn.whatif) openSheet("whatif");
        else { state.seriesOn.whatif = false; render(); }
        return;
      }
      if (key === "compare") {
        state.seriesOn.compare = !state.seriesOn.compare;
        if (state.seriesOn.compare && state.scene !== "compare") { /* keep scene, overlay compare series */ }
        render();
        return;
      }
      state.seriesOn[key] = !state.seriesOn[key];
      render();
    });
  });
  window.addEventListener("resize", () => charts.forEach((c) => c.resize()));

  render();
})();
