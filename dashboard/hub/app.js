/**
 * Battery Hub — Guru hub-and-spoke + capEst/SOH, TrendLabel polarity, ContextChip, multi-device.
 * Shared metrics/demo без правок формул. Без CDN. Без innerHTML с данными.
 */
(function () {
  "use strict";

  const D = window.BatteryDemoData;
  const M = window.BatteryMetrics;
  const H = window.BatteryHubSeries;
  if (!D || !M || !H || !window.echarts) {
    document.body.textContent = "Не загружены shared/metrics, demo-data, hub-series или vendor/echarts.";
    return;
  }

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
      (Array.isArray(kids) ? kids : [kids]).forEach((c) => {
        if (c == null || c === false) return;
        node.appendChild(typeof c === "string" ? document.createTextNode(c) : c);
      });
    }
    return node;
  }
  function clear(node) { while (node.firstChild) node.removeChild(node.firstChild); }
  function txt(s) { return document.createTextNode(s == null ? "" : String(s)); }

  const DOCK = [
    { id: "hub", label: "Обзор", ico: "%" },
    { id: "health", label: "Здоровье", ico: "◎" },
    { id: "session", label: "Сеанс", ico: "◷" },
    { id: "signals", label: "Сигналы", ico: "!" },
    { id: "more", label: "Ещё", ico: "···" },
  ];
  const MORE = [
    { id: "battery", label: "Инфо о батарее" },
    { id: "temp", label: "Температура" },
    { id: "current", label: "Эл. ток" },
    { id: "summary", label: "Сводка" },
    { id: "devices", label: "Устройства" },
  ];
  const VIEW_TITLES = {
    hub: "Battery Hub",
    health: "Здоровье",
    session: "Текущий сеанс",
    signals: "Сигналы",
    battery: "Информация о батарее",
    temp: "Температура",
    current: "Электрический ток",
    summary: "Сводка периода",
    devices: "Парк устройств",
  };

  const POLARITY = {
    soh: "higher_better",
    capEst: "higher_better",
    night: "lower_better",
    temp: "lower_better",
    care: "higher_better",
    score: "higher_better",
    drainRate: "lower_better",
  };

  const state = {
    view: "hub",
    deviceId: "dev_fold_a",
    ownerId: "all",
    tempHours: 24,
    currentHours: 6,
    sessionMode: "discharge",
    summaryMode: "week",
    tLow: 5,
    tHigh: 41,
    sheetKind: null,
  };

  const ui = {
    stage: document.getElementById("stage"),
    dock: document.getElementById("dock"),
    provenance: document.getElementById("provenance"),
    contextBar: document.getElementById("contextBar"),
    topTitle: document.getElementById("topTitle"),
    btnBack: document.getElementById("btnBack"),
    btnFilters: document.getElementById("btnFilters"),
    btnDevices: document.getElementById("btnDevices"),
    filterDot: document.getElementById("filterDot"),
    sheet: document.getElementById("sheet"),
    backdrop: document.getElementById("sheetBackdrop"),
    sheetTitle: document.getElementById("sheetTitle"),
    sheetBody: document.getElementById("sheetBody"),
    sheetFoot: document.getElementById("sheetFoot"),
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

  function deviceById(id) { return D.devices.find((d) => d.id === id); }
  function ownerById(id) { return D.owners.find((o) => o.id === id); }
  function liveFor(id) { return D.liveGauges.find((g) => g.deviceId === id) || null; }
  function healthFor(id) { return D.healthSnapshots.find((h) => h.deviceId === id) || null; }

  function currentDevice() {
    return deviceById(state.deviceId) || D.devices[0];
  }

  function devicesForFilter() {
    return D.devices.filter((d) => state.ownerId === "all" || d.ownerId === state.ownerId);
  }

  function ctxParts(dev) {
    const d = dev || currentDevice();
    return {
      owner: H.ownerName(d.ownerId),
      device: H.displayName(d),
      ownerColor: (ownerById(d.ownerId) || {}).color || "#5b8def",
      deviceKey: d.deviceKey,
    };
  }

  function contextChip(extra) {
    const c = ctxParts();
    return el("span", { className: "context-chip", title: "deviceKey " + c.deviceKey }, [
      el("span", { className: "dot", style: "background:" + c.ownerColor }),
      txt(c.owner + " · " + c.device + (extra ? " · " + extra : "")),
    ]);
  }

  /**
   * TrendLabel §4.4: owner · device · metric · Δ · period · baseline · polarity · confidence
   */
  function trendLabel(opts) {
    const c = ctxParts();
    const {
      metric, value, unit, delta, period, baseline, polarity, confidence, n,
    } = opts;
    const pol = polarity || "neutral";
    let cls = "neutral";
    let arrow = "→";
    if (delta == null || confidence === "low" || confidence === "none" || (n != null && n < 2)) {
      cls = "muted";
      arrow = "·";
    } else if (delta === 0) {
      cls = "neutral";
      arrow = "→";
    } else if (pol === "higher_better") {
      cls = delta > 0 ? "good" : "bad";
      arrow = delta > 0 ? "↑" : "↓";
    } else if (pol === "lower_better") {
      cls = delta < 0 ? "good" : "bad";
      arrow = delta > 0 ? "↑" : "↓";
    } else {
      cls = "neutral";
      arrow = delta > 0 ? "↑" : "↓";
    }
    const deltaTxt = delta == null
      ? "н/д"
      : arrow + " " + (delta > 0 ? "+" : "") + delta + (unit ? " " + unit : "");
    const line = [
      c.owner,
      c.device,
      metric + (value != null ? " " + value + (unit && metric.indexOf(unit) < 0 ? " " + unit : "") : ""),
      deltaTxt,
      period || "",
      baseline ? "vs " + baseline : "",
      n != null ? "n=" + n : "",
      confidence || "",
    ].filter(Boolean).join(" · ");
    return el("div", { className: "trend", title: line }, [
      el("span", { className: "delta " + cls, text: deltaTxt }),
      el("span", { className: "meta", text: line }),
    ]);
  }

  function qualityBadge(h) {
    if (!h || h.sampleSize === 0 || h.confidence === "none") {
      return el("span", { className: "quality-badge learning", text: "Learning" });
    }
    if (h.sohPct == null) {
      return el("span", { className: "quality-badge approximate", text: "Approximate" });
    }
    if (h.confidence === "low") {
      return el("span", { className: "quality-badge approximate", text: "Approximate" });
    }
    if (h.confidence === "medium") {
      return el("span", { className: "quality-badge estimated", text: "Estimated" });
    }
    return el("span", { className: "quality-badge verified", text: "Verified" });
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

  function plainTooltip() {
    return {
      trigger: "axis",
      renderMode: "richText",
      backgroundColor: "rgba(20,20,24,0.95)",
      borderColor: "rgba(255,255,255,0.12)",
      textStyle: { color: "#f2f4f8", fontSize: 11, fontFamily: "IBM Plex Sans" },
    };
  }

  function darkAxis() {
    return {
      axisLine: { lineStyle: { color: "rgba(255,255,255,0.12)" } },
      axisLabel: { color: "#6f7785", fontSize: 9, fontFamily: "IBM Plex Mono" },
      splitLine: { lineStyle: { color: "rgba(255,255,255,0.06)" } },
    };
  }

  function pctColor(p) {
    if (p == null) return "#6f7785";
    if (p <= 15) return "#e05a5a";
    if (p <= 30) return "#e0a04a";
    return "#5b8def";
  }

  function renderRing(dom, value) {
    const v = value == null ? null : value;
    chart(dom, {
      series: [{
        type: "gauge", startAngle: 210, endAngle: -30, min: 0, max: 100,
        radius: "100%", center: ["50%", "55%"], pointer: { show: false },
        progress: { show: true, width: 10, itemStyle: { color: pctColor(v) } },
        axisLine: { lineStyle: { width: 10, color: [[1, "rgba(255,255,255,0.08)"]] } },
        axisTick: { show: false }, splitLine: { show: false }, axisLabel: { show: false },
        anchor: { show: false },
        detail: {
          formatter: () => (v == null ? "н/д" : Math.round(v) + "%"),
          color: "#f2f4f8", fontSize: 18, fontFamily: "IBM Plex Mono", fontWeight: 650,
          offsetCenter: [0, "8%"],
        },
        data: [{ value: v == null ? 0 : v }],
      }],
    });
  }

  function sparkLine(dom, values, color) {
    chart(dom, {
      grid: { left: 0, right: 0, top: 4, bottom: 0 },
      xAxis: { type: "category", show: false, data: values.map((_, i) => i) },
      yAxis: { type: "value", show: false, scale: true },
      series: [{
        type: "line", data: values, connectNulls: false, symbol: "none",
        lineStyle: { width: 1.5, color: color || "#5b8def" },
        areaStyle: { color: color || "#5b8def", opacity: 0.12 },
      }],
    });
  }

  function fmtDur(sec) {
    if (sec == null) return "н/д";
    if (sec < 60) return sec + "с";
    const m = Math.floor(sec / 60);
    const s = sec % 60;
    if (m < 60) return m + "мин" + (s ? " " + s + "с" : "");
    const h = Math.floor(m / 60);
    return h + "ч " + (m % 60) + "мин";
  }

  function etaFromLive(dev, live) {
    if (!live || live.pct == null) return { total: "н/д", screenOn: "н/д", screenOff: "н/д" };
    if (live.charging) return { total: "на ЗУ", screenOn: "—", screenOff: "—" };
    const nights = D.nightDrain.filter((n) => n.deviceId === dev.id && n.ratePctPerHour != null && !n.charging);
    const rate = nights.length
      ? nights.map((n) => n.ratePctPerHour).reduce((a, b) => a + b, 0) / nights.length
      : 1.8;
    const screenRate = rate * 3.2;
    const offRate = Math.max(0.4, rate * 0.55);
    const hours = (r) => (r > 0 ? live.pct / r : null);
    const f = (h) => {
      if (h == null) return "н/д";
      const hh = Math.floor(h);
      const mm = Math.round((h - hh) * 60);
      return hh + "ч " + mm + "мин";
    };
    return { total: f(hours(rate * 1.4)), screenOn: f(hours(screenRate)), screenOff: f(hours(offRate)) };
  }

  /* ——— charts for detail views ——— */
  function chartBatteryPct(dom, rows) {
    chart(dom, {
      tooltip: {
        ...plainTooltip(),
        formatter: (params) => {
          const p = Array.isArray(params) ? params[0] : params;
          return p.name + "\n" + (p.data == null ? "пропуск" : p.data + " %");
        },
      },
      grid: { left: 36, right: 10, top: 16, bottom: 28 },
      xAxis: {
        type: "category",
        data: rows.map((r) => r.label),
        ...darkAxis(),
        axisLabel: { interval: Math.max(0, Math.floor(rows.length / 6) - 1), color: "#6f7785", fontSize: 9 },
      },
      yAxis: { type: "value", min: 0, max: 100, ...darkAxis() },
      series: [{
        type: "line",
        data: rows.map((r) => r.pct),
        connectNulls: false,
        symbol: "none",
        lineStyle: { width: 2, color: "#5b8def" },
        areaStyle: {
          color: {
            type: "linear", x: 0, y: 0, x2: 0, y2: 1,
            colorStops: [
              { offset: 0, color: "rgba(91,141,239,0.35)" },
              { offset: 1, color: "rgba(91,141,239,0.02)" },
            ],
          },
        },
        markArea: {
          itemStyle: { color: "rgba(61,207,142,0.12)" },
          data: rows.reduce((acc, r, i) => {
            if (r.charging && (i === 0 || !rows[i - 1].charging)) {
              let j = i;
              while (j < rows.length && rows[j].charging) j++;
              acc.push([{ xAxis: rows[i].label }, { xAxis: rows[j - 1].label }]);
            }
            return acc;
          }, []),
        },
      }],
    });
  }

  function chartLanes(dom, rows) {
    const cats = ["Экран", "Awake", "Сон", "ЗУ", "Hold"];
    const mk = (pred, y) => rows.map((r, i) => (pred(r) ? [i, y, i + 1, y + 0.8] : null)).filter(Boolean);
    chart(dom, {
      tooltip: { show: false },
      grid: { left: 48, right: 8, top: 4, bottom: 4 },
      xAxis: { type: "value", min: 0, max: rows.length, show: false },
      yAxis: {
        type: "category", data: cats, ...darkAxis(),
        axisLabel: { fontSize: 9, color: "#6f7785" },
      },
      series: [
        { type: "custom", name: "Экран", renderItem: laneRender("#7aa2ff"), data: mk((r) => r.screenOn, 0), encode: { x: [0, 2], y: 1 } },
        { type: "custom", name: "Awake", renderItem: laneRender("#555c68"), data: mk((r) => r.awake && !r.screenOn, 1), encode: { x: [0, 2], y: 1 } },
        { type: "custom", name: "Сон", renderItem: laneRender("#3a4a6a"), data: mk((r) => r.deepSleep, 2), encode: { x: [0, 2], y: 1 } },
        { type: "custom", name: "ЗУ", renderItem: laneRender("#3dcf8e"), data: mk((r) => r.charging, 3), encode: { x: [0, 2], y: 1 } },
        { type: "custom", name: "Hold", renderItem: laneRender("#e0a04a"), data: mk((r) => r.hold, 4), encode: { x: [0, 2], y: 1 } },
      ],
    });
  }

  function laneRender(color) {
    return function (params, api) {
      const x0 = api.coord([api.value(0), api.value(1)]);
      const x1 = api.coord([api.value(2), api.value(1)]);
      const h = api.size([0, 0.75])[1];
      return {
        type: "rect",
        shape: { x: x0[0], y: x0[1] - h / 2, width: Math.max(1, x1[0] - x0[0]), height: h },
        style: { fill: color },
      };
    };
  }

  function chartTemp(dom, rows) {
    const high = state.tHigh;
    chart(dom, {
      tooltip: {
        ...plainTooltip(),
        formatter: (params) => {
          const p = Array.isArray(params) ? params[0] : params;
          return p.name + "\n" + (p.data == null ? "нет данных" : p.data + " °C");
        },
      },
      legend: { data: ["обычная", "высокая", "нет данных"], textStyle: { color: "#6f7785", fontSize: 10 }, top: 0 },
      grid: { left: 40, right: 12, top: 28, bottom: 28 },
      xAxis: {
        type: "category", data: rows.map((r) => r.label), ...darkAxis(),
        axisLabel: { interval: Math.max(0, Math.floor(rows.length / 6) - 1), fontSize: 9, color: "#6f7785" },
      },
      yAxis: { type: "value", name: "°C", ...darkAxis() },
      series: [
        {
          name: "обычная",
          type: "line",
          data: rows.map((r) => (r.tempC != null && r.tempC < high ? r.tempC : null)),
          connectNulls: false, symbol: "none",
          lineStyle: { width: 2, color: "#5b8def" },
        },
        {
          name: "высокая",
          type: "line",
          data: rows.map((r) => (r.tempC != null && r.tempC >= high ? r.tempC : null)),
          connectNulls: false, symbol: "circle", symbolSize: 5,
          lineStyle: { width: 2, color: "#e05a5a" },
          itemStyle: { color: "#e05a5a" },
        },
        {
          name: "порог",
          type: "line",
          data: rows.map(() => high),
          symbol: "none",
          lineStyle: { type: "dashed", width: 1, color: "rgba(224,90,90,0.5)" },
        },
      ],
    });
  }

  function chartCurrent(dom, rows) {
    chart(dom, {
      tooltip: {
        ...plainTooltip(),
        formatter: (params) => {
          const p = Array.isArray(params) ? params : [params];
          return p.map((x) => x.seriesName + ": " + (x.data == null ? "н/д" : x.data)).join("\n");
        },
      },
      legend: { data: ["мА", "Вт"], textStyle: { color: "#6f7785", fontSize: 10 }, top: 0 },
      grid: { left: 44, right: 44, top: 28, bottom: 28 },
      xAxis: {
        type: "category", data: rows.map((r) => r.label), ...darkAxis(),
        axisLabel: { interval: Math.max(0, Math.floor(rows.length / 6) - 1), fontSize: 9, color: "#6f7785" },
      },
      yAxis: [
        { type: "value", name: "мА", ...darkAxis() },
        { type: "value", name: "Вт", ...darkAxis() },
      ],
      series: [
        {
          name: "мА", type: "line", data: rows.map((r) => r.ma), connectNulls: false,
          symbol: "none", lineStyle: { width: 2, color: "#e8a0b8" }, yAxisIndex: 0,
        },
        {
          name: "Вт", type: "line", data: rows.map((r) => r.watts), connectNulls: false,
          symbol: "none", lineStyle: { width: 1.5, color: "#5b8def", type: "dashed" }, yAxisIndex: 1,
        },
      ],
    });
  }

  function chartHistory(dom, days) {
    chart(dom, {
      tooltip: { ...plainTooltip() },
      legend: { data: ["Использовано", "Заряжено"], textStyle: { color: "#6f7785", fontSize: 10 }, top: 0 },
      grid: { left: 36, right: 10, top: 28, bottom: 28 },
      xAxis: { type: "category", data: days.map((d) => d.date), ...darkAxis() },
      yAxis: { type: "value", name: "%", ...darkAxis() },
      series: [
        { name: "Использовано", type: "bar", data: days.map((d) => d.usedPct), itemStyle: { color: "#5b8def", borderRadius: [3, 3, 0, 0] } },
        { name: "Заряжено", type: "bar", data: days.map((d) => d.chargedPct), itemStyle: { color: "#3dcf8e", borderRadius: [3, 3, 0, 0] } },
      ],
    });
  }

  function chartCapEst(dom, sessions) {
    chart(dom, {
      tooltip: {
        ...plainTooltip(),
        formatter: (params) => {
          const p = Array.isArray(params) ? params[0] : params;
          return p.name + "\n" + (p.data == null ? "н/д (gate)" : p.data + " мАч");
        },
      },
      grid: { left: 48, right: 12, top: 16, bottom: 36 },
      xAxis: {
        type: "category",
        data: sessions.map((s) => String(s.start).slice(5, 16)),
        ...darkAxis(),
        axisLabel: { rotate: 30, fontSize: 9, color: "#6f7785" },
      },
      yAxis: { type: "value", name: "мАч", ...darkAxis() },
      series: [{
        type: "scatter",
        data: sessions.map((s) => s.capEst),
        symbolSize: 12,
        itemStyle: { color: "#5b8def" },
      }],
    });
  }

  /* ——— views ——— */
  function go(view) {
    state.view = view;
    closeSheet();
    render();
  }

  function viewHub() {
    const dev = currentDevice();
    const live = liveFor(dev.id);
    const h = healthFor(dev.id);
    const rows = H.sliceHours(dev.id, 24);
    const used = rows.filter((r) => r.pct != null).reduce((acc, r, i, a) => {
      if (i === 0) return acc;
      const d = a[i - 1].pct - r.pct;
      if (d > 0 && !r.charging) acc += d;
      return acc;
    }, 0);
    const charged = rows.filter((r) => r.pct != null).reduce((acc, r, i, a) => {
      if (i === 0) return acc;
      const d = r.pct - a[i - 1].pct;
      if (d > 0 && r.charging) acc += d;
      return acc;
    }, 0);
    const eta = etaFromLive(dev, live);
    const split = H.sessionSplit(dev.id).discharge;
    const hist = H.history10(dev.id);
    const week = H.weeklySummary(dev.id);
    const temps = rows.map((r) => r.tempC);
    const currents = rows.slice(-24).map((r) => r.ma);
    const tValid = temps.filter((t) => t != null);
    const tMin = tValid.length ? Math.min.apply(null, tValid) : null;
    const tMax = tValid.length ? Math.max.apply(null, tValid) : null;
    const lastMa = rows[rows.length - 1];

    const batteryCard = el("button", {
      type: "button", className: "card-nav", onClick: () => go("battery"),
    }, [
      el("div", { className: "card-h" }, [
        el("span", { className: "title", text: "Информация о батарее" }),
        el("span", { className: "chev", text: "›" }),
      ]),
      contextChip("24ч"),
      el("div", { className: "metric-hero", style: "margin-top:8px" }, [
        el("div", { className: "ring", id: "hubRing" }),
        el("div", { className: "hero-side" }, [
          el("span", {
            className: "status-pill" + (live && live.charging ? " charge" : ""),
            text: live && live.charging ? "Заряжается" : "Разряжается",
          }),
          qualityBadge(h),
          el("div", { className: "spark", id: "hubSparkPct" }),
        ]),
      ]),
      el("div", { className: "delta-row" }, [
        el("div", null, [
          el("div", { className: "lbl", text: "Использовано" }),
          el("div", { className: "used", text: "−" + Math.round(used) + "%" }),
        ]),
        el("div", null, [
          el("div", { className: "lbl", text: "Заряжено" }),
          el("div", { className: "charged", text: "+" + Math.round(charged) + "%" }),
        ]),
      ]),
      el("div", { className: "chart-box lanes", id: "hubLanes", style: "margin-top:8px" }),
      el("div", { className: "lane-legend" }, [
        el("span", { className: "dis", text: "Разряд" }),
        el("span", { className: "chg", text: "Заряд" }),
        el("span", { className: "scr", text: "Экран" }),
        el("span", { className: "sleep", text: "Сон" }),
        el("span", { className: "hold", text: "Hold" }),
      ]),
    ]);

    const etaCard = el("button", { type: "button", className: "card-nav", onClick: () => go("battery") }, [
      el("div", { className: "card-h" }, [el("span", { className: "title", text: "Осталось" }), el("span", { className: "chev", text: "›" })]),
      contextChip("ETA"),
      el("div", { className: "hero-num sm", text: eta.total }),
      el("div", { className: "meta", style: "font-size:11px;color:var(--text-faint);margin-top:4px", text: "экран вкл " + eta.screenOn + " · выкл " + eta.screenOff }),
    ]);

    const healthCard = el("button", { type: "button", className: "card-nav", onClick: () => go("health") }, [
      el("div", { className: "card-h" }, [el("span", { className: "title", text: "Состояние батареи" }), el("span", { className: "chev", text: "›" })]),
      contextChip("SOH"),
      el("div", { className: "hero-num sm", text: h && h.sohPct != null ? h.sohPct + "%" : "н/д" }),
      qualityBadge(h),
      trendLabel({
        metric: "SOH",
        value: h && h.sohPct != null ? h.sohPct : null,
        unit: "%",
        delta: h && h.sohPct != null ? -1.2 : null,
        period: "30 дн",
        baseline: "personal baseline",
        polarity: POLARITY.soh,
        confidence: h ? h.confidence : "none",
        n: h ? h.sampleSize : 0,
      }),
    ]);

    const sessionCard = el("button", { type: "button", className: "card-nav", onClick: () => go("session") }, [
      el("div", { className: "card-h" }, [el("span", { className: "title", text: "Текущий сеанс" }), el("span", { className: "chev", text: "›" })]),
      contextChip("разряд"),
      el("div", { className: "hero-num sm", style: "color:var(--accent)", text: split.usedPct + "% · " + split.mah + " мАч" }),
      el("div", { style: "font-size:12px;color:var(--text-dim);margin:4px 0", text: "Общее время " + fmtDur(split.totalSec) + " · " + split.ratePctH + "%/ч" }),
      el("div", { className: "stack-bar" }, [
        el("i", { className: "on", style: "width:" + Math.max(4, (split.screenOnSec / Math.max(1, split.totalSec)) * 100) + "%" }),
        el("i", { className: "off", style: "width:" + Math.max(0, (split.screenOffSec / Math.max(1, split.totalSec)) * 100) + "%" }),
      ]),
      el("div", { className: "lane-legend" }, [
        el("span", { className: "scr", text: "Экран вкл " + fmtDur(split.screenOnSec) }),
        el("span", { className: "off", text: "выкл " + fmtDur(split.screenOffSec) }),
      ]),
    ]);

    const currentCard = el("button", { type: "button", className: "card-nav", onClick: () => go("current") }, [
      el("div", { className: "card-h" }, [el("span", { className: "title", text: "Электрический ток" }), el("span", { className: "chev", text: "›" })]),
      contextChip("cal"),
      el("div", { className: "hero-num sm", text: lastMa && lastMa.ma != null ? Math.round(Math.abs(lastMa.ma)) + " мА" : "н/д" }),
      el("div", { style: "font-size:11px;color:var(--text-dim)", text: (lastMa && lastMa.watts != null ? lastMa.watts + " Вт" : "н/д") + " · " + (dev.cal && dev.cal.text ? dev.cal.text : "cal н/д") }),
      el("div", { className: "spark", id: "hubSparkMa" }),
    ]);

    const tempCard = el("button", { type: "button", className: "card-nav", onClick: () => go("temp") }, [
      el("div", { className: "card-h" }, [el("span", { className: "title", text: "Температура" }), el("span", { className: "chev", text: "›" })]),
      contextChip("24ч"),
      el("div", { className: "hero-num sm", style: "color:var(--accent)", text: live && live.tempC != null ? live.tempC.toFixed(1) + " °C" : "н/д" }),
      el("div", { style: "font-size:11px;color:var(--text-dim)", text: "max " + (tMax != null ? tMax.toFixed(1) : "н/д") + " · min " + (tMin != null ? tMin.toFixed(1) : "н/д") }),
      trendLabel({
        metric: "T",
        value: live && live.tempC != null ? live.tempC.toFixed(1) : null,
        unit: "°C",
        delta: 1.4,
        period: "24 ч",
        baseline: "порог " + state.tHigh + " °C",
        polarity: POLARITY.temp,
        confidence: "high",
        n: tValid.length,
      }),
      el("div", { className: "spark", id: "hubSparkT" }),
    ]);

    const histCard = el("button", { type: "button", className: "card-nav", onClick: () => go("summary") }, [
      el("div", { className: "card-h" }, [el("span", { className: "title", text: "История · 10 дней" }), el("span", { className: "chev", text: "›" })]),
      contextChip("10д"),
      el("div", { className: "chart-box short", id: "hubHist" }),
    ]);

    const weekCard = el("button", { type: "button", className: "card-nav", onClick: () => go("summary") }, [
      el("div", { className: "card-h" }, [el("span", { className: "title", text: "Недельная сводка" }), el("span", { className: "chev", text: "›" })]),
      contextChip("неделя"),
      el("div", { className: "hero-num sm", text: week.score + " / 100" }),
      el("div", { style: "font-size:13px;margin:4px 0", text: week.label }),
      trendLabel({
        metric: "score",
        value: week.score,
        unit: "",
        delta: week.deltaVsPrev,
        period: "7 дн",
        baseline: "прошлая неделя",
        polarity: POLARITY.score,
        confidence: week.evidence.nCapEst >= 2 ? "medium" : "low",
        n: week.evidence.nCapEst,
      }),
    ]);

    const frag = el("div", { className: "hub-feed" }, [
      batteryCard,
      el("div", { className: "hub-half" }, [etaCard, healthCard]),
      sessionCard,
      el("div", { className: "hub-half" }, [currentCard, tempCard]),
      histCard,
      weekCard,
    ]);

    clear(ui.stage);
    ui.stage.appendChild(frag);

    renderRing(document.getElementById("hubRing"), live ? live.pct : null);
    sparkLine(document.getElementById("hubSparkPct"), rows.map((r) => r.pct), "#5b8def");
    chartLanes(document.getElementById("hubLanes"), rows);
    sparkLine(document.getElementById("hubSparkMa"), currents, "#e8a0b8");
    sparkLine(document.getElementById("hubSparkT"), temps, "#5b8def");
    chartHistory(document.getElementById("hubHist"), hist);
  }

  function viewBattery() {
    const dev = currentDevice();
    const live = liveFor(dev.id);
    const rows = H.sliceHours(dev.id, 24);
    const eta = etaFromLive(dev, live);
    clear(ui.stage);
    ui.stage.appendChild(el("div", { className: "card" }, [
      contextChip("24ч"),
      el("div", { className: "metric-hero", style: "margin-top:8px" }, [
        el("div", { className: "ring", id: "batRing" }),
        el("div", { className: "hero-side" }, [
          el("span", {
            className: "status-pill" + (live && live.charging ? " charge" : ""),
            text: live && live.charging ? "Заряжается" : "Разряжается",
          }),
          el("span", { className: "quality-badge approximate", text: "Экспериментально" }),
        ]),
      ]),
    ]));
    ui.stage.appendChild(el("div", { className: "card" }, [
      el("div", { className: "card-h" }, [el("span", { className: "title", text: "ETA" })]),
      el("div", { className: "split-grid" }, [
        el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "Всего" }), el("div", { className: "val", text: eta.total })]),
        el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "С экраном" }), el("div", { className: "val", text: eta.screenOn })]),
        el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "Без экрана" }), el("div", { className: "val", text: eta.screenOff })]),
        el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "deviceKey" }), el("div", { className: "val", style: "font-size:12px", text: dev.deviceKey })]),
      ]),
    ]));
    ui.stage.appendChild(el("div", { className: "card" }, [
      el("div", { className: "card-h" }, [el("span", { className: "title", text: "% за 24 часа" }), contextChip()]),
      el("div", { className: "chart-box tall", id: "batPct" }),
      el("div", { className: "chart-box lanes", id: "batLanes", style: "margin-top:8px" }),
      el("div", { className: "lane-legend" }, [
        el("span", { className: "scr", text: "Экран" }),
        el("span", { className: "off", text: "Awake" }),
        el("span", { className: "sleep", text: "Deep sleep" }),
        el("span", { className: "chg", text: "Заряд" }),
        el("span", { className: "hold", text: "Hold" }),
      ]),
    ]));
    renderRing(document.getElementById("batRing"), live ? live.pct : null);
    chartBatteryPct(document.getElementById("batPct"), rows);
    chartLanes(document.getElementById("batLanes"), rows);
  }

  function viewSession() {
    const split = H.sessionSplit(currentDevice().id);
    const s = state.sessionMode === "charge" ? split.charge : split.discharge;
    clear(ui.stage);
    ui.stage.appendChild(el("div", { className: "seg two" }, [
      el("button", {
        type: "button", "aria-pressed": state.sessionMode === "charge",
        onClick: () => { state.sessionMode = "charge"; render(); },
        text: "Заряжается",
      }),
      el("button", {
        type: "button", "aria-pressed": state.sessionMode === "discharge",
        onClick: () => { state.sessionMode = "discharge"; render(); },
        text: "Разряжается",
      }),
    ]));
    ui.stage.appendChild(contextChip(state.sessionMode === "charge" ? "заряд" : "разряд"));

    function block(title, time, left, right) {
      return el("div", { className: "card" }, [
        el("div", { className: "section-h" }, [
          el("span", { text: title }),
          el("span", { className: "time", text: time }),
        ]),
        el("div", { className: "split-grid" }, [
          el("div", { className: "stat-tile" }, [
            el("div", { className: "lbl", text: left.lbl }),
            el("div", { className: "val", text: left.val }),
            left.sub ? el("div", { className: "sub", text: left.sub }) : null,
          ]),
          el("div", { className: "stat-tile" }, [
            el("div", { className: "lbl", text: right.lbl }),
            el("div", { className: "val", text: right.val }),
            right.sub ? el("div", { className: "sub", text: right.sub }) : null,
          ]),
        ]),
      ]);
    }

    ui.stage.appendChild(block(
      "Общее время", fmtDur(s.totalSec),
      { lbl: "Использовано", val: (s.usedPct > 0 ? "+" : "") + s.usedPct + "%", sub: s.mah + " мАч" },
      { lbl: state.sessionMode === "charge" ? "Скорость зарядки" : "Скорость разряда", val: s.ratePctH + "%/ч", sub: "~" + s.approxMa + " мА" }
    ));
    ui.stage.appendChild(block(
      "Время с включённым экраном", fmtDur(s.screenOnSec),
      { lbl: "Использовано", val: (s.screenOnUsedPct > 0 ? "+" : "") + s.screenOnUsedPct + "%", sub: s.mah + " мАч" },
      { lbl: "Скорость", val: s.ratePctH + "%/ч", sub: "~" + s.approxMa + " мА" }
    ));
    ui.stage.appendChild(block(
      "Время с выключенным экраном", fmtDur(s.screenOffSec),
      { lbl: "Использовано", val: (s.screenOffUsedPct || 0) + "%", sub: "0 мАч" },
      { lbl: "Скорость", val: "0.0%/ч", sub: "~0 мА" }
    ));
    ui.stage.appendChild(el("div", { className: "split-grid" }, [
      el("div", { className: "stat-tile" }, [
        el("div", { className: "lbl", text: "Глубокий сон" }),
        el("div", { className: "val", text: fmtDur(s.deepSleepSec) }),
      ]),
      el("div", { className: "stat-tile" }, [
        el("div", { className: "lbl", text: "Пробуждение / awake" }),
        el("div", { className: "val", text: fmtDur(s.awakeSec) }),
      ]),
    ]));

    if (state.sessionMode === "charge") {
      ui.stage.appendChild(el("div", { className: "card" }, [
        el("div", { className: "card-h" }, [el("span", { className: "title", text: "Зарядка · gates" })]),
        el("div", { className: "split-grid" }, [
          el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "Бережность ≠ SOH" }), el("div", { className: "val", text: String(s.care) })]),
          el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "Hold (мин)" }), el("div", { className: "val", text: String(s.holdMin || 0) })]),
          el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "Пик Вт" }), el("div", { className: "val", text: String(s.peakW) })]),
          el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "capEst" }), el("div", { className: "val", text: s.capEst == null ? "н/д" : String(s.capEst) })]),
        ]),
        el("p", { style: "margin:8px 0 0;font-size:11px;color:var(--text-faint)", text: s.note }),
      ]));
    }

    ui.stage.appendChild(el("div", { className: "card" }, [
      el("div", { className: "card-h" }, [el("span", { className: "title", text: "Тренд сессии" })]),
      trendLabel({
        metric: state.sessionMode === "charge" ? "charge rate" : "drain",
        value: s.ratePctH,
        unit: "%/ч",
        delta: state.sessionMode === "discharge" ? 0.8 : -1.2,
        period: "эта сессия",
        baseline: "median 7д",
        polarity: state.sessionMode === "discharge" ? POLARITY.drainRate : "higher_better",
        confidence: "medium",
        n: 3,
      }),
    ]));
  }

  function viewTemp() {
    const rows = H.sliceHours(currentDevice().id, state.tempHours);
    const vals = rows.map((r) => r.tempC).filter((t) => t != null);
    const avg = vals.length ? Math.round((vals.reduce((a, b) => a + b, 0) / vals.length) * 10) / 10 : null;
    const tMin = vals.length ? Math.min.apply(null, vals) : null;
    const tMax = vals.length ? Math.max.apply(null, vals) : null;
    const live = liveFor(state.deviceId);

    clear(ui.stage);
    ui.stage.appendChild(contextChip(state.tempHours + "ч"));
    ui.stage.appendChild(el("div", { className: "seg" }, [1, 6, 12, 24].map((h) => el("button", {
      type: "button",
      "aria-pressed": state.tempHours === h,
      onClick: () => { state.tempHours = h; render(); },
      text: h + "ч",
    }))));
    ui.stage.appendChild(el("div", { className: "card" }, [
      el("div", { className: "hero-num", style: "color:var(--accent)", text: live && live.tempC != null ? live.tempC.toFixed(1) + " °C" : "н/д" }),
      trendLabel({
        metric: "T",
        value: live && live.tempC != null ? live.tempC.toFixed(1) : null,
        unit: "°C",
        delta: tMax != null && avg != null ? Math.round((tMax - avg) * 10) / 10 : null,
        period: state.tempHours + " ч",
        baseline: "порог " + state.tHigh + " °C",
        polarity: POLARITY.temp,
        confidence: vals.length >= 4 ? "high" : "low",
        n: vals.length,
      }),
      el("div", { className: "chart-box tall", id: "tempChart", style: "margin-top:8px" }),
      el("div", { className: "split-grid", style: "margin-top:8px" }, [
        el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "Avg" }), el("div", { className: "val", text: avg != null ? avg + "°" : "н/д" })]),
        el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "Min" }), el("div", { className: "val", text: tMin != null ? tMin.toFixed(1) + "°" : "н/д" })]),
        el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "Max" }), el("div", { className: "val", text: tMax != null ? tMax.toFixed(1) + "°" : "н/д" })]),
        el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "Точек" }), el("div", { className: "val", text: String(vals.length) })]),
      ]),
    ]));
    ui.stage.appendChild(el("div", { className: "threshold-box" }, [
      el("div", { text: "Пороги сигнализации (как в app: жара ≥41, холод <0, зарядка <5)" }),
      el("div", { className: "range-row" }, [
        el("label", { text: "Нижний: " + state.tLow + " °C" }),
        el("input", {
          type: "range", min: "-5", max: "20", value: String(state.tLow),
          onInput: (e) => { state.tLow = Number(e.target.value); render(); },
        }),
      ]),
      el("div", { className: "range-row" }, [
        el("label", { text: "Верхний: " + state.tHigh + " °C" }),
        el("input", {
          type: "range", min: "30", max: "50", value: String(state.tHigh),
          onInput: (e) => { state.tHigh = Number(e.target.value); render(); },
        }),
      ]),
    ]));
    chartTemp(document.getElementById("tempChart"), rows);
  }

  function viewCurrent() {
    const avg = (a) => (a.length ? Math.round((a.reduce((x, y) => x + y, 0) / a.length) * 10) / 10 : null);
    const dev = currentDevice();

    clear(ui.stage);
    ui.stage.appendChild(contextChip("cal " + (dev.cal && dev.cal.text ? dev.cal.text : "н/д")));
    ui.stage.appendChild(el("div", { className: "seg" }, [
      { h: 1 / 60, label: "1м" },
      { h: 10 / 60, label: "10м" },
      { h: 1, label: "1ч" },
      { h: 6, label: "6ч" },
    ].map((o) => el("button", {
      type: "button",
      "aria-pressed": Math.abs(state.currentHours - o.h) < 0.001,
      onClick: () => { state.currentHours = o.h; render(); },
      text: o.label,
    }))));
    let rows = H.sliceHours(dev.id, Math.max(1, state.currentHours));
    if (state.currentHours < 1) {
      const n = Math.max(4, Math.round((state.currentHours * 60) / 15));
      rows = rows.slice(-n);
    }
    const mas = rows.map((r) => r.ma).filter((x) => x != null);
    const ws = rows.map((r) => r.watts).filter((x) => x != null);
    ui.stage.appendChild(el("div", { className: "card" }, [
      el("div", { className: "chart-box tall", id: "curChart" }),
      el("div", { className: "split-grid", style: "margin-top:8px" }, [
        el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "Avg мА" }), el("div", { className: "val", text: avg(mas) != null ? String(avg(mas)) : "н/д" })]),
        el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "Min мА" }), el("div", { className: "val", text: mas.length ? String(Math.min.apply(null, mas)) : "н/д" })]),
        el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "Max мА" }), el("div", { className: "val", text: mas.length ? String(Math.max.apply(null, mas)) : "н/д" })]),
        el("div", { className: "stat-tile" }, [el("div", { className: "lbl", text: "Avg Вт" }), el("div", { className: "val", text: avg(ws) != null ? String(avg(ws)) : "н/д" })]),
      ]),
      el("p", {
        style: "margin:8px 0 0;font-size:11px;color:var(--text-faint)",
        text: "Ток после калибровки · hold-сессии не в сравнительном avg мощности · gaps = пропуск",
      }),
    ]));
    chartCurrent(document.getElementById("curChart"), rows);
  }

  function viewHealth() {
    const dev = currentDevice();
    const h = healthFor(dev.id);
    const sessions = D.sessions.filter((s) => s.deviceId === dev.id);
    const withCap = sessions.filter((s) => s.capEst != null);
    const careSessions = sessions.filter((s) => s.care != null);

    clear(ui.stage);
    ui.stage.appendChild(contextChip("capEst/SOH"));
    ui.stage.appendChild(el("div", { className: "card" }, [
      el("div", { className: "metric-hero" }, [
        el("div", { className: "ring", id: "sohRing" }),
        el("div", { className: "hero-side" }, [
          qualityBadge(h),
          el("div", { style: "font-size:12px;color:var(--text-dim)", text: h && h.sohNote ? h.sohNote : "Нет снимка" }),
        ]),
      ]),
      trendLabel({
        metric: "SOH",
        value: h && h.sohPct != null ? h.sohPct : null,
        unit: "%",
        delta: h && h.sohPct != null ? -1.2 : null,
        period: "30 дн",
        baseline: "personal baseline",
        polarity: POLARITY.soh,
        confidence: h ? h.confidence : "none",
        n: h ? h.sampleSize : 0,
      }),
    ]));
    ui.stage.appendChild(el("div", { className: "split-grid" }, [
      el("div", { className: "stat-tile" }, [
        el("div", { className: "lbl", text: "median capEst" }),
        el("div", { className: "val", text: h && h.capEstMedian != null ? String(Math.round(h.capEstMedian)) : "н/д" }),
        el("div", { className: "sub", text: "мАч · gate Δ%≥30" }),
      ]),
      el("div", { className: "stat-tile" }, [
        el("div", { className: "lbl", text: "Паспорт" }),
        el("div", { className: "val", text: h && h.passportMah != null ? String(h.passportMah) : "н/д" }),
      ]),
      el("div", { className: "stat-tile" }, [
        el("div", { className: "lbl", text: "Бережность (≠ SOH)" }),
        el("div", { className: "val", text: careSessions.length ? String(M.median(careSessions.map((s) => s.care))) : "н/д" }),
        el("div", { className: "sub", text: "медиана care сессий" }),
      ]),
      el("div", { className: "stat-tile" }, [
        el("div", { className: "lbl", text: "n qualifying" }),
        el("div", { className: "val", text: String(withCap.length) }),
      ]),
    ]));
    ui.stage.appendChild(el("div", { className: "card" }, [
      el("div", { className: "card-h" }, [el("span", { className: "title", text: "capEst по сессиям" }), contextChip()]),
      withCap.length
        ? el("div", { className: "chart-box", id: "capChart" })
        : el("div", { className: "empty", text: "н/д — нет сессий с Δ% ≥ 30 и валидным мАч" }),
    ]));
    renderRing(document.getElementById("sohRing"), h ? h.sohPct : null);
    if (withCap.length) chartCapEst(document.getElementById("capChart"), withCap);
  }

  function viewSignals() {
    const alerts = D.alerts.filter((a) => {
      const d = deviceById(a.deviceId);
      if (!d) return false;
      if (state.deviceId !== "all" && a.deviceId !== state.deviceId) return false;
      if (state.ownerId !== "all" && d.ownerId !== state.ownerId) return false;
      return true;
    });
    clear(ui.stage);
    ui.stage.appendChild(contextChip("алерты"));
    if (!alerts.length) {
      ui.stage.appendChild(el("div", { className: "empty", text: "Нет сигналов для фильтра" }));
      return;
    }
    alerts.forEach((a) => {
      const d = deviceById(a.deviceId);
      ui.stage.appendChild(el("div", { className: "alert-card" }, [
        el("span", { className: "lvl " + a.level, text: a.level }),
        el("div", { style: "font-weight:650", text: a.title }),
        el("div", { className: "context-chip", style: "width:fit-content" }, [
          txt(H.ownerName(d.ownerId) + " · " + H.displayName(d)),
        ]),
        el("div", { className: "alert-explain" }, [
          el("div", null, [el("b", { text: "1. Что: " }), txt(a.detected)]),
          el("div", null, [el("b", { text: "2. Порог/baseline: " }), txt(a.comparedTo)]),
          el("div", null, [el("b", { text: "3. Контекст: " }), txt(H.ownerName(d.ownerId) + " · " + H.displayName(d) + " · " + a.metric + (a.demoOnly ? " · demo" : ""))]),
          el("div", null, [el("b", { text: "4. Достоверность: " }), txt(a.confidence + " · n=" + a.sampleSize + " · " + a.duration)]),
          el("div", null, [el("b", { text: "5. Что сделать: " }), txt((a.actions || []).join("; "))]),
          el("div", null, [el("b", { text: "6. Подавление: " }), txt(a.level === "critical" ? "не snooze для critical T" : "можно snooze / учесть hold")]),
        ]),
      ]));
    });
  }

  function viewSummary() {
    const week = H.weeklySummary(state.deviceId);
    const hist = H.history10(state.deviceId);
    clear(ui.stage);
    ui.stage.appendChild(el("div", { className: "seg two" }, [
      el("button", {
        type: "button", "aria-pressed": state.summaryMode === "week",
        onClick: () => { state.summaryMode = "week"; render(); }, text: "Неделя",
      }),
      el("button", {
        type: "button", "aria-pressed": state.summaryMode === "month",
        onClick: () => { state.summaryMode = "month"; render(); }, text: "Месяц",
      }),
    ]));
    ui.stage.appendChild(contextChip(state.summaryMode === "week" ? "7д" : "30д"));
    ui.stage.appendChild(el("div", { className: "card" }, [
      el("div", { className: "hero-num", text: week.score + " / 100" }),
      el("div", { style: "margin:4px 0 8px", text: week.label }),
      trendLabel({
        metric: "score",
        value: week.score,
        unit: "",
        delta: week.deltaVsPrev,
        period: state.summaryMode === "week" ? "7 дн" : "30 дн",
        baseline: "прошлый период",
        polarity: POLARITY.score,
        confidence: week.evidence.nCapEst >= 2 ? "medium" : "low",
        n: week.evidence.nCapEst,
      }),
      el("div", { style: "font-size:11px;color:var(--text-faint);margin-top:6px;font-family:var(--mono)",
        text: "score = f(SOH, night) · evidence n_capEst=" + week.evidence.nCapEst + " · nightMed=" + (week.evidence.nightMed != null ? week.evidence.nightMed : "н/д") }),
    ]));
    ui.stage.appendChild(el("div", { className: "card" }, [
      el("div", { className: "card-h" }, [el("span", { className: "title", text: "История 10 дней" })]),
      el("div", { className: "chart-box", id: "sumHist" }),
    ]));
    week.insights.forEach((ins) => {
      ui.stage.appendChild(el("div", { className: "insight" }, [
        el("strong", { text: ins.text }),
        el("div", { className: "ev", text: "evidence: " + ins.evidence }),
      ]));
    });
    chartHistory(document.getElementById("sumHist"), hist);
  }

  function viewDevices() {
    clear(ui.stage);
    ui.stage.appendChild(el("div", { className: "card" }, [
      el("div", { className: "card-h" }, [el("span", { className: "title", text: "Парк Ник / Катя" })]),
      el("div", { className: "fleet-list", id: "fleet" }),
    ]));
    const fleet = document.getElementById("fleet");
    devicesForFilter().forEach((d) => {
      const g = liveFor(d.id);
      const ageMin = g ? Math.round((H.NOW - Date.parse(g.ts)) / 60000) : null;
      const stale = ageMin != null && ageMin > 30;
      fleet.appendChild(el("button", {
        type: "button", className: "fleet-item",
        onClick: () => { state.deviceId = d.id; state.view = "hub"; render(); toast(H.displayName(d)); },
      }, [
        el("span", { className: "swatch", style: "width:10px;height:10px;border-radius:50%;background:" + (ownerById(d.ownerId)?.color || "#888") }),
        el("span", null, [
          el("div", { className: "name", text: d.name }),
          el("div", { className: "meta", text: d.deviceKey + (stale ? " · устарело" : " · " + ageMin + " мин") }),
        ]),
        el("span", { className: "pct" + (stale ? " stale" : ""), text: g && g.pct != null ? g.pct + "%" : "н/д" }),
      ]));
    });
  }

  /* ——— chrome ——— */
  function renderProvenance() {
    ui.provenance.textContent = D.provenance.kind + " · " + D.provenance.label + " · hub-v1 · freshness demo 12.12.2026";
  }

  function renderContextBar() {
    clear(ui.contextBar);
    ui.contextBar.appendChild(contextChip());
    const sw = el("div", { className: "device-switch" });
    devicesForFilter().forEach((d) => {
      const g = liveFor(d.id);
      sw.appendChild(el("button", {
        type: "button",
        className: "chip" + (d.id === state.deviceId ? " active" : ""),
        onClick: () => { state.deviceId = d.id; render(); },
      }, [
        el("span", { className: "swatch", style: "background:" + (ownerById(d.ownerId)?.color || "#888") }),
        txt(H.displayName(d)),
        g && g.pct != null ? el("span", { className: "pct-hide", text: " " + g.pct + "%" }) : null,
      ]));
    });
    ui.contextBar.appendChild(sw);
  }

  function renderDock() {
    clear(ui.dock);
    DOCK.forEach((item) => {
      const current = item.id === "more"
        ? MORE.some((m) => m.id === state.view)
        : state.view === item.id || (item.id === "hub" && state.view === "hub");
      ui.dock.appendChild(el("button", {
        type: "button",
        className: "dock-btn",
        "aria-current": current ? "page" : null,
        onClick: () => {
          if (item.id === "more") openMore();
          else go(item.id);
        },
      }, [
        el("span", { className: "ico", text: item.ico }),
        el("span", { className: "lbl", text: item.label }),
      ]));
    });
  }

  function openMore() {
    state.sheetKind = "more";
    ui.sheetTitle.textContent = "Ещё";
    clear(ui.sheetBody);
    clear(ui.sheetFoot);
    MORE.forEach((m) => {
      ui.sheetBody.appendChild(el("button", {
        type: "button", className: "fleet-item",
        onClick: () => { closeSheet(); go(m.id); },
      }, [
        el("span", { className: "name", text: m.label }),
        el("span", { text: "›" }),
      ]));
    });
    ui.sheet.hidden = false;
    ui.backdrop.hidden = false;
  }

  function openFilters() {
    state.sheetKind = "filters";
    ui.sheetTitle.textContent = "Фильтры";
    clear(ui.sheetBody);
    clear(ui.sheetFoot);
    const ownerSel = el("select", { id: "fOwner" }, [
      el("option", { value: "all", text: "Все владельцы" }),
      ...D.owners.map((o) => el("option", { value: o.id, text: o.name })),
    ]);
    ownerSel.value = state.ownerId;
    const deviceSel = el("select", { id: "fDevice" }, [
      ...devicesForFilter().map((d) => el("option", {
        value: d.id, text: d.name + " (" + d.deviceKey + ")",
      })),
    ]);
    deviceSel.value = state.deviceId;
    ownerSel.addEventListener("change", () => {
      state.ownerId = ownerSel.value;
      const list = devicesForFilter();
      if (!list.find((d) => d.id === state.deviceId) && list[0]) state.deviceId = list[0].id;
      openFilters();
    });
    ui.sheetBody.appendChild(el("div", { className: "field" }, [el("label", { text: "Владелец" }), ownerSel]));
    ui.sheetBody.appendChild(el("div", { className: "field" }, [el("label", { text: "Устройство" }), deviceSel]));
    ui.sheetFoot.appendChild(el("button", {
      type: "button", className: "primary-btn", text: "Применить",
      onClick: () => {
        state.ownerId = ownerSel.value;
        state.deviceId = deviceSel.value;
        closeSheet();
        render();
        toast("Фильтр: " + H.ownerName(deviceById(state.deviceId).ownerId) + " · " + H.displayName(deviceById(state.deviceId)));
      },
    }));
    ui.sheet.hidden = false;
    ui.backdrop.hidden = false;
  }

  function closeSheet() {
    ui.sheet.hidden = true;
    ui.backdrop.hidden = true;
    state.sheetKind = null;
  }

  function render() {
    disposeCharts();
    // ensure device matches owner filter
    const list = devicesForFilter();
    if (!list.find((d) => d.id === state.deviceId) && list[0]) state.deviceId = list[0].id;

    ui.topTitle.textContent = VIEW_TITLES[state.view] || "Battery Hub";
    ui.btnBack.hidden = state.view === "hub";
    ui.filterDot.hidden = !(state.ownerId !== "all");
    renderProvenance();
    renderContextBar();
    renderDock();

    const map = {
      hub: viewHub,
      battery: viewBattery,
      session: viewSession,
      temp: viewTemp,
      current: viewCurrent,
      health: viewHealth,
      signals: viewSignals,
      summary: viewSummary,
      devices: viewDevices,
    };
    (map[state.view] || viewHub)();

    requestAnimationFrame(() => {
      charts.forEach((c) => c.resize());
    });
  }

  ui.btnBack.addEventListener("click", () => go("hub"));
  ui.btnFilters.addEventListener("click", openFilters);
  ui.btnDevices.addEventListener("click", () => go("devices"));
  ui.btnSheetClose.addEventListener("click", closeSheet);
  ui.backdrop.addEventListener("click", closeSheet);
  window.addEventListener("resize", () => { charts.forEach((c) => c.resize()); });

  render();
})();
