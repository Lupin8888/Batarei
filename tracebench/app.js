/**
 * TraceBench — Concept C: analytical lab / measurement terminal
 * Uses shared BatteryDemoData + BatteryMetrics without modifying them.
 */
(function () {
  "use strict";

  const D = window.BatteryDemoData;
  const M = window.BatteryMetrics;
  if (!D || !M) {
    document.body.innerHTML = "<p style='padding:2rem;color:#c45f5f'>Нет shared demo-data/metrics. Откройте через dashboard/.</p>";
    return;
  }

  const SCENARIOS = [
    { id: "overview", label: "Обзор" },
    { id: "health", label: "Здоровье" },
    { id: "charge", label: "Зарядка" },
    { id: "drain", label: "Разрядка" },
    { id: "temp", label: "Температура" },
    { id: "chargers", label: "Зарядные" },
    { id: "compare", label: "Сравнение" },
    { id: "diag", label: "Диагностика" },
    { id: "alerts", label: "Алерты" },
  ];

  const METRIC_OPTS = [
    { id: "session.avgW", label: "Ср. мощность", field: "avgW", unit: "Вт", kind: "calc" },
    { id: "session.peakW", label: "Пик мощности", field: "peakW", unit: "Вт", kind: "calc" },
    { id: "session.mah", label: "мАч", field: "mah", unit: "мАч", kind: "measure" },
    { id: "session.care", label: "Бережность", field: "care", unit: "", kind: "calc" },
    { id: "session.capEst", label: "capEst", field: "capEst", unit: "мАч", kind: "estimate" },
    { id: "session.tMax", label: "T макс", field: "tmax", unit: "°C", kind: "measure" },
    { id: "metric.nightDrainRate", label: "Ночной %/ч", field: "ratePctPerHour", unit: "%/ч", kind: "calc", source: "night" },
  ];

  const state = {
    scenario: "overview",
    ownerId: "all",
    deviceId: "all",
    period: "all",
    metric: "session.avgW",
    chargerType: "all",
    mode: "all", // all | active | hold
    compare: false,
    comparePeriod: "prev",
    whatIf: false,
    whatIfHold: 85,
    whatIfNightFactor: 1,
    whatIfCharger: "all",
    seriesOn: { primary: true, baseline: true, compare: true, scenario: true },
    sheetTab: "filters",
    chart: null,
  };

  const $ = (id) => document.getElementById(id);
  const fmt = (v, digits = 1) => (v == null || Number.isNaN(v) ? "н/д" : Number(v).toLocaleString("ru-RU", { maximumFractionDigits: digits }));
  const parseTs = (s) => new Date(s).getTime();

  function deviceById(id) {
    return D.devices.find((d) => d.id === id);
  }

  function ownerById(id) {
    return D.owners.find((o) => o.id === id);
  }

  function deviceLabel(id) {
    const d = deviceById(id);
    return d ? d.name : id || "—";
  }

  function periodLabel() {
    if (state.period === "3d") return "последние 3 дня";
    if (state.period === "7d") return "последние 7 дней";
    return "весь демо-срез";
  }

  function scopeDeviceText() {
    if (state.deviceId !== "all") return deviceLabel(state.deviceId);
    if (state.ownerId !== "all") {
      const o = ownerById(state.ownerId);
      return "все устройства · " + (o ? o.name : state.ownerId);
    }
    return "все устройства · все владельцы";
  }

  const DEVICE_COLORS = ["#6aa8c4", "#d4893a", "#3f9d78", "#9b7bb8", "#c9a227", "#c45f5f"];

  function colorForDevice(deviceId) {
    const idx = Math.max(0, D.devices.findIndex((d) => d.id === deviceId));
    return DEVICE_COLORS[idx % DEVICE_COLORS.length];
  }

  function inPeriod(iso) {
    if (state.period === "all") return true;
    const t = parseTs(iso);
    const end = parseTs("2026-12-12T23:59:59+03:00");
    if (state.period === "3d") return t >= end - 3 * 864e5;
    if (state.period === "7d") return t >= end - 7 * 864e5;
    return true;
  }

  function sessionPasses(s) {
    if (state.ownerId !== "all" && s.ownerId !== state.ownerId) return false;
    if (state.deviceId !== "all" && s.deviceId !== state.deviceId) return false;
    if (state.chargerType !== "all" && s.type !== state.chargerType) return false;
    if (!inPeriod(s.start)) return false;
    const active = M.isActiveCharge(s);
    if (state.mode === "active" && !active) return false;
    if (state.mode === "hold" && active) return false;
    return true;
  }

  function filteredSessions() {
    return D.sessions.filter(sessionPasses);
  }

  function filteredNight() {
    return D.nightDrain.filter((n) => {
      if (state.deviceId !== "all" && n.deviceId !== state.deviceId) return false;
      if (state.ownerId !== "all") {
        const dev = deviceById(n.deviceId);
        if (!dev || dev.ownerId !== state.ownerId) return false;
      }
      if (state.period !== "all") {
        const t = parseTs(n.date + "T12:00:00+03:00");
        const end = parseTs("2026-12-12T23:59:59+03:00");
        if (state.period === "3d" && t < end - 3 * 864e5) return false;
        if (state.period === "7d" && t < end - 7 * 864e5) return false;
      }
      return true;
    });
  }

  function filteredAlerts() {
    return D.alerts.filter((a) => {
      if (state.deviceId !== "all" && a.deviceId !== state.deviceId) return false;
      if (state.ownerId !== "all") {
        const dev = deviceById(a.deviceId);
        if (!dev || dev.ownerId !== state.ownerId) return false;
      }
      return true;
    });
  }

  function metricOpt() {
    return METRIC_OPTS.find((m) => m.id === state.metric) || METRIC_OPTS[0];
  }

  function seriesFromSessions(sessions, field) {
    const multi = state.deviceId === "all";
    return sessions
      .slice()
      .sort((a, b) => parseTs(a.start) - parseTs(b.start))
      .map((s) => {
        const v = s[field];
        const when = new Date(s.start).toLocaleString("ru-RU", { day: "2-digit", month: "2-digit", hour: "2-digit", minute: "2-digit" });
        return {
          t: parseTs(s.start),
          label: multi ? when + " · " + deviceLabel(s.deviceId) : when,
          value: v == null ? null : v,
          id: s.id,
          deviceId: s.deviceId,
          deviceName: deviceLabel(s.deviceId),
          type: s.type,
          hold: !!s.hold,
        };
      });
  }

  function seriesFromNight(rows) {
    return rows
      .slice()
      .sort((a, b) => a.date.localeCompare(b.date))
      .map((n) => ({
        t: parseTs(n.date + "T12:00:00+03:00"),
        label: n.date.slice(5),
        value: n.ratePctPerHour,
        id: n.id,
        deviceId: n.deviceId,
        gap: n.ratePctPerHour == null,
      }));
  }

  function baselineFor(deviceId, metric) {
    const rows = D.baselines.filter((b) => b.metric === metric && (deviceId === "all" || b.deviceId === deviceId));
    if (!rows.length) return null;
    if (deviceId !== "all") return rows[0];
    const med = M.median(rows.map((r) => r.longTerm.median));
    const low = M.median(rows.map((r) => r.normalBand.low));
    const high = M.median(rows.map((r) => r.normalBand.high));
    return { longTerm: { median: med }, normalBand: { low, high } };
  }

  function buildPrimarySeries() {
    const opt = metricOpt();
    const scope = scopeDeviceText();
    if (opt.source === "night" || state.scenario === "drain") {
      return {
        kind: opt.kind || "calc",
        unit: opt.unit,
        points: seriesFromNight(filteredNight()),
        title: "Ночной расход",
        chartTitle: "Ночной расход · " + scope,
      };
    }
    if (state.scenario === "temp") {
      return {
        kind: "measure",
        unit: "°C",
        points: D.temperatureSeries
          .filter((r) => {
            if (state.deviceId !== "all" && r.deviceId !== state.deviceId) return false;
            if (state.ownerId !== "all") {
              const d = deviceById(r.deviceId);
              if (!d || d.ownerId !== state.ownerId) return false;
            }
            return true;
          })
          .map((r) => ({
            t: parseTs(r.ts),
            label: new Date(r.ts).toLocaleString("ru-RU", { day: "2-digit", month: "2-digit", hour: "2-digit", minute: "2-digit" })
              + (state.deviceId === "all" ? " · " + deviceLabel(r.deviceId) : ""),
            value: r.tC,
            id: r.ts,
            deviceId: r.deviceId,
            deviceName: deviceLabel(r.deviceId),
          })),
        title: "Температура",
        chartTitle: "Температура · " + scope,
      };
    }
    if (state.scenario === "health") {
      return {
        kind: "estimate",
        unit: "мАч",
        points: seriesFromSessions(filteredSessions(), "capEst"),
        title: "capEst (оценка)",
        chartTitle: "capEst · " + scope,
        splitByDevice: state.deviceId === "all",
      };
    }
    if (state.scenario === "chargers") {
      return {
        kind: "calc",
        unit: "Вт",
        points: seriesFromSessions(filteredSessions(), "avgW"),
        title: "Мощность по сессиям",
        chartTitle: "Зарядные · ср. Вт · " + scope,
        splitByDevice: state.deviceId === "all",
      };
    }
    if (state.scenario === "charge") {
      const field = opt.source === "night" ? "avgW" : opt.field;
      const unit = opt.source === "night" ? "Вт" : opt.unit;
      return {
        kind: opt.kind,
        unit,
        points: seriesFromSessions(filteredSessions(), field),
        title: opt.label,
        chartTitle: "Зарядка · " + opt.label + (unit ? ", " + unit : "") + " · " + scope,
        splitByDevice: state.deviceId === "all",
        metricLabel: opt.label,
      };
    }
    return {
      kind: opt.kind,
      unit: opt.unit,
      points: seriesFromSessions(filteredSessions(), opt.field),
      title: opt.label,
      chartTitle: opt.label + (opt.unit ? ", " + opt.unit : "") + " · " + scope,
      splitByDevice: state.deviceId === "all" && (state.scenario === "overview" || state.scenario === "compare"),
    };
  }

  function whatIfOverlay(points) {
    if (!state.whatIf) return null;
    const hold = state.whatIfHold;
    // Scenario: if hold threshold were lower, estimate energy saved on hold nights (illustrative, not causal)
    return points.map((p) => {
      if (p.value == null) return null;
      let v = p.value;
      if (state.scenario === "drain" || metricOpt().source === "night") {
        v = v * state.whatIfNightFactor;
      } else if (state.metric === "session.avgW" || state.scenario === "charge" || state.scenario === "chargers") {
        // Soft model: wireless sessions near hold get reduced effective avg when target hold is lower
        if (p.hold) v = v * (0.4 + (hold / 100) * 0.6);
        if (state.whatIfCharger !== "all" && p.type && !String(p.type).startsWith(state.whatIfCharger.split(" ")[0])) {
          return null;
        }
      } else if (state.scenario === "health" || state.metric === "session.capEst") {
        // Uncertainty band proxy — not a lifetime forecast
        v = v * (0.97 + (hold - 80) / 500);
      }
      return Math.round(v * 100) / 100;
    });
  }

  function renderChart() {
    const el = $("chart");
    if (!state.chart) state.chart = echarts.init(el, null, { renderer: "canvas" });
    const primary = buildPrimarySeries();
    const xs = primary.points.map((p) => p.label);
    const ys = primary.points.map((p) => p.value);
    const baseMetric =
      state.scenario === "drain" || metricOpt().source === "night"
        ? "nightDrainRate"
        : state.scenario === "health" || state.metric === "session.capEst"
          ? "capEstMedian"
          : null;
    const bl = baseMetric ? baselineFor(state.deviceId, baseMetric) : null;

    const series = [];
    const chartType = state.scenario === "chargers" ? "bar" : "line";
    if (state.seriesOn.primary) {
      if (primary.splitByDevice) {
        const ids = [];
        primary.points.forEach((p) => {
          if (p.deviceId && ids.indexOf(p.deviceId) < 0) ids.push(p.deviceId);
        });
        ids.forEach((id) => {
          const name = deviceLabel(id);
          const color = colorForDevice(id);
          series.push({
            name: name,
            type: chartType,
            data: primary.points.map((p) => (p.deviceId === id ? p.value : null)),
            connectNulls: false,
            showSymbol: true,
            symbolSize: 7,
            lineStyle: { width: 2, color },
            itemStyle: { color },
          });
        });
      } else {
        const color = state.deviceId !== "all" ? colorForDevice(state.deviceId) : "#6aa8c4";
        series.push({
          name: state.deviceId !== "all" ? deviceLabel(state.deviceId) : primary.title,
          type: chartType,
          data: ys,
          connectNulls: false,
          showSymbol: true,
          symbolSize: 7,
          lineStyle: { width: 2, color },
          itemStyle: { color },
          areaStyle: state.scenario === "overview" ? { color: "rgba(106,168,196,0.08)" } : undefined,
          markArea: bl
            ? {
                itemStyle: { color: "rgba(63,157,120,0.08)" },
                data: [[{ yAxis: bl.normalBand.low }, { yAxis: bl.normalBand.high }]],
              }
            : undefined,
        });
      }
    }
    if (state.seriesOn.baseline && bl && bl.longTerm.median != null) {
      series.push({
        name: "baseline (норма)",
        type: "line",
        data: xs.map(() => bl.longTerm.median),
        symbol: "none",
        lineStyle: { type: "dashed", width: 1.5, color: "#3f9d78" },
      });
    }
    if (state.compare || state.scenario === "compare") {
      const shifted = ys.map((v, i) => {
        if (v == null) return null;
        const j = Math.max(0, i - Math.ceil(ys.length / 2));
        return ys[j];
      });
      if (state.seriesOn.compare) {
        series.push({
          name: "сравнение периодов",
          type: "line",
          data: shifted,
          connectNulls: false,
          lineStyle: { width: 1.5, color: "#8f9bb3" },
          itemStyle: { color: "#8f9bb3" },
        });
      }
    }
    const wi = whatIfOverlay(primary.points);
    if (state.whatIf && wi && state.seriesOn.scenario) {
      series.push({
        name: "что если (сценарий)",
        type: "line",
        data: wi,
        connectNulls: false,
        lineStyle: { width: 2, color: "#9b7bb8", type: "dotted" },
        itemStyle: { color: "#9b7bb8" },
      });
    }

    if (state.scenario === "alerts") {
      const levels = { info: 1, observation: 2, warning: 3, critical: 4 };
      const alerts = filteredAlerts().slice().sort((a, b) => parseTs(a.ts) - parseTs(b.ts));
      state.chart.setOption(
        {
          backgroundColor: "transparent",
          textStyle: { fontFamily: "IBM Plex Sans, sans-serif", color: "#8a95a6" },
          tooltip: {
            trigger: "axis",
            formatter(params) {
              const i = params[0].dataIndex;
              const a = alerts[i];
              if (!a) return "";
              return `<b>${a.title}</b><br/>${a.detected}<br/><span style="color:#8a95a6">${a.comparedTo}</span>`;
            },
          },
          grid: { left: 36, right: 12, top: 28, bottom: 48 },
          xAxis: {
            type: "category",
            data: alerts.map((a) => new Date(a.ts).toLocaleDateString("ru-RU")),
            axisLabel: { color: "#5d6878", fontSize: 10 },
            axisLine: { lineStyle: { color: "#243041" } },
          },
          yAxis: {
            type: "value",
            min: 0,
            max: 5,
            axisLabel: {
              color: "#5d6878",
              formatter: (v) => ({ 1: "info", 2: "obs", 3: "warn", 4: "crit" }[v] || ""),
            },
            splitLine: { lineStyle: { color: "#1a2330" } },
          },
          dataZoom: [{ type: "inside" }, { type: "slider", height: 18, bottom: 8, borderColor: "#151b24", fillerColor: "rgba(106,168,196,.25)" }],
          series: [
            {
              type: "scatter",
              symbolSize: 16,
              data: alerts.map((a) => levels[a.level] || 1),
              itemStyle: {
                color: (p) => ["#6aa8c4", "#c9a227", "#d4893a", "#c45f5f"][(p.value || 1) - 1],
              },
            },
          ],
        },
        true
      );
      return primary;
    }

    if (state.scenario === "diag") {
      const sess = filteredSessions();
      state.chart.setOption(
        {
          backgroundColor: "transparent",
          textStyle: { fontFamily: "IBM Plex Sans, sans-serif", color: "#8a95a6" },
          tooltip: {
            trigger: "item",
            formatter(p) {
              const s = sess[p.dataIndex];
              if (!s) return "";
              return `${s.id}<br/>peakA ${fmt(s.peakA)} А · cal: ${s.cal || "—"}<br/>mah ${fmt(s.mah, 0)} · Δ% ${s.deltaPct}`;
            },
          },
          grid: { left: 44, right: 12, top: 28, bottom: 48 },
          xAxis: {
            name: "Δ%",
            type: "value",
            axisLabel: { color: "#5d6878" },
            splitLine: { lineStyle: { color: "#1a2330" } },
          },
          yAxis: {
            name: "peakA",
            type: "value",
            axisLabel: { color: "#5d6878" },
            splitLine: { lineStyle: { color: "#1a2330" } },
          },
          dataZoom: [{ type: "inside" }],
          series: [
            {
              type: "scatter",
              symbolSize: (val) => Math.max(8, Math.min(28, (val[2] || 10) / 80)),
              data: sess.map((s) => [s.deltaPct, s.peakA, s.mah == null ? 10 : s.mah]),
              itemStyle: {
                color: (p) => {
                  const s = sess[p.dataIndex];
                  return s && String(s.cal || "").includes("сбилась") ? "#c45f5f" : "#6aa8c4";
                },
              },
            },
          ],
        },
        true
      );
      return primary;
    }

    state.chart.setOption(
      {
        backgroundColor: "transparent",
        animationDuration: 280,
        textStyle: { fontFamily: "IBM Plex Sans, sans-serif", color: "#8a95a6" },
        legend: {
          show: series.length > 1,
          top: 0,
          textStyle: { color: "#8a95a6", fontSize: 11 },
          type: "scroll",
        },
        tooltip: {
          trigger: "axis",
          backgroundColor: "#151b24",
          borderColor: "#243041",
          textStyle: { color: "#e8eef6", fontSize: 12 },
          formatter(params) {
            const list = Array.isArray(params) ? params : [params];
            const i = list[0].dataIndex;
            const pt = primary.points[i];
            const head = pt
              ? `${pt.deviceName || deviceLabel(pt.deviceId) || ""} · ${pt.label} · ${primary.kind}`
              : String(list[0].axisValueLabel || "");
            const lines = [`<div style="font-family:IBM Plex Mono,monospace;font-size:11px;color:#8a95a6">${head}</div>`];
            list.forEach((p) => {
              if (p.data == null && primary.splitByDevice) return;
              const val = p.data == null ? "пропуск (gap ≠ 0)" : fmt(p.data) + (primary.unit ? " " + primary.unit : "");
              lines.push(`${p.marker} ${p.seriesName}: <b>${val}</b>`);
            });
            if (pt && pt.hold) lines.push("<span style='color:#8a95a6'>режим: hold</span>");
            if (pt && pt.type) lines.push(`<span style='color:#8a95a6'>ЗУ: ${pt.type}</span>`);
            if (pt && pt.gap) lines.push("<i>разрыв линии = gap, не ноль</i>");
            return lines.join("<br/>");
          },
        },
        grid: { left: 48, right: 14, top: series.length > 1 ? 36 : 24, bottom: 52 },
        xAxis: {
          type: "category",
          data: xs,
          axisLabel: { color: "#5d6878", fontSize: 10, hideOverlap: true },
          axisLine: { lineStyle: { color: "#243041" } },
          axisTick: { show: false },
        },
        yAxis: {
          type: "value",
          scale: true,
          axisLabel: { color: "#5d6878", fontSize: 10 },
          splitLine: { lineStyle: { color: "#1a2330" } },
          name: primary.unit ? primary.unit : "",
          nameTextStyle: { color: "#5d6878", fontSize: 10, padding: [0, 0, 0, 8] },
        },
        dataZoom: [
          { type: "inside", throttle: 50 },
          { type: "slider", height: 18, bottom: 10, borderColor: "#151b24", fillerColor: "rgba(106,168,196,.22)", handleStyle: { color: "#6aa8c4" } },
        ],
        series,
      },
      true
    );
    return primary;
  }

  function renderReadout(primary) {
    const sess = filteredSessions();
    const nights = filteredNight();
    const health = D.healthSnapshots.filter((h) => state.deviceId === "all" || h.deviceId === state.deviceId);
    const mahSum = sess.reduce((a, s) => a + (s.mah || 0), 0);
    const careMed = M.median(sess.map((s) => s.care));
    const capMed = M.median(sess.map((s) => s.capEst).filter((v) => v != null));
    const nightMed = M.median(nights.map((n) => n.ratePctPerHour).filter((v) => v != null));
    const gaps = nights.filter((n) => n.ratePctPerHour == null).length + sess.filter((s) => s.mah == null).length;
    const soh = health.length === 1 ? health[0].sohPct : null;

    const cells = [
      { label: "Сессии", value: String(sess.length), hint: "после фильтров", kind: "measure" },
      { label: "Σ мАч", value: fmt(mahSum, 0), hint: "измерение счётчика", kind: "measure" },
      { label: "care med", value: fmt(careMed, 0), hint: "расчёт · ≠ SOH", kind: "calc" },
      { label: "capEst med", value: fmt(capMed, 0), hint: "оценка · Δ%≥30", kind: "estimate" },
      { label: "ночь %/ч", value: fmt(nightMed, 2), hint: gaps ? `gaps: ${gaps}` : "без зарядки", kind: "calc" },
      { label: "SOH", value: soh == null ? "н/д" : fmt(soh, 1) + "%", hint: soh == null ? "нет базы/калибровка" : "оценка", kind: "estimate" },
    ];

    if (state.whatIf) {
      cells.push({
        label: "сценарий",
        value: `hold ${state.whatIfHold}%`,
        hint: `ночь ×${state.whatIfNightFactor}`,
        kind: "forecast",
      });
    }

    $("readout").innerHTML = cells
      .map(
        (c) => `<div class="cell" data-kind="${c.kind}">
        <div class="label">${c.label}</div>
        <div class="value ${c.value === "н/д" ? "nullish" : ""}">${c.value}</div>
        <div class="hint">${c.hint}</div>
      </div>`
      )
      .join("");

    $("status-prov").textContent = D.provenance.kind;
    $("status-sample").textContent = `n=${sess.length} · night=${nights.length}`;
    $("status-uncertainty").textContent = state.whatIf
      ? "сценарий ≠ факт · без прогноза срока службы"
      : primary && primary.kind === "estimate"
        ? "оценка · чувствительна к калибровке"
        : "";
  }

  function renderScenarioRail() {
    $("scenario-rail").innerHTML = SCENARIOS.map(
      (s) => `<button type="button" class="scenario-chip ${state.scenario === s.id ? "active" : ""}" data-id="${s.id}">${s.label}</button>`
    ).join("");
  }

  function renderFilterStrip() {
    const owner = state.ownerId === "all" ? "все" : (D.owners.find((o) => o.id === state.ownerId) || {}).name;
    const device = state.deviceId === "all" ? "все" : (deviceById(state.deviceId) || {}).name;
    const metric = metricOpt().label;
    const chips = [
      { key: "owner", text: `владелец: ${owner}` },
      { key: "device", text: `устройство: ${device}` },
      { key: "period", text: `период: ${state.period}` },
      { key: "metric", text: `метрика: ${metric}` },
      { key: "charger", text: `ЗУ: ${state.chargerType === "all" ? "все" : state.chargerType}` },
      { key: "mode", text: `режим: ${state.mode}` },
    ];
    $("filter-strip").innerHTML = chips.map((c) => `<button type="button" class="chip" data-open="${c.key}">${c.text}</button>`).join("");
  }

  function renderSeriesToggles() {
    const items = [
      ["primary", "ряд"],
      ["baseline", "baseline"],
      ["compare", "сравнение"],
      ["scenario", "что если"],
    ];
    $("series-toggles").innerHTML = items
      .map(([k, label]) => `<button type="button" class="${state.seriesOn[k] ? "on" : ""}" data-series="${k}">${label}</button>`)
      .join("");
  }

  function canvasCopy(primary) {
    const sc = SCENARIOS.find((s) => s.id === state.scenario);
    const opt = metricOpt();
    const title = (primary && primary.chartTitle) || (sc ? sc.label : state.scenario);
    $("canvas-title").textContent = title;
    const bits = [];
    bits.push("единицы: " + (primary && primary.unit ? primary.unit : opt.unit || "—"));
    bits.push("период: " + periodLabel());
    if (state.compare || state.scenario === "compare") bits.push("включён сдвиг периодов");
    if (state.whatIf) bits.push("Σ? сценарий активен");
    bits.push("пропуски на графике = gaps (не ноль)");
    $("canvas-subtitle").textContent = bits.join(" · ");
    const scope = $("canvas-scope");
    if (scope) {
      scope.textContent =
        "фокус: " + scopeDeviceText()
        + " · метрика: " + opt.label
        + (state.scenario === "charge" ? " · сессии зарядки после фильтров" : "");
    }
  }

  function renderDeviceFocus() {
    const wrap = $("device-focus");
    if (!wrap) return;
    const show = state.scenario === "charge" || state.scenario === "chargers" || state.scenario === "health";
    wrap.hidden = !show;
    if (!show) return;
    const devices = D.devices.filter((d) => state.ownerId === "all" || d.ownerId === state.ownerId);
    const chips = [
      { id: "all", name: "Все устройства", color: "#6aa8c4" },
      ...devices.map((d) => ({ id: d.id, name: d.name, color: ownerById(d.ownerId)?.color || colorForDevice(d.id) })),
    ];
    wrap.innerHTML = chips
      .map(
        (c) => `<button type="button" class="chip ${state.deviceId === c.id ? "active" : ""}" data-device="${c.id}">
          <span class="swatch" style="background:${c.color}"></span>${c.name}</button>`
      )
      .join("");
    wrap.querySelectorAll("button[data-device]").forEach((btn) => {
      btn.onclick = () => {
        state.deviceId = btn.getAttribute("data-device");
        renderAll();
      };
    });
  }

  function renderTrendLegend(primary) {
    const box = $("trend-legend");
    if (!box) return;
    const items = [];
    if (primary && primary.splitByDevice && state.seriesOn.primary) {
      const seen = {};
      (primary.points || []).forEach((p) => {
        if (!p.deviceId || seen[p.deviceId]) return;
        seen[p.deviceId] = true;
        items.push({
          cls: "sw",
          color: colorForDevice(p.deviceId),
          text: (p.deviceName || deviceLabel(p.deviceId)) + " — факт по устройству",
        });
      });
    } else if (state.seriesOn.primary) {
      items.push({
        cls: "sw",
        color: state.deviceId !== "all" ? colorForDevice(state.deviceId) : "#6aa8c4",
        text: (state.deviceId !== "all" ? deviceLabel(state.deviceId) : "ряд") + " — факт / расчёт по фильтру",
      });
    }
    if (state.seriesOn.baseline) {
      items.push({ cls: "sw dashed", color: "#3f9d78", text: "baseline — медиана нормы (не цель зарядки)" });
    }
    if (state.seriesOn.compare && (state.compare || state.scenario === "compare")) {
      items.push({ cls: "sw", color: "#8f9bb3", text: "сравнение — сдвиг окна периода (стрелка Cmp)" });
    }
    if (state.whatIf && state.seriesOn.scenario) {
      items.push({ cls: "sw dotted", color: "#9b7bb8", text: "что если — гипотеза Σ?, не факт" });
    }
    items.push({ cls: "sw gap", color: "#8a95a6", text: "разрыв / пустая точка = пропуск данных (gap), не 0" });
    if (state.scenario === "charge") {
      items.push({ cls: "sw", color: "#d4893a", text: "выше по оси = больше " + ((primary && primary.unit) || "Вт") + " / метрики" });
    }
    box.innerHTML = items
      .map((it) => `<span class="tl" style="color:${it.color}"><span class="${it.cls}" style="border-color:${it.color};color:${it.color}"></span>${it.text}</span>`)
      .join("");
  }

  function renderAll() {
    renderScenarioRail();
    renderFilterStrip();
    renderSeriesToggles();
    renderDeviceFocus();
    const primary = renderChart();
    canvasCopy(primary);
    renderTrendLegend(primary);
    renderReadout(primary);
    $("btn-compare").setAttribute("aria-pressed", String(state.compare || state.scenario === "compare"));
    $("btn-whatif").setAttribute("aria-pressed", String(state.whatIf));
  }

  /* —— Sheet —— */
  function openSheet(tab) {
    if (tab) state.sheetTab = tab;
    $("sheet").hidden = false;
    $("sheet-backdrop").hidden = false;
    $("sheet").classList.remove("hidden");
    $("sheet-backdrop").classList.remove("hidden");
    document.querySelectorAll("#sheet-tabs button").forEach((b) => b.classList.toggle("active", b.dataset.tab === state.sheetTab));
    renderSheetBody();
  }
  function closeSheet() {
    $("sheet").classList.add("hidden");
    $("sheet-backdrop").classList.add("hidden");
    $("sheet").hidden = true;
    $("sheet-backdrop").hidden = true;
  }

  function renderSheetBody() {
    const body = $("sheet-body");
    if (state.sheetTab === "filters") {
      body.innerHTML = `
        <div class="field"><label>Владелец</label>
          <select id="f-owner"><option value="all">Все</option>${D.owners.map((o) => `<option value="${o.id}">${o.name}</option>`).join("")}</select></div>
        <div class="field"><label>Устройство</label>
          <select id="f-device"><option value="all">Все</option>${D.devices.map((d) => `<option value="${d.id}">${d.name}</option>`).join("")}</select></div>
        <div class="field"><label>Период</label>
          <select id="f-period"><option value="all">Весь срез</option><option value="7d">7 дней</option><option value="3d">3 дня</option></select></div>
        <div class="field"><label>Метрика</label>
          <select id="f-metric">${METRIC_OPTS.map((m) => `<option value="${m.id}">${m.label}</option>`).join("")}</select></div>
        <div class="field"><label>Зарядное устройство</label>
          <select id="f-charger"><option value="all">Все</option>${D.chargers.map((c) => `<option value="${c.label}">${c.label}</option>`).join("")}</select></div>
        <div class="field"><label>Режим эксплуатации</label>
          <select id="f-mode"><option value="all">Все сессии</option><option value="active">Активная зарядка</option><option value="hold">Удержание порога</option></select></div>
        <p class="muted">Фильтры согласованы со сценарием и холстом. ${D.provenance.label}.</p>`;
      $("f-owner").value = state.ownerId;
      $("f-device").value = state.deviceId;
      $("f-period").value = state.period;
      $("f-metric").value = state.metric;
      $("f-charger").value = state.chargerType;
      $("f-mode").value = state.mode;
      ["owner", "device", "period", "metric", "charger", "mode"].forEach((k) => {
        const map = { owner: "ownerId", device: "deviceId", period: "period", metric: "metric", charger: "chargerType", mode: "mode" };
        $(`f-${k}`).onchange = (e) => {
          state[map[k]] = e.target.value;
          renderAll();
        };
      });
    } else if (state.sheetTab === "whatif") {
      body.innerHTML = `
        <div class="compare-banner">Сценарий отделён от фактов · фиолетовый ряд на холсте</div>
        <div class="field"><label>Порог удержания (what-if)</label>
          <div class="range-row"><input type="range" id="wi-hold" min="80" max="100" step="5" value="${state.whatIfHold}" /><output id="wi-hold-o">${state.whatIfHold}%</output></div></div>
        <div class="field"><label>Множитель ночного расхода</label>
          <div class="range-row"><input type="range" id="wi-night" min="0.5" max="2" step="0.1" value="${state.whatIfNightFactor}" /><output id="wi-night-o">×${state.whatIfNightFactor}</output></div></div>
        <div class="field"><label>Тип зарядки в сценарии</label>
          <select id="wi-charger"><option value="all">Без ограничения</option>
            <option value="провод">провод</option><option value="беспроводная">беспроводная</option></select></div>
        <label class="field" style="display:flex;align-items:center;gap:10px;min-height:44px">
          <input type="checkbox" id="wi-on" ${state.whatIf ? "checked" : ""} /> Включить ряд «что если»
        </label>
        <div class="assumptions">
          <strong>Допущения и границы</strong><br/>
          Модель иллюстративная: масштабирует наблюдаемые ряды, не утверждает причинность и не прогнозирует срок службы АКБ.
          Неопределённость растёт при нестабильной калибровке и малых n. Hold ${state.whatIfHold}% — гипотеза порога, не факт устройства.
        </div>`;
      $("wi-charger").value = state.whatIfCharger;
      $("wi-hold").oninput = (e) => {
        state.whatIfHold = Number(e.target.value);
        $("wi-hold-o").textContent = state.whatIfHold + "%";
        state.whatIf = true;
        renderAll();
      };
      $("wi-night").oninput = (e) => {
        state.whatIfNightFactor = Number(e.target.value);
        $("wi-night-o").textContent = "×" + state.whatIfNightFactor;
        state.whatIf = true;
        renderAll();
      };
      $("wi-charger").onchange = (e) => {
        state.whatIfCharger = e.target.value;
        state.whatIf = true;
        renderAll();
      };
      $("wi-on").onchange = (e) => {
        state.whatIf = e.target.checked;
        renderAll();
      };
    } else if (state.sheetTab === "alerts") {
      const alerts = filteredAlerts();
      body.innerHTML =
        alerts
          .map(
            (a) => `<article class="alert-item ${a.level}">
            <h3>${a.title}</h3>
            <p>${a.detected}</p>
            <p>сравнение: ${a.comparedTo}</p>
            <p>отклонение: ${a.deviation} · n=${a.sampleSize} · ${a.confidence}</p>
            <p>${(a.actions || []).join(" · ")}</p>
          </article>`
          )
          .join("") || "<p class='muted'>Нет алертов для фильтра.</p>";
    } else {
      const sess = filteredSessions().slice(0, 12);
      body.innerHTML = `<table class="raw-table"><thead><tr><th>id</th><th>dev</th><th>Δ%</th><th>мАч</th><th>Вт</th><th>вид</th></tr></thead><tbody>
        ${sess
          .map((s) => `<tr><td>${s.id}</td><td>${(deviceById(s.deviceId) || {}).name || s.deviceId}</td><td>${s.deltaPct}</td><td>${s.mah == null ? "∅" : s.mah}</td><td>${s.avgW}</td><td>${s.type}</td></tr>`)
          .join("")}
      </tbody></table>
      <p class="muted" style="margin-top:8px">∅ = пропуск. provenance: ${D.provenance.kind}.</p>`;
    }
  }

  /* —— Command palette —— */
  function commands() {
    const list = [];
    SCENARIOS.forEach((s) => list.push({ id: "sc-" + s.id, title: "Сценарий: " + s.label, run: () => { state.scenario = s.id; if (s.id === "compare") state.compare = true; if (s.id === "alerts") openSheet("alerts"); } }));
    D.owners.forEach((o) => list.push({ id: "ow-" + o.id, title: "Владелец: " + o.name, run: () => { state.ownerId = o.id; } }));
    list.push({ id: "ow-all", title: "Владелец: все", run: () => { state.ownerId = "all"; } });
    D.devices.forEach((d) => list.push({ id: "dv-" + d.id, title: "Устройство: " + d.name, run: () => { state.deviceId = d.id; } }));
    METRIC_OPTS.forEach((m) => list.push({ id: "mt-" + m.id, title: "Метрика: " + m.label, run: () => { state.metric = m.id; } }));
    list.push({ id: "cmp", title: "Переключить сравнение периодов", run: () => { state.compare = !state.compare; } });
    list.push({ id: "wi", title: "Открыть «Что если?»", run: () => { state.whatIf = true; openSheet("whatif"); } });
    list.push({ id: "flt", title: "Фильтры", run: () => openSheet("filters") });
    return list;
  }

  function openCommand() {
    $("overlay-command").hidden = false;
    $("overlay-command").classList.remove("hidden");
    const input = $("command-input");
    input.value = "";
    paintCommands("");
    setTimeout(() => input.focus(), 30);
  }
  function closeCommand() {
    $("overlay-command").classList.add("hidden");
    $("overlay-command").hidden = true;
  }
  function paintCommands(q) {
    const qq = q.trim().toLowerCase();
    const items = commands().filter((c) => !qq || c.title.toLowerCase().includes(qq));
    $("command-list").innerHTML = items
      .map((c, i) => `<li><button type="button" data-cmd="${c.id}" class="${i === 0 ? "active" : ""}">${c.title}<span class="cmd-meta">${c.id}</span></button></li>`)
      .join("");
  }

  /* —— Events —— */
  $("scenario-rail").addEventListener("click", (e) => {
    const btn = e.target.closest("[data-id]");
    if (!btn) return;
    state.scenario = btn.dataset.id;
    if (state.scenario === "compare") state.compare = true;
    if (state.scenario === "alerts") openSheet("alerts");
    renderAll();
  });
  $("filter-strip").addEventListener("click", () => openSheet("filters"));
  $("series-toggles").addEventListener("click", (e) => {
    const btn = e.target.closest("[data-series]");
    if (!btn) return;
    const k = btn.dataset.series;
    state.seriesOn[k] = !state.seriesOn[k];
    renderAll();
  });
  $("btn-command").onclick = openCommand;
  $("btn-compare").onclick = () => {
    state.compare = !state.compare;
    if (state.compare) state.scenario = "compare";
    renderAll();
  };
  $("btn-whatif").onclick = () => {
    state.whatIf = !state.whatIf;
    if (state.whatIf) openSheet("whatif");
    renderAll();
  };
  $("btn-sheet").onclick = () => openSheet(state.sheetTab);
  $("btn-sheet-close").onclick = closeSheet;
  $("sheet-backdrop").onclick = closeSheet;
  $("sheet-tabs").addEventListener("click", (e) => {
    const b = e.target.closest("button[data-tab]");
    if (!b) return;
    state.sheetTab = b.dataset.tab;
    openSheet();
  });
  $("overlay-command").addEventListener("click", (e) => {
    if (e.target.id === "overlay-command") closeCommand();
  });
  $("command-input").addEventListener("input", (e) => paintCommands(e.target.value));
  $("command-list").addEventListener("click", (e) => {
    const b = e.target.closest("[data-cmd]");
    if (!b) return;
    const cmd = commands().find((c) => c.id === b.dataset.cmd);
    if (cmd) {
      cmd.run();
      closeCommand();
      renderAll();
    }
  });
  document.addEventListener("keydown", (e) => {
    if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "k") {
      e.preventDefault();
      openCommand();
    }
    if (e.key === "Escape") {
      closeCommand();
      closeSheet();
    }
  });
  window.addEventListener("resize", () => {
    if (state.chart) state.chart.resize();
  });

  renderAll();
})();
