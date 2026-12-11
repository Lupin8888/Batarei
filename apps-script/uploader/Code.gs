// «Батареи: обновления» — принимает файл и кладёт его на Google Диск.
// Развёрнут как веб-приложение (выполнять от моего имени). Защита — токен.
// Без folderId: новая версия приложения → папка «Батареи · обновления» (открыта по ссылке), старые версии — в корзину.
// С folderId: файл в указанную папку архива, ничего не удаляется (исходники, APK часов).
const TOKEN = 'Q9ry0AhW__xUpGfSVfhAGuWTg2ez-eMA';
const FOLDER = 'Батареи · обновления';
// Номер версии для автообновления пишется в Firebase от имени владельца проекта (OAuth), а не анонимно:
// /app — для 0.32 и новее, /g/<группа>/app — чтобы старые версии тоже увидели обновление.
const DB_URL = 'https://batarei-online-default-rtdb.europe-west1.firebasedatabase.app';
const APP_PATHS = ['/app', '/g/cRcu0hcZ0hGGGlXQHdFziKcdEZmnpQ8A/app'];

function doPost(e) {
  const d = JSON.parse(e.postData.contents);
  if (d.token !== TOKEN) return out({ error: 'auth' });
  if (d.action === 'setApp') return out(setApp(d.app));
  const type = /\.zip$/i.test(d.name) ? 'application/zip' : 'application/vnd.android.package-archive';
  const blob = Utilities.newBlob(Utilities.base64Decode(d.b64), type, d.name);
  const warn = [];
  if (d.folderId) {
    const f = DriveApp.getFolderById(d.folderId).createFile(blob);
    return out({ id: f.getId(), size: f.getSize(), warn: warn });
  }
  const it = DriveApp.getFoldersByName(FOLDER);
  const folder = it.hasNext() ? it.next() : DriveApp.createFolder(FOLDER);
  const file = folder.createFile(blob);
  // телефону нужна прямая ссылка; папка уже открыта по ссылке, файл наследует доступ
  try {
    if (file.getSharingAccess() !== DriveApp.Access.ANYONE_WITH_LINK)
      file.setSharing(DriveApp.Access.ANYONE_WITH_LINK, DriveApp.Permission.VIEW);
  } catch (err) { warn.push('sharing: ' + err.message); }
  // старые версии — в корзину, чтобы папка не росла
  const files = folder.getFiles();
  while (files.hasNext()) {
    const f = files.next();
    if (f.getId() === file.getId()) continue;
    try { f.setTrashed(true); } catch (err) { warn.push('trash ' + f.getName() + ': ' + err.message); }
  }
  return out({ id: file.getId(), url: 'https://drive.google.com/uc?export=download&id=' + file.getId(),
    size: file.getSize(), access: String(file.getSharingAccess()), warn: warn });
}

// Записать номер версии: { code, name, url (ссылка Диска), notes }
function setApp(a) {
  if (!a || typeof a.code !== 'number' || !/^https:\/\/drive\.usercontent\.google\.com\//.test(a.url || ''))
    return { error: 'bad app' };
  const v = JSON.stringify({ code: a.code, name: String(a.name || ''), url: a.url, notes: String(a.notes || '') });
  const codes = APP_PATHS.map(p => UrlFetchApp.fetch(DB_URL + p + '.json', {
    method: 'put', contentType: 'application/json', payload: v, muteHttpExceptions: true,
    headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() }
  }).getResponseCode());
  return { ok: codes.every(c => c === 200), codes: codes };
}

// Запустить из редактора, чтобы выдать все разрешения (Диск, Firebase, почта). Галочки в окне согласия — все.
function authorize() { ScriptApp.requireAllScopes(ScriptApp.AuthMode.FULL); DriveApp.getRootFolder(); UrlFetchApp.getRequest(DB_URL); }

// Проверка доступа к базе и разрешений токена
function checkDb() {
  const t = ScriptApp.getOAuthToken();
  Logger.log(UrlFetchApp.fetch('https://oauth2.googleapis.com/tokeninfo?access_token=' + t, { muteHttpExceptions: true }).getContentText());
  Logger.log(UrlFetchApp.fetch(DB_URL + '/app.json', { headers: { Authorization: 'Bearer ' + t }, muteHttpExceptions: true }).getResponseCode());
}

function out(o) { return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON); }
