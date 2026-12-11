// «Батареи» — передача данных Geely в Firebase (онлайн-режим).
// Журнал меняется → в течение минуты новые заряд и топливо уходят в Firebase,
// а оттуда мгновенно на оба телефона и часы.
// Первый запуск: выполнить setup() один раз и выдать доступы.

const TRIPS = { sheet: 'Журнал', firstRow: 5, date: 1, charge: 10, fuel: 12, time: 25 };   // A, J, L, Y
const CHARGES = { sheet: 'Зарядки', firstRow: 4, date: 1, start: 3, dur: 4, after: 6 };   // A, C, D, F

// Триггер: проверка журнала раз в минуту (ловит и ручные правки, и правки через API)
function setup() {
  ScriptApp.getProjectTriggers().filter(t => t.getHandlerFunction() === 'pushGeely').forEach(t => ScriptApp.deleteTrigger(t));
  ScriptApp.newTrigger('pushGeely').timeBased().everyMinutes(1).create();
  pushGeely(true);
}

// Отправляет Geely в Firebase, только если данные изменились
function pushGeely(force) {
  const p = PropertiesService.getScriptProperties();
  const db = (p.getProperty('FIREBASE_DB_URL') || '').replace(/\/+$/, '');
  if (!/^https:\/\/[A-Za-z0-9.-]+$/.test(db)) throw new Error('Настройте FIREBASE_DB_URL');
  const group = p.getProperty('LEGACY_GROUP');
  const paths = group ? ['/cars/geely', '/g/' + group + '/geely'] : ['/cars/geely'];
  const json = JSON.stringify(geely());
  if (force !== true && p.getProperty('lastGeely2') === json) return;   // lastGeely2: после перехода на /cars отправить заново
  // с 0.32 общий раздел /cars/geely (читают только Ник и Катя); старая группа — пока не обновились старые версии
  paths.forEach(path => {
    const r = UrlFetchApp.fetch(db + path + '.json', {
      method: 'put', contentType: 'application/json', payload: json, muteHttpExceptions: true,
      headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() }
    });
    if (r.getResponseCode() !== 200) throw new Error('Firebase: HTTP ' + r.getResponseCode());
  });
  p.setProperty('lastGeely2', json);
}

// Заряд: самое свежее из «Журнал» (заряд на финише) и «Зарядки» (заряд после).
// Топливо: последняя поездка в «Журнале».
function geely() {
  const id = PropertiesService.getScriptProperties().getProperty('GEELY_JOURNAL_ID');
  if (!id) throw new Error('Настройте GEELY_JOURNAL_ID');
  const ss = SpreadsheetApp.openById(id);
  const res = {};

  const t = lastFilled(ss.getSheetByName(TRIPS.sheet), TRIPS.firstRow, TRIPS.time, TRIPS.charge);
  if (t) {
    const ts = toTs(t[TRIPS.date - 1], t[TRIPS.time - 1]);
    res.charge = pct(t[TRIPS.charge - 1]); res.ts = ts; res.src = 'поездка';
    if (t[TRIPS.fuel - 1] !== '') { res.fuel = pct(t[TRIPS.fuel - 1]); res.fuelTs = ts; }
  }

  const z = lastFilled(ss.getSheetByName(CHARGES.sheet), CHARGES.firstRow, CHARGES.after, CHARGES.after);
  if (z) {
    const ts = toTs(z[CHARGES.date - 1], z[CHARGES.start - 1]) + durMs(z[CHARGES.dur - 1]);
    if (!res.ts || ts > res.ts) { res.charge = pct(z[CHARGES.after - 1]); res.ts = ts; res.src = 'зарядка'; }
  }
  return res;
}

// Последняя строка, где заполнен ключевой столбец; возвращает отображаемые значения строки
function lastFilled(sh, firstRow, width, keyCol) {
  const n = sh.getLastRow() - firstRow + 1;
  if (n < 1) return null;
  const v = sh.getRange(firstRow, 1, n, width).getDisplayValues();
  for (let i = v.length - 1; i >= 0; i--) if (String(v[i][keyCol - 1]).trim() !== '') return v[i];
  return null;
}

function pct(s) {
  const text = String(s).trim();
  const percent = text.endsWith('%');
  const x = Number((percent ? text.slice(0, -1) : text).replace(',', '.'));
  return Math.round(!percent && x <= 1 ? x * 100 : x);
}

// «30.10.2026» + «22:46» → миллисекунды (часовой пояс проекта Apps Script)
function toTs(date, time) {
  const d = String(date).match(/(\d{1,2})\.(\d{1,2})\.(\d{4})/);
  if (!d) return 0;
  const t = String(time || '').match(/(\d{1,2}):(\d{2})/);
  return new Date(+d[3], +d[2] - 1, +d[1], t ? +t[1] : 12, t ? +t[2] : 0).getTime();
}
function durMs(s) {
  const m = String(s || '').match(/(\d+):(\d{2})/);
  return m ? (+m[1] * 60 + +m[2]) * 60000 : 0;
}

// Ручная проверка из редактора: Выполнить → testGeely, смотреть «Журнал выполнения»
function testGeely() { Logger.log(JSON.stringify(geely())); }
