// «Батареи» — передача данных Geely в Firebase (онлайн-режим).
// Журнал меняется → в течение минуты новые заряд и топливо уходят в Firebase,
// а оттуда мгновенно на оба телефона и часы.
// Первый запуск: выполнить setup() один раз и выдать доступы.

const DB_URL = 'https://batarei-online-default-rtdb.europe-west1.firebasedatabase.app';   // адрес Realtime Database
const GROUP  = 'cRcu0hcZ0hGGGlXQHdFziKcdEZmnpQ8A';                                 // тот же секрет, что в приложении

// Журнал Geely EX5 («Расход Geely EX5: журнал поездок»)
const JOURNAL_ID = '1wPzP1oI8QLAIu3NJek5YDNxvenJm-mKFx5g8MacM2P4';
const TRIPS = { sheet: 'Журнал', firstRow: 5, date: 1, charge: 10, fuel: 12, time: 25 };   // A, J, L, Y
const CHARGES = { sheet: 'Зарядки', firstRow: 4, date: 1, start: 3, dur: 4, after: 6 };   // A, C, D, F

// Триггер: проверка журнала раз в минуту (ловит и ручные правки, и правки через API)
function setup() {
  ScriptApp.getProjectTriggers().forEach(t => ScriptApp.deleteTrigger(t));
  ScriptApp.newTrigger('pushGeely').timeBased().everyMinutes(1).create();
  pushGeely(true);
}

// Отправляет Geely в Firebase, только если данные изменились
function pushGeely(force) {
  const g = geely();
  const json = JSON.stringify(g);
  const p = PropertiesService.getScriptProperties();
  if (force !== true && p.getProperty('lastGeely2') === json) return;   // lastGeely2: после перехода на /cars отправить заново
  // с 0.32 общий раздел /cars/geely (читают только Ник и Катя); старая группа — пока не обновились старые версии
  ['/cars/geely', '/g/' + GROUP + '/geely'].forEach(path => {
    const r = UrlFetchApp.fetch(DB_URL + path + '.json', {
      method: 'put', contentType: 'application/json', payload: json, muteHttpExceptions: true,
      headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() }
    });
    if (r.getResponseCode() !== 200) throw new Error('Firebase ' + path + ' ' + r.getResponseCode() + ': ' + r.getContentText());
  });
  p.setProperty('lastGeely2', json);
}

// Заряд: самое свежее из «Журнал» (заряд на финише) и «Зарядки» (заряд после).
// Топливо: последняя поездка в «Журнале».
function geely() {
  const ss = SpreadsheetApp.openById(JOURNAL_ID);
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
  const x = Number(String(s).replace('%', '').replace(',', '.').trim());
  return x <= 1 ? Math.round(x * 100) : Math.round(x);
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
