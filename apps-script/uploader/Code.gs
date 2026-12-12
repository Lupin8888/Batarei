// Веб-приложение от имени владельца. Настройки находятся в Script Properties.
const FOLDER = 'Батареи · обновления';

function doPost(e) {
  let request;
  try {
    request = JSON.parse(e.postData.contents);
  } catch (_) {
    return out({error: 'bad request'});
  }
  const props = PropertiesService.getScriptProperties();
  const token = props.getProperty('UPLOAD_TOKEN');
  if (!token || !request || request.token !== token) return out({error: 'auth'});
  if (request.action === 'status') {
    const configuredDb = (props.getProperty('FIREBASE_DB_URL') || '').replace(/\/+$/, '');
    const requestedDb = typeof request.db === 'string' ? request.db.replace(/\/+$/, '') : '';
    return out(configuredDb && configuredDb === requestedDb ? {protocol: 2} : {error: 'bad config'});
  }
  if (request.action === 'setApp') return out(setApp(request.app, props));
  if (request.action || typeof request.name !== 'string' || typeof request.b64 !== 'string')
    return out({error: 'bad upload'});

  if (request.folderId) {
    const folder = props.getProperty('ARCHIVE_FOLDER_ID');
    if (!folder || request.folderId !== folder) return out({error: 'bad folder'});
    const blob = Utilities.newBlob(Utilities.base64Decode(request.b64), 'application/zip', request.name);
    const file = DriveApp.getFolderById(folder).createFile(blob);
    return out({id: file.getId()});
  }

  if (!/^batarei-v[0-9.]+\.apk$/.test(request.name)) return out({error: 'bad APK filename'});
  const blob = Utilities.newBlob(Utilities.base64Decode(request.b64), 'application/vnd.android.package-archive', request.name);
  const folders = DriveApp.getFoldersByName(FOLDER);
  const folder = folders.hasNext() ? folders.next() : DriveApp.createFolder(FOLDER);
  const file = folder.createFile(blob);
  file.setSharing(DriveApp.Access.ANYONE_WITH_LINK, DriveApp.Permission.VIEW);
  // Предыдущий файл нужен устройствам до переключения Firebase, а также для проверки инцидентов.
  return out({id: file.getId()});
}

function setApp(info, props) {
  if (!info || !Number.isInteger(info.code) || info.code <= 0 || info.code > 2147483647 ||
      !/^https:\/\/drive\.usercontent\.google\.com\/download\?id=[A-Za-z0-9_-]+&export=download&confirm=t$/.test(info.url || ''))
    return {error: 'bad app'};

  const db = (props.getProperty('FIREBASE_DB_URL') || '').replace(/\/+$/, '');
  const group = props.getProperty('LEGACY_GROUP');
  if (!/^https:\/\/[A-Za-z0-9.-]+$/.test(db) || (group && !/^[A-Za-z0-9_-]+$/.test(group)))
    return {error: 'bad config'};
  const headers = {Authorization: 'Bearer ' + ScriptApp.getOAuthToken()};
  const lock = LockService.getScriptLock();
  lock.waitLock(30000);
  try {
    const paths = group ? ['app', 'g/' + group + '/app'] : ['app'];
    const update = {code: info.code, name: String(info.name || ''), url: info.url, notes: String(info.notes || '')};
    const patch = {};
    for (const path of paths) {
      const current = UrlFetchApp.fetch(db + '/' + path + '.json', {headers, muteHttpExceptions: true});
      if (current.getResponseCode() !== 200) return {error: 'read failed'};
      const existing = JSON.parse(current.getContentText());
      if (existing && existing.code >= info.code) return {error: 'version already announced'};
      patch[path] = update;
    }
    const result = UrlFetchApp.fetch(db + '/.json', {
      method: 'patch', contentType: 'application/json', payload: JSON.stringify(patch),
      headers, muteHttpExceptions: true
    });
    return {ok: result.getResponseCode() === 200};
  } finally {
    lock.releaseLock();
  }
}

function authorize() {
  ScriptApp.requireAllScopes(ScriptApp.AuthMode.FULL);
}

function out(body) {
  return ContentService.createTextOutput(JSON.stringify(body)).setMimeType(ContentService.MimeType.JSON);
}
