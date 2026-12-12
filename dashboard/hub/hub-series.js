/**
 * Battery Hub — синтетические ряды поверх shared-v1 (24ч %, lanes, T, ток, история).
 * Не меняет BatteryDemoData; только расширяет для Guru-паритета графиков.
 */
(function (root, factory) {
  const api = factory(root.BatteryDemoData);
  if (typeof module === "object" && module.exports) module.exports = api;
  root.BatteryHubSeries = api;
})(typeof globalThis !== "undefined" ? globalThis : this, function (D) {
  "use strict";
  if (!D) throw new Error("BatteryDemoData required before hub-series.js");

  const NOW = Date.parse("2026-12-12T15:40:00+03:00");

  function seeded(seed) {
    let s = seed % 2147483647;
    if (s <= 0) s += 2147483646;
    return function () {
      s = (s * 16807) % 2147483647;
      return (s - 1) / 2147483646;
    };
  }

  function hashId(id) {
    let h = 0;
    for (let i = 0; i < id.length; i++) h = (h * 31 + id.charCodeAt(i)) | 0;
    return Math.abs(h) + 1;
  }

  function pad(n) { return n < 10 ? "0" + n : String(n); }

  function fmtHM(ts) {
    const d = new Date(ts);
    return pad(d.getHours()) + ":" + pad(d.getMinutes());
  }

  function fmtDay(ts) {
    const d = new Date(ts);
    return pad(d.getMonth() + 1) + "-" + pad(d.getDate());
  }

  /** Плотные ряды за hours назад с шагом stepMin минут. */
  function buildDeviceSeries(deviceId) {
    const live = D.liveGauges.find((g) => g.deviceId === deviceId) || { pct: 70, tempC: 30, charging: false };
    const rnd = seeded(hashId(deviceId) * 97);
    const points = [];
    const stepMin = 15;
    const hours = 24;
    const n = (hours * 60) / stepMin;
    let pct = live.pct != null ? live.pct : 70;
    let temp = live.tempC != null ? live.tempC : 29;
    let charging = !!live.charging;
    let screenOn = false;
    let deepSleep = false;

    // walk backwards then reverse
    const raw = [];
    for (let i = n; i >= 0; i--) {
      const ts = NOW - i * stepMin * 60000;
      // regime changes
      if (i % 17 === 0) charging = rnd() > 0.62;
      if (i % 11 === 0) screenOn = !charging && rnd() > 0.45;
      if (!screenOn && !charging && rnd() > 0.7) deepSleep = true;
      else if (screenOn || charging) deepSleep = false;

      if (charging) {
        pct = Math.min(100, pct + 0.6 + rnd() * 1.4);
        temp = Math.min(40.5, temp + 0.15 + rnd() * 0.35);
      } else if (screenOn) {
        pct = Math.max(5, pct - (0.35 + rnd() * 0.55));
        temp = Math.min(39, temp + 0.05 + rnd() * 0.2);
      } else if (deepSleep) {
        pct = Math.max(5, pct - (0.05 + rnd() * 0.08));
        temp = Math.max(22, temp - 0.08 - rnd() * 0.1);
      } else {
        pct = Math.max(5, pct - (0.12 + rnd() * 0.2));
        temp = Math.max(24, temp - 0.02 + (rnd() - 0.5) * 0.15);
      }

      // occasional gap
      const gap = i === Math.floor(n * 0.42);
      const ma = charging
        ? -(800 + rnd() * 2200)
        : screenOn
          ? 180 + rnd() * 420
          : deepSleep
            ? 8 + rnd() * 20
            : 40 + rnd() * 90;
      const volts = 3.7 + pct / 100 * 0.55;
      const watts = Math.abs(ma) * volts / 1000;

      raw.push({
        ts,
        label: fmtHM(ts),
        pct: gap ? null : Math.round(pct * 10) / 10,
        tempC: gap ? null : Math.round(temp * 10) / 10,
        ma: gap ? null : Math.round(ma),
        watts: gap ? null : Math.round(watts * 10) / 10,
        charging,
        screenOn,
        deepSleep,
        awake: !deepSleep && !charging,
        hold: charging && pct >= 84.5 && pct <= 85.5,
        gap: gap || false,
      });
    }
    // snap last to live
    const last = raw[raw.length - 1];
    if (last && live.pct != null) last.pct = live.pct;
    if (last && live.tempC != null) last.tempC = live.tempC;
    if (last) last.charging = !!live.charging;
    return raw;
  }

  const cache = {};
  function seriesFor(deviceId) {
    if (!cache[deviceId]) cache[deviceId] = buildDeviceSeries(deviceId);
    return cache[deviceId];
  }

  function windowHours(hours) {
    const cut = NOW - hours * 3600000;
    return function (p) { return p.ts >= cut; };
  }

  function sessionSplit(deviceId) {
    const rnd = seeded(hashId(deviceId) * 13);
    const discharge = {
      mode: "discharge",
      totalSec: 16 * 60 + 57,
      usedPct: -2,
      mah: 69,
      ratePctH: 7.1,
      approxMa: 243,
      screenOnSec: 16 * 60 + 57,
      screenOffSec: 0,
      deepSleepSec: 0,
      awakeSec: 16 * 60 + 57,
      screenOnUsedPct: -2.0,
      screenOffUsedPct: 0,
    };
    const charge = {
      mode: "charge",
      totalSec: 48 * 60 + 12,
      usedPct: 18,
      mah: 920,
      ratePctH: 22.4,
      approxMa: 1850,
      screenOnSec: 6 * 60,
      screenOffSec: 42 * 60 + 12,
      deepSleepSec: 12 * 60,
      awakeSec: 36 * 60 + 12,
      holdMin: Math.round(rnd() * 20),
      care: 96,
      peakW: 18.2,
      maxT: 34.1,
      charger: "провод (сеть)",
      capEst: null,
      note: "Hold не входит в avg мощности сравнительной сводки",
    };
    return { discharge, charge };
  }

  function history10(deviceId) {
    const rnd = seeded(hashId(deviceId) * 3);
    const days = [];
    for (let i = 9; i >= 0; i--) {
      const ts = NOW - i * 86400000;
      const used = Math.round(18 + rnd() * 42);
      const charged = Math.round(12 + rnd() * 55);
      days.push({
        date: fmtDay(ts),
        iso: new Date(ts).toISOString().slice(0, 10),
        usedPct: used,
        chargedPct: charged,
        sessions: 1 + Math.floor(rnd() * 3),
      });
    }
    return days;
  }

  function weeklySummary(deviceId) {
    const h = D.healthSnapshots.find((x) => x.deviceId === deviceId);
    const nights = D.nightDrain.filter((n) => n.deviceId === deviceId && n.ratePctPerHour != null && !n.charging);
    const nightMed = nights.length
      ? nights.map((n) => n.ratePctPerHour).sort((a, b) => a - b)[Math.floor(nights.length / 2)]
      : null;
    let score = 72;
    if (h && h.sohPct != null) score = Math.round(40 + h.sohPct * 0.45);
    if (nightMed != null && nightMed > 2.2) score -= 8;
    score = Math.max(35, Math.min(98, score));
    const label = score >= 85 ? "Хорошо" : score >= 70 ? "Удовлетворительно" : "Слабо";
    const delta = score >= 75 ? 4 : -3;
    return {
      score,
      label,
      deltaVsPrev: delta,
      polarity: "higher_better",
      evidence: {
        soh: h && h.sohPct != null ? h.sohPct : null,
        nightMed,
        nCapEst: h ? h.sampleSize : 0,
        nNights: nights.length,
      },
      insights: [
        nightMed != null && nightMed > 2
          ? { text: "Ночной расход выше personal baseline", evidence: "median " + nightMed + " %/ч · n=" + nights.length }
          : { text: "Ночной расход в норме baseline", evidence: nightMed == null ? "н/д" : nightMed + " %/ч" },
        h && h.sohPct != null
          ? { text: "SOH оценка по median(capEst)/паспорт", evidence: "SOH " + h.sohPct + "% · n=" + h.sampleSize + " · " + h.confidence }
          : { text: "SOH недоступен (gate/паспорт)", evidence: h ? h.sohNote : "нет снимка" },
      ],
    };
  }

  function displayName(device) {
    if (!device) return "—";
    if (device.id === "dev_fold_a") return "Fold";
    if (device.id === "dev_phone_a") return "S23U Ника";
    if (device.id === "dev_phone_b") return "S23U Кати";
    if (device.id === "dev_watch_a") return "Watch6";
    if (device.id === "dev_watch_b") return "Watch4";
    return device.name;
  }

  function ownerName(ownerId) {
    const o = D.owners.find((x) => x.id === ownerId);
    return o ? o.name : "—";
  }

  return {
    version: "hub-v1",
    NOW,
    seriesFor,
    windowHours,
    sessionSplit,
    history10,
    weeklySummary,
    displayName,
    ownerName,
    fmtHM,
    sliceHours: function (deviceId, hours) {
      return seriesFor(deviceId).filter(windowHours(hours));
    },
  };
});
