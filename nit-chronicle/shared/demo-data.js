/**
 * Обезличенные демо-данные Battery Intelligence (shared-v1).
 * Правдоподобные диапазоны по реальным сессиям парка, без личных имён и секретов.
 * Пропуски = null. provenance обязателен.
 *
 *   <script src="../shared/demo-data.js"></script>
 *   const { owners, devices, sessions, ... } = BatteryDemoData;
 */

(function (root, factory) {
  const api = factory();
  if (typeof module === "object" && module.exports) module.exports = api;
  root.BatteryDemoData = api;
})(typeof globalThis !== "undefined" ? globalThis : this, function () {
  "use strict";

  const provenance = {
    kind: "demo",
    label: "Синтетический демо-набор shared-v1",
    basedOnRangesFrom: "Lupin8888/Batarei charge sessions (anonymized ranges)",
    generatedAt: "2026-12-12",
    note: "Не является выгрузкой живой телеметрии и не содержит секретов Firebase/Sheets",
  };

  const owners = [
    { id: "owner_a", name: "Алекс", letter: "А", color: "#378ADD" },
    { id: "owner_b", name: "Мария", letter: "М", color: "#D4537E" },
  ];

  /** deviceKey стабилен в демо; form как в Model.Form */
  const devices = [
    {
      id: "dev_fold_a",
      deviceKey: "demo_fold_a",
      name: "Fold-A",
      kind: "phone",
      form: "fold",
      ownerId: "owner_a",
      passportMah: 4400,
      cal: { unit: 1000, sign: 1, k: 0.96, known: true, text: "мкА ×0,96" },
      quality: { calStable: true, note: "Стабильная калибровка тока" },
    },
    {
      id: "dev_phone_a",
      deviceKey: "demo_phone_a",
      name: "Phone-A",
      kind: "phone",
      form: "",
      ownerId: "owner_a",
      passportMah: 5000,
      cal: { unit: 1, sign: 1, k: 0.9, known: true, text: "мА ×0,90" },
      quality: { calStable: true, note: null },
    },
    {
      id: "dev_phone_b",
      deviceKey: "demo_phone_b",
      name: "Phone-B",
      kind: "phone",
      form: "",
      ownerId: "owner_b",
      passportMah: 5000,
      cal: { unit: 1, sign: 1, k: 0.87, known: true, text: "мА ×0,87" },
      quality: { calStable: true, note: null },
    },
    {
      id: "dev_tab_a",
      deviceKey: "demo_tab_a",
      name: "Tablet-A",
      kind: "phone",
      form: "tab",
      ownerId: "owner_a",
      passportMah: 7000,
      cal: { unit: 1, sign: 1, k: 2.4, known: true, text: "мА ×2,40 (подозрение на шкалу шунта)" },
      quality: { calStable: false, note: "Оценка ёмкости занижена относительно паспорта — не трактовать SOH буквально" },
    },
    {
      id: "dev_watch_a",
      deviceKey: "demo_watch_a",
      name: "Watch-A",
      kind: "watch",
      form: "",
      ownerId: "owner_a",
      passportMah: null,
      cal: { unit: 0, sign: 1, k: 1, known: false, text: "нет отчётов зарядки с часов" },
      quality: { calStable: false, note: "Только live %/T; сессий зарядки в демо нет" },
    },
  ];

  /**
   * Зарядные сессии. Поля как у отчёта Charges (+ удобные derived).
   * capEst уже согласован с правилом Δ%≥30; иначе null.
   */
  const sessions = [
    // Fold-A — wireless + hold nights
    {
      id: "s01", deviceId: "dev_fold_a", ownerId: "owner_a",
      start: "2026-12-05T23:10:00+03:00", end: "2026-12-06T07:05:00+03:00",
      min: 475, pct0: 58, pct1: 85, mah: 1280, type: "беспроводная",
      avgW: 0.6, peakW: 6.4, peakA: 1.5, tmin: 24.1, tmax: 36.2,
      hold: "85% · 390 мин", care: 99, cal: "мкА ×0,96",
      capEst: null, cycles: null, ver: "0.43",
    },
    {
      id: "s02", deviceId: "dev_fold_a", ownerId: "owner_a",
      start: "2026-12-06T12:40:00+03:00", end: "2026-12-06T13:48:00+03:00",
      min: 68, pct0: 42, pct1: 88, mah: 2380, type: "провод (сеть)",
      avgW: 6.4, peakW: 17.2, peakA: 4.1, tmin: 33.8, tmax: 38.6,
      hold: "", care: 91, cal: "мкА ×0,94",
      capEst: 5174, cycles: null, ver: "0.43",
    },
    {
      id: "s03", deviceId: "dev_fold_a", ownerId: "owner_a",
      start: "2026-12-07T16:20:00+03:00", end: "2026-12-07T16:55:00+03:00",
      min: 35, pct0: 61, pct1: 82, mah: 980, type: "беспроводная",
      avgW: 5.8, peakW: 6.7, peakA: 1.6, tmin: 26.0, tmax: 34.5,
      hold: "", care: 98, cal: "мкА ×0,97",
      capEst: null, cycles: null, ver: "0.43",
    },
    {
      id: "s04", deviceId: "dev_fold_a", ownerId: "owner_a",
      start: "2026-12-08T00:40:00+03:00", end: "2026-12-08T08:10:00+03:00",
      min: 450, pct0: 55, pct1: 85, mah: 1410, type: "беспроводная",
      avgW: 0.7, peakW: 6.3, peakA: 1.5, tmin: 25.5, tmax: 35.9,
      hold: "85% · 410 мин", care: 97, cal: "мкА ×0,95",
      capEst: null, cycles: null, ver: "0.43",
    },
    {
      id: "s05", deviceId: "dev_fold_a", ownerId: "owner_a",
      start: "2026-12-09T11:05:00+03:00", end: "2026-12-09T11:40:00+03:00",
      min: 35, pct0: 50, pct1: 81, mah: 1480, type: "беспроводная (смена)",
      avgW: 6.9, peakW: 24.8, peakA: 5.7, tmin: 25.2, tmax: 36.8,
      hold: "", care: 95, cal: "мкА ×0,94 (откл. -26%) — калибровка сбилась",
      capEst: null, cycles: null, ver: "0.43",
    },
    {
      id: "s06", deviceId: "dev_fold_a", ownerId: "owner_a",
      start: "2026-12-10T18:50:00+03:00", end: "2026-12-10T19:45:00+03:00",
      min: 55, pct0: 44, pct1: 78, mah: 1620, type: "провод (сеть)",
      avgW: 6.5, peakW: 18.1, peakA: 4.4, tmin: 30.8, tmax: 37.9,
      hold: "", care: 94, cal: "мкА ×0,93",
      capEst: 4765, cycles: null, ver: "0.43",
    },
    {
      id: "s07", deviceId: "dev_fold_a", ownerId: "owner_a",
      start: "2026-12-11T13:20:00+03:00", end: "2026-12-11T15:05:00+03:00",
      min: 105, pct0: 84, pct1: 85, mah: 35, type: "беспроводная",
      avgW: 0.2, peakW: 6.1, peakA: 1.4, tmin: 28.9, tmax: 32.8,
      hold: "85% · 98 мин", care: 98, cal: "мкА ×1,00",
      capEst: null, cycles: null, ver: "0.43",
    },
    {
      id: "s08", deviceId: "dev_fold_a", ownerId: "owner_a",
      start: "2026-12-12T10:35:00+03:00", end: "2026-12-12T11:02:00+03:00",
      min: 27, pct0: 70, pct1: 84, mah: 680, type: "беспроводная",
      avgW: 5.2, peakW: 6.5, peakA: 1.5, tmin: 27.4, tmax: 33.1,
      hold: "", care: 100, cal: "мкА ×0,98",
      capEst: null, cycles: null, ver: "0.43",
    },

    // Phone-A
    {
      id: "s09", deviceId: "dev_phone_a", ownerId: "owner_a",
      start: "2026-12-05T22:20:00+03:00", end: "2026-12-06T07:00:00+03:00",
      min: 520, pct0: 94, pct1: 100, mah: 180, type: "беспроводная",
      avgW: 0.1, peakW: 6.5, peakA: 1.5, tmin: 27.8, tmax: 34.2,
      hold: "100% · 480 мин", care: 82, cal: "мА ×0,89",
      capEst: null, cycles: null, ver: "0.42",
    },
    {
      id: "s10", deviceId: "dev_phone_a", ownerId: "owner_a",
      start: "2026-12-07T07:25:00+03:00", end: "2026-12-07T12:10:00+03:00",
      min: 285, pct0: 36, pct1: 100, mah: 2980, type: "провод (сеть)",
      avgW: 6.2, peakW: 19.5, peakA: 4.5, tmin: 23.1, tmax: 33.0,
      hold: "", care: 96, cal: "мА ×0,99",
      capEst: 4656, cycles: null, ver: "0.43",
    },
    {
      id: "s11", deviceId: "dev_phone_a", ownerId: "owner_a",
      start: "2026-12-08T23:35:00+03:00", end: "2026-12-09T00:25:00+03:00",
      min: 50, pct0: 45, pct1: 85, mah: 1880, type: "провод (сеть)",
      avgW: 8.0, peakW: 23.8, peakA: 5.8, tmin: 26.8, tmax: 33.2,
      hold: "85% · 18 мин", care: 98, cal: "мА ×0,85",
      capEst: 4700, cycles: null, ver: "0.43",
    },
    {
      id: "s12", deviceId: "dev_phone_a", ownerId: "owner_a",
      start: "2026-12-10T11:50:00+03:00", end: "2026-12-10T11:56:00+03:00",
      min: 6, pct0: 74, pct1: 78, mah: 155, type: "беспроводная",
      avgW: 5.9, peakW: 7.2, peakA: 1.7, tmin: 28.0, tmax: 31.0,
      hold: "", care: 100, cal: "мА ×0,88",
      capEst: null, cycles: null, ver: "0.43",
    },
    {
      id: "s13", deviceId: "dev_phone_a", ownerId: "owner_a",
      start: "2026-12-11T17:00:00+03:00", end: "2026-12-11T17:28:00+03:00",
      min: 28, pct0: 48, pct1: 90, mah: 1960, type: "провод (сеть)",
      avgW: 17.8, peakW: 27.9, peakA: 7.2, tmin: 28.4, tmax: 34.0,
      hold: "", care: 97, cal: "мА ×0,86",
      capEst: 4667, cycles: null, ver: "0.43",
    },
    {
      id: "s14", deviceId: "dev_phone_a", ownerId: "owner_a",
      start: "2026-12-12T00:50:00+03:00", end: "2026-12-12T00:58:00+03:00",
      min: 8, pct0: 52, pct1: 55, mah: null, type: "беспроводная",
      avgW: 5.5, peakW: 6.2, peakA: 1.5, tmin: 31.2, tmax: 33.8,
      hold: "", care: 100, cal: "мА ×0,99",
      capEst: null, cycles: null, ver: "0.43",
      gapReason: "charge counter unavailable for session",
    },

    // Phone-B (owner_b)
    {
      id: "s15", deviceId: "dev_phone_b", ownerId: "owner_b",
      start: "2026-12-06T07:05:00+03:00", end: "2026-12-06T07:48:00+03:00",
      min: 43, pct0: 60, pct1: 97, mah: 1680, type: "провод (сеть)",
      avgW: 10.8, peakW: 22.0, peakA: 5.2, tmin: 24.5, tmax: 29.0,
      hold: "", care: 98, cal: "мА ×0,86",
      capEst: 4541, cycles: null, ver: "0.42",
    },
    {
      id: "s16", deviceId: "dev_phone_b", ownerId: "owner_b",
      start: "2026-12-07T11:30:00+03:00", end: "2026-12-07T11:58:00+03:00",
      min: 28, pct0: 74, pct1: 84, mah: 430, type: "беспроводная",
      avgW: 3.9, peakW: 6.9, peakA: 1.6, tmin: 30.2, tmax: 39.6,
      hold: "", care: 94, cal: "мА ×0,86",
      capEst: null, cycles: null, ver: "0.43",
    },
    {
      id: "s17", deviceId: "dev_phone_b", ownerId: "owner_b",
      start: "2026-12-08T02:55:00+03:00", end: "2026-12-08T06:55:00+03:00",
      min: 240, pct0: 14, pct1: 100, mah: 4050, type: "провод (сеть)",
      avgW: 4.6, peakW: 36.5, peakA: 8.6, tmin: 23.2, tmax: 34.1,
      hold: "80% · 55 мин", care: 90, cal: "мА ×0,86",
      capEst: 4709, cycles: null, ver: "0.43",
    },
    {
      id: "s18", deviceId: "dev_phone_b", ownerId: "owner_b",
      start: "2026-12-09T18:10:00+03:00", end: "2026-12-09T19:30:00+03:00",
      min: 80, pct0: 15, pct1: 100, mah: 4010, type: "провод (сеть)",
      avgW: 13.0, peakW: 24.1, peakA: 5.8, tmin: 25.5, tmax: 33.4,
      hold: "", care: 92, cal: "мА ×0,87",
      capEst: 4718, cycles: null, ver: "0.43",
    },
    {
      id: "s19", deviceId: "dev_phone_b", ownerId: "owner_b",
      start: "2026-12-10T23:30:00+03:00", end: "2026-12-11T00:26:00+03:00",
      min: 56, pct0: 81, pct1: 81, mah: 0, type: "провод (сеть)",
      avgW: 0, peakW: 19.8, peakA: 4.6, tmin: 26.0, tmax: 28.4,
      hold: "81% · 56 мин", care: 98, cal: "мА ×0,86",
      capEst: null, cycles: null, ver: "0.43",
    },
    {
      id: "s20", deviceId: "dev_phone_b", ownerId: "owner_b",
      start: "2026-12-11T08:30:00+03:00", end: "2026-12-11T09:40:00+03:00",
      min: 70, pct0: 88, pct1: 100, mah: 470, type: "беспроводная",
      avgW: 2.4, peakW: 6.1, peakA: 1.4, tmin: 25.4, tmax: 39.2,
      hold: "", care: 88, cal: "мА ×1,18 (откл. 36%)",
      capEst: null, cycles: null, ver: "0.43",
    },
    {
      id: "s21", deviceId: "dev_phone_b", ownerId: "owner_b",
      start: "2026-12-12T12:15:00+03:00", end: "2026-12-12T12:40:00+03:00",
      min: 25, pct0: 65, pct1: 78, mah: 580, type: "беспроводная",
      avgW: 6.2, peakW: 7.1, peakA: 1.7, tmin: 29.0, tmax: 35.5,
      hold: "", care: 99, cal: "мА ×0,90",
      capEst: null, cycles: null, ver: "0.43",
    },

    // Tablet-A — sparse + calibration caveat
    {
      id: "s22", deviceId: "dev_tab_a", ownerId: "owner_a",
      start: "2026-12-06T23:10:00+03:00", end: "2026-12-07T00:00:00+03:00",
      min: 50, pct0: 30, pct1: 62, mah: 1200, type: "провод (сеть)",
      avgW: 7.2, peakW: 8.4, peakA: 2.0, tmin: 26.8, tmax: 30.5,
      hold: "", care: 98, cal: "мА ×2,42",
      capEst: 3750, cycles: null, ver: "0.43",
    },
    {
      id: "s23", deviceId: "dev_tab_a", ownerId: "owner_a",
      start: "2026-12-09T00:20:00+03:00", end: "2026-12-09T09:40:00+03:00",
      min: 560, pct0: 28, pct1: 85, mah: 2140, type: "провод (сеть)",
      avgW: 1.1, peakW: 9.2, peakA: 2.1, tmin: 19.2, tmax: 28.8,
      hold: "85% · 470 мин", care: 100, cal: "мА ×2,39",
      capEst: 3754, cycles: null, ver: "0.43",
    },
    {
      id: "s24", deviceId: "dev_tab_a", ownerId: "owner_a",
      start: "2026-12-11T16:05:00+03:00", end: "2026-12-11T16:45:00+03:00",
      min: 40, pct0: 40, pct1: 72, mah: null, type: "провод (USB)",
      avgW: 5.0, peakW: 7.0, peakA: 1.8, tmin: null, tmax: null,
      hold: "", care: 98, cal: "ещё не откалиброван (нужна зарядка ≥ 30 мАч)",
      capEst: null, cycles: null, ver: "0.43",
      gapReason: "temperature and charge counter missing",
    },
  ].map((s) => ({
    ...s,
    deltaPct: s.pct1 - s.pct0,
    provenance: provenance.kind,
  }));

  /** Ночной расход: null = пропуск измерений (дыра), не ноль. */
  const nightDrain = [
    { id: "n01", deviceId: "dev_fold_a", date: "2026-12-05", startPct: 72, endPct: 58, hours: 7.5, ratePctPerHour: 1.87, charging: false, screenOnShare: 0.02 },
    { id: "n02", deviceId: "dev_fold_a", date: "2026-12-06", startPct: 84, endPct: 71, hours: 7.2, ratePctPerHour: 1.81, charging: false, screenOnShare: 0.01 },
    { id: "n03", deviceId: "dev_fold_a", date: "2026-12-07", startPct: null, endPct: null, hours: null, ratePctPerHour: null, charging: false, screenOnShare: null, gapReason: "journal gap" },
    { id: "n04", deviceId: "dev_fold_a", date: "2026-12-08", startPct: 79, endPct: 55, hours: 7.0, ratePctPerHour: 3.43, charging: false, screenOnShare: 0.08 },
    { id: "n05", deviceId: "dev_fold_a", date: "2026-12-09", startPct: 80, endPct: 66, hours: 7.4, ratePctPerHour: 1.89, charging: false, screenOnShare: 0.02 },
    { id: "n06", deviceId: "dev_fold_a", date: "2026-12-10", startPct: 76, endPct: 63, hours: 7.3, ratePctPerHour: 1.78, charging: false, screenOnShare: 0.01 },
    { id: "n07", deviceId: "dev_fold_a", date: "2026-12-11", startPct: 81, endPct: 70, hours: 7.1, ratePctPerHour: 1.55, charging: false, screenOnShare: 0.01 },

    { id: "n08", deviceId: "dev_phone_a", date: "2026-12-05", startPct: 88, endPct: 79, hours: 7.0, ratePctPerHour: 1.29, charging: false, screenOnShare: 0.03 },
    { id: "n09", deviceId: "dev_phone_a", date: "2026-12-06", startPct: 90, endPct: 90, hours: 7.5, ratePctPerHour: 0, charging: true, screenOnShare: 0, note: "ночь на ЗУ — не в baseline разряда" },
    { id: "n10", deviceId: "dev_phone_a", date: "2026-12-07", startPct: 70, endPct: 61, hours: 7.2, ratePctPerHour: 1.25, charging: false, screenOnShare: 0.02 },
    { id: "n11", deviceId: "dev_phone_a", date: "2026-12-08", startPct: null, endPct: 64, hours: null, ratePctPerHour: null, charging: false, gapReason: "missing evening sample" },
    { id: "n12", deviceId: "dev_phone_a", date: "2026-12-09", startPct: 75, endPct: 66, hours: 7.0, ratePctPerHour: 1.29, charging: false, screenOnShare: 0.02 },
    { id: "n13", deviceId: "dev_phone_a", date: "2026-12-10", startPct: 82, endPct: 73, hours: 7.4, ratePctPerHour: 1.22, charging: false, screenOnShare: 0.01 },
    { id: "n14", deviceId: "dev_phone_a", date: "2026-12-11", startPct: 78, endPct: 68, hours: 7.3, ratePctPerHour: 1.37, charging: false, screenOnShare: 0.04 },

    { id: "n15", deviceId: "dev_phone_b", date: "2026-12-06", startPct: 55, endPct: 41, hours: 7.0, ratePctPerHour: 2.0, charging: false, screenOnShare: 0.05 },
    { id: "n16", deviceId: "dev_phone_b", date: "2026-12-07", startPct: 62, endPct: 48, hours: 7.1, ratePctPerHour: 1.97, charging: false, screenOnShare: 0.03 },
    { id: "n17", deviceId: "dev_phone_b", date: "2026-12-08", startPct: 70, endPct: 58, hours: 7.2, ratePctPerHour: 1.67, charging: false, screenOnShare: 0.02 },
    { id: "n18", deviceId: "dev_phone_b", date: "2026-12-09", startPct: 66, endPct: 51, hours: 7.0, ratePctPerHour: 2.14, charging: false, screenOnShare: 0.06 },
    { id: "n19", deviceId: "dev_phone_b", date: "2026-12-10", startPct: null, endPct: null, hours: null, ratePctPerHour: null, charging: false, gapReason: "device offline" },
    { id: "n20", deviceId: "dev_phone_b", date: "2026-12-11", startPct: 74, endPct: 60, hours: 7.3, ratePctPerHour: 1.92, charging: false, screenOnShare: 0.03 },

    { id: "n21", deviceId: "dev_watch_a", date: "2026-12-10", startPct: 64, endPct: 51, hours: 8.0, ratePctPerHour: 1.63, charging: false, screenOnShare: 0 },
    { id: "n22", deviceId: "dev_watch_a", date: "2026-12-11", startPct: 70, endPct: 58, hours: 8.0, ratePctPerHour: 1.5, charging: false, screenOnShare: 0 },
  ].map((r) => ({ ...r, provenance: provenance.kind }));

  /** Температурные точки покоя / зарядки (выборка), gaps = null. */
  const temperatureSeries = [
    { deviceId: "dev_fold_a", ts: "2026-12-11T22:00:00+03:00", tC: 29.4, state: "idle" },
    { deviceId: "dev_fold_a", ts: "2026-12-11T23:00:00+03:00", tC: 28.1, state: "idle" },
    { deviceId: "dev_fold_a", ts: "2026-12-12T00:00:00+03:00", tC: null, state: "idle", gapReason: "sensor gap" },
    { deviceId: "dev_fold_a", ts: "2026-12-12T01:00:00+03:00", tC: 27.2, state: "idle" },
    { deviceId: "dev_fold_a", ts: "2026-12-12T10:40:00+03:00", tC: 32.5, state: "charging" },
    { deviceId: "dev_fold_a", ts: "2026-12-12T11:00:00+03:00", tC: 33.1, state: "charging" },
    { deviceId: "dev_phone_a", ts: "2026-12-11T17:10:00+03:00", tC: 31.5, state: "charging" },
    { deviceId: "dev_phone_a", ts: "2026-12-11T17:25:00+03:00", tC: 33.8, state: "charging" },
    { deviceId: "dev_phone_b", ts: "2026-12-07T11:50:00+03:00", tC: 38.8, state: "charging" },
    { deviceId: "dev_phone_b", ts: "2026-12-07T11:55:00+03:00", tC: 39.6, state: "charging" },
    { deviceId: "dev_phone_b", ts: "2026-12-11T09:20:00+03:00", tC: 39.0, state: "charging" },
    { deviceId: "dev_tab_a", ts: "2026-12-09T03:00:00+03:00", tC: 21.0, state: "charging_hold" },
    { deviceId: "dev_watch_a", ts: "2026-12-11T12:00:00+03:00", tC: null, state: "idle", gapReason: "watch temp not reported" },
  ].map((r) => ({ ...r, provenance: provenance.kind }));

  /** Сводка capEst / SOH по устройствам (оценка; SOH не поле app). */
  const healthSnapshots = [
    {
      deviceId: "dev_fold_a",
      capEstValues: [5174, 4765],
      capEstMedian: 4969.5,
      passportMah: 4400,
      sohPct: null,
      sohNote: "Медиана capEst > паспорта — вероятна ошибка шкалы/калибровки; SOH не публиковать как факт",
      sampleSize: 2,
      confidence: "low",
    },
    {
      deviceId: "dev_phone_a",
      capEstValues: [4656, 4700, 4667],
      capEstMedian: 4667,
      passportMah: 5000,
      sohPct: 93.3,
      sohNote: "Оценка SOH = median(capEst)/passport; калибровка стабильна",
      sampleSize: 3,
      confidence: "medium",
    },
    {
      deviceId: "dev_phone_b",
      capEstValues: [4541, 4709, 4718],
      capEstMedian: 4709,
      passportMah: 5000,
      sohPct: 94.2,
      sohNote: "Оценка SOH; n=3 qualifying сессии",
      sampleSize: 3,
      confidence: "medium",
    },
    {
      deviceId: "dev_tab_a",
      capEstValues: [3750, 3754],
      capEstMedian: 3752,
      passportMah: 7000,
      sohPct: null,
      sohNote: "Не считать SOH≈53%: k≈2.4 указывает на проблему размерности тока/счётчика",
      sampleSize: 2,
      confidence: "very_low",
    },
    {
      deviceId: "dev_watch_a",
      capEstValues: [],
      capEstMedian: null,
      passportMah: null,
      sohPct: null,
      sohNote: "Нет qualifying charge reports",
      sampleSize: 0,
      confidence: "none",
    },
  ].map((r) => ({ ...r, provenance: provenance.kind }));

  /**
   * Baseline per deviceKey (planned layer for prototypes).
   * longTerm = эталон; shortTerm = адаптивный профиль.
   */
  const baselines = [
    {
      deviceId: "dev_fold_a",
      metric: "nightDrainRate",
      unit: "%/h",
      longTerm: { median: 1.82, mad: 0.12, n: 18, window: "2026-11-01/2026-12-01" },
      shortTerm: { median: 1.86, mad: 0.15, n: 6, window: "2026-12-05/2026-12-11" },
      normalBand: { low: 1.5, high: 2.2 },
    },
    {
      deviceId: "dev_phone_a",
      metric: "nightDrainRate",
      unit: "%/h",
      longTerm: { median: 1.28, mad: 0.08, n: 20, window: "2026-11-01/2026-12-01" },
      shortTerm: { median: 1.29, mad: 0.06, n: 5, window: "2026-12-05/2026-12-11" },
      normalBand: { low: 1.05, high: 1.55 },
    },
    {
      deviceId: "dev_phone_b",
      metric: "nightDrainRate",
      unit: "%/h",
      longTerm: { median: 1.85, mad: 0.2, n: 14, window: "2026-11-01/2026-12-01" },
      shortTerm: { median: 1.97, mad: 0.18, n: 5, window: "2026-12-06/2026-12-11" },
      normalBand: { low: 1.4, high: 2.4 },
    },
    {
      deviceId: "dev_phone_a",
      metric: "capEstMedian",
      unit: "mAh",
      longTerm: { median: 4680, mad: 40, n: 12, window: "2026-10-01/2026-12-01" },
      shortTerm: { median: 4667, mad: 25, n: 3, window: "2026-12-07/2026-12-11" },
      normalBand: { low: 4550, high: 4800 },
    },
    {
      deviceId: "dev_phone_b",
      metric: "capEstMedian",
      unit: "mAh",
      longTerm: { median: 4720, mad: 55, n: 10, window: "2026-10-01/2026-12-01" },
      shortTerm: { median: 4709, mad: 40, n: 3, window: "2026-12-06/2026-12-09" },
      normalBand: { low: 4550, high: 4850 },
    },
  ].map((r) => ({ ...r, provenance: provenance.kind }));

  const alerts = [
    {
      id: "a01",
      level: "observation",
      deviceId: "dev_fold_a",
      metric: "nightDrainRate",
      title: "Ночной расход выше обычного",
      detected: "3,43 %/ч в ночь 08.12",
      comparedTo: "long-term median 1,82 %/ч (n=18)",
      deviation: "+1,61 %/ч (~9×MAD)",
      duration: "1 ночь",
      sampleSize: 1,
      confidence: "low",
      actions: ["Не объявлять деградацию", "Проверить экран/приложения этой ночи", "Дождаться ещё 2–3 сопоставимых ночей"],
      ts: "2026-12-08T09:00:00+03:00",
    },
    {
      id: "a02",
      level: "warning",
      deviceId: "dev_fold_a",
      metric: "session.cal",
      title: "Калибровка тока сбилась",
      detected: "три отклонения k >25% / пометка «калибровка сбилась»",
      comparedTo: "медиана k устройства",
      deviation: "отклонение до −26% и всплеск пика при смене ЗУ",
      duration: "сессия s05 и соседние",
      sampleSize: 3,
      confidence: "medium",
      actions: ["Не опираться на avgW/peak до стабилизации k", "Исключить сессию из baseline мощности"],
      ts: "2026-12-09T12:00:00+03:00",
    },
    {
      id: "a03",
      level: "info",
      deviceId: "dev_phone_b",
      metric: "session.tMax",
      title: "Нагрев при беспроводной зарядке",
      detected: "Tmax 39,6 °C (сессия s16)",
      comparedTo: "порог UI жёлтый 38 °C; critical 41 °C не достигнут",
      deviation: "+1,6 °C к жёлтому порогу",
      duration: "одна сессия",
      sampleSize: 1,
      confidence: "high",
      actions: ["Снять чехол при wireless", "Не трактовать как деградацию ёмкости"],
      ts: "2026-12-07T12:05:00+03:00",
    },
    {
      id: "a04",
      level: "critical",
      deviceId: "dev_phone_a",
      metric: "alert.criticalTemp",
      title: "Критично: жара (демо-эпизод)",
      detected: "41,2 °C",
      comparedTo: "фиксированный порог ≥41 °C (без baseline)",
      deviation: "порог critical",
      duration: "эпизод ~4 мин",
      sampleSize: 1,
      confidence: "high",
      actions: ["Снять чехол", "Убрать с солнца", "Прекратить зарядку/нагрузку"],
      ts: "2026-12-04T15:22:00+03:00",
      demoOnly: true,
    },
    {
      id: "a05",
      level: "observation",
      deviceId: "dev_tab_a",
      metric: "metric.soh",
      title: "SOH не публиковать",
      detected: "capEst≈3750 при паспорте 7000",
      comparedTo: "калибровка k≈2,4",
      deviation: "вероятная ошибка шкалы, не потеря 47% ёмкости",
      duration: "текущий срез",
      sampleSize: 2,
      confidence: "high",
      actions: ["Пометить качество данных", "Нужна калибровочная сессия / проверка cc"],
      ts: "2026-12-11T17:00:00+03:00",
    },
  ].map((r) => ({ ...r, provenance: provenance.kind }));

  const liveGauges = [
    { deviceId: "dev_fold_a", pct: 76, tempC: 31.2, charging: false, ts: "2026-12-12T15:40:00+03:00" },
    { deviceId: "dev_phone_a", pct: 64, tempC: 29.8, charging: false, ts: "2026-12-12T15:41:00+03:00" },
    { deviceId: "dev_phone_b", pct: 71, tempC: 32.0, charging: true, ts: "2026-12-12T15:39:00+03:00" },
    { deviceId: "dev_tab_a", pct: 54, tempC: 27.5, charging: false, ts: "2026-12-12T14:10:00+03:00" },
    { deviceId: "dev_watch_a", pct: 48, tempC: null, charging: false, ts: "2026-12-12T15:20:00+03:00" },
  ].map((r) => ({ ...r, provenance: provenance.kind }));

  const chargers = [
    { id: "chg_wired_wall", label: "провод (сеть)", kind: "wired_ac" },
    { id: "chg_wired_usb", label: "провод (USB)", kind: "wired_usb" },
    { id: "chg_wireless", label: "беспроводная", kind: "wireless" },
    { id: "chg_wireless_swap", label: "беспроводная (смена)", kind: "wireless_mixed" },
    { id: "chg_dock", label: "док", kind: "dock" },
  ];

  const filterDefaults = {
    ownerId: "all",
    deviceId: "all",
    period: { from: "2026-12-05", to: "2026-12-12" },
    scenario: "overview",
    metric: "session.capEst",
    chargerType: "all",
    mode: "all",
  };

  return {
    version: "shared-v1",
    provenance,
    owners,
    devices,
    sessions,
    nightDrain,
    temperatureSeries,
    healthSnapshots,
    baselines,
    alerts,
    liveGauges,
    chargers,
    filterDefaults,
  };
});
