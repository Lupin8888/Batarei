/**
 * Battery Intelligence — единый словарь показателей и формулы из приложения.
 * Канон: app/src/main/java/com/example/gauges/Charges.kt (+ Critical, Palette).
 * Не расходиться с приложением. Пропуски = null, не 0.
 *
 * Использование в прототипах (браузер):
 *   <script src="../shared/metrics.js"></script>
 *   const { METRICS, computeCapEst, careScore, ... } = BatteryMetrics;
 *
 * @version shared-v1
 */

(function (root, factory) {
  const api = factory();
  if (typeof module === "object" && module.exports) module.exports = api;
  root.BatteryMetrics = api;
})(typeof globalThis !== "undefined" ? globalThis : this, function () {
  "use strict";

  /** @typedef {'app'|'derived'|'planned'|'ui'} MetricStatus */

  /**
   * Словарь показателей (зеркало metrics-map.md).
   * @type {Record<string, object>}
   */
  const METRICS = {
    "session.durationMin": {
      id: "session.durationMin",
      name: "Длительность сессии",
      unit: "min",
      status: "app",
      source: "Charges.finish",
      missing: null,
    },
    "session.pctStart": { id: "session.pctStart", name: "% в начале", unit: "%", status: "app", source: "Charges.pct0" },
    "session.pctEnd": { id: "session.pctEnd", name: "% в конце", unit: "%", status: "app", source: "Charges.pct1" },
    "session.deltaPct": {
      id: "session.deltaPct",
      name: "Прирост заряда",
      unit: "pp",
      status: "derived",
      formula: "pctEnd - pctStart",
    },
    "session.mah": {
      id: "session.mah",
      name: "Энергия по счётчику",
      unit: "mAh",
      status: "app",
      formula: "(cc1 - cc0) / 1000",
      missing: null,
      note: "Только BATTERY_PROPERTY_CHARGE_COUNTER; без cc → null",
    },
    "session.chargerType": {
      id: "session.chargerType",
      name: "Тип ЗУ",
      unit: "enum",
      status: "app",
      enum: ["провод (сеть)", "провод (USB)", "беспроводная", "док", "—"],
    },
    "session.avgW": { id: "session.avgW", name: "Средняя мощность", unit: "W", status: "app", source: "Charges.avgW" },
    "session.peakW": { id: "session.peakW", name: "Пик мощности", unit: "W", status: "app", source: "Charges.peakW" },
    "session.peakA": { id: "session.peakA", name: "Пик тока", unit: "A", status: "app", source: "Charges.peakA" },
    "session.tMin": { id: "session.tMin", name: "T мин", unit: "°C", status: "app", missing: null },
    "session.tMax": { id: "session.tMax", name: "T макс", unit: "°C", status: "app", missing: null },
    "session.hold": { id: "session.hold", name: "Удержание порога", unit: "text", status: "app" },
    "session.care": {
      id: "session.care",
      name: "Бережность",
      unit: "0-100",
      status: "app",
      note: "Алгоритм эксплуатации зарядки, НЕ SOH и НЕ здоровье АКБ",
    },
    "session.cal": { id: "session.cal", name: "Калибровка тока", unit: "text", status: "app" },
    "session.capEst": {
      id: "session.capEst",
      name: "Ёмкость (оценка)",
      unit: "mAh",
      status: "app",
      formula: "round(mah / (pct1 - pct0) * 100) if mah != null && (pct1 - pct0) >= 30 else null",
      missing: null,
      minDeltaPct: 30,
    },
    "session.cycles": { id: "session.cycles", name: "Циклы ОС", unit: "count", status: "app", missing: null },
    "session.appVersion": { id: "session.appVersion", name: "Версия приложения", unit: "semver", status: "app" },
    "metric.capEstMedian": {
      id: "metric.capEstMedian",
      name: "Медиана capEst",
      unit: "mAh",
      status: "derived",
      missing: null,
    },
    "metric.soh": {
      id: "metric.soh",
      name: "SOH (оценка)",
      unit: "%",
      status: "derived",
      formula: "capEstMedian / passportMah * 100",
      note: "Нет в Charges.kt; не публиковать без паспорта и флага калибровки",
      missing: null,
    },
    "metric.nightDrainRate": {
      id: "metric.nightDrainRate",
      name: "Ночной расход",
      unit: "%/h",
      status: "planned",
      missing: null,
    },
    "metric.autonomyHours": {
      id: "metric.autonomyHours",
      name: "Автономность",
      unit: "h",
      status: "planned",
      missing: null,
    },
    "alert.criticalTemp": {
      id: "alert.criticalTemp",
      name: "Критичная температура",
      unit: "enum",
      status: "app",
      thresholdsC: { heat: 41, heatClear: 40, cold: 0, coldClear: 1, chargeCold: 5, chargeColdClear: 6 },
    },
    "ui.tempPalette": {
      id: "ui.tempPalette",
      name: "Палитра температуры",
      status: "ui",
      thresholdsC: { red: 41, yellow: 38, ice: 10, blue: 0 },
    },
    "ui.pctPalette": {
      id: "ui.pctPalette",
      name: "Палитра заряда",
      status: "ui",
      thresholdsPct: { red: 15, yellow: 30 },
    },
  };

  const PLUG_TEXT = {
    1: "провод (сеть)",
    2: "провод (USB)",
    4: "беспроводная",
    8: "док",
  };

  function plugText(plug, mixed) {
    const base = PLUG_TEXT[plug] || "—";
    return mixed ? base + " (смена)" : base;
  }

  /** Сырой ток → амперы (Charges.amps). */
  function amps(raw, cal) {
    if (raw == null || !cal) return null;
    const unit = cal.unit || (Math.abs(raw) > 20000 ? 1000 : 1);
    const sign = cal.sign == null ? 1 : cal.sign;
    const k = cal.known && cal.k ? cal.k : 1;
    return (raw * sign) / unit / k / 1000;
  }

  /**
   * capEst из приложения: только при mah и Δ% ≥ 30.
   * @returns {number|null}
   */
  function computeCapEst(mah, pct0, pct1) {
    if (mah == null || Number.isNaN(mah)) return null;
    const d = pct1 - pct0;
    if (d < 30) return null;
    return Math.round((mah / d) * 100);
  }

  /**
   * mah из charge counter (µAh → mAh).
   * @returns {number|null}
   */
  function computeMah(cc0, cc1) {
    if (cc0 == null || cc1 == null) return null;
    return Math.round((cc1 - cc0) / 1000);
  }

  /**
   * Упрощённый care по правилам Charges.care (полосы уже в минутах).
   * bands: { h35,h38,h41,c10,c5,c0 } минуты; fullMs мс; scrMs мс.
   */
  function careScore(input) {
    const s = input || {};
    let p = 100;
    p -= (s.h35 || 0) / 10 * 1 + (s.h38 || 0) / 10 * 2 + (s.h41 || 0) / 10 * 5;
    p -= (s.c10 || 0) / 10 * 2 + (s.c5 || 0) / 10 * 5 + (s.c0 || 0) / 10 * 10;
    if ((s.pctMax || 0) >= 100) p -= 3 + Math.floor((s.fullMs || 0) / 60000 / 30);
    if ((s.pct0 || 0) < 10) p -= 6;
    else if (s.pct0 < 20) p -= 3;
    const cap = s.cap || 0;
    const peakA = Math.abs(s.peakA || 0);
    if (cap > 0 && peakA * 1000 > cap) p -= 2;
    const durMin = s.durMin || 0;
    if (durMin > 0 && (s.scrMs || 0) / 60000 > durMin / 2) p -= 2;
    return Math.max(0, Math.min(100, Math.round(p)));
  }

  /** Медиана чисел; пустые/null отбрасываются. */
  function median(values) {
    const a = (values || []).filter((v) => v != null && !Number.isNaN(v)).slice().sort((x, y) => x - y);
    if (!a.length) return null;
    const m = Math.floor(a.length / 2);
    return a.length % 2 ? a[m] : (a[m - 1] + a[m]) / 2;
  }

  /**
   * SOH-оценка (нет в app). Возвращает null при отсутствии базы.
   * @param {number|null} capEstMedian
   * @param {number|null} passportMah
   */
  function computeSoh(capEstMedian, passportMah) {
    if (capEstMedian == null || !passportMah || passportMah <= 0) return null;
    return Math.round((capEstMedian / passportMah) * 1000) / 10;
  }

  /** Ночной расход %/ч; gaps → null. */
  function nightDrainRate(pctStart, pctEnd, hours) {
    if (pctStart == null || pctEnd == null || hours == null || hours <= 0) return null;
    return Math.round(((pctStart - pctEnd) / hours) * 100) / 100;
  }

  /** Сессия — «активная зарядка» (не чистый hold). */
  function isActiveCharge(session) {
    if (!session) return false;
    if (session.hold && String(session.hold).length && (session.deltaPct == null ? session.pctEnd - session.pctStart : session.deltaPct) < 2) {
      return false;
    }
    return (session.mah == null ? 0 : session.mah) > 0 || (session.pctEnd - session.pctStart) >= 2;
  }

  function tempColorClass(tC) {
    if (tC == null) return "unknown";
    if (tC >= 41) return "heat";
    if (tC >= 38) return "warm";
    if (tC < 0) return "freeze";
    if (tC < 10) return "cold";
    return "ok";
  }

  function pctColorClass(pct) {
    if (pct == null) return "unknown";
    if (pct <= 15) return "low";
    if (pct <= 30) return "mid";
    return "ok";
  }

  return {
    version: "shared-v1",
    METRICS,
    PLUG_TEXT,
    plugText,
    amps,
    computeCapEst,
    computeMah,
    careScore,
    median,
    computeSoh,
    nightDrainRate,
    isActiveCharge,
    tempColorClass,
    pctColorClass,
  };
});
