import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';
import assert from 'node:assert/strict';
import { test } from 'node:test';

const source = path => readFileSync(new URL('../apps-script/' + path, import.meta.url), 'utf8');

test('Geely distinguishes displayed percentages from fractional values', () => {
  const { pct } = runInNewContext(source('Code.gs') + '\n({pct})');
  assert.equal(pct('1%'), 1);
  assert.equal(pct('0,5%'), 1);
  assert.equal(pct('0,42'), 42);
  assert.equal(pct('42'), 42);
});

test('uploader refuses rollback and writes both paths with one request', () => {
  const state = { current: 42, writes: [], held: false };
  const props = { getProperty: key => ({
    FIREBASE_DB_URL: 'https://example.invalid',
    LEGACY_GROUP: 'legacy-demo',
  })[key] };
  const { setApp } = runInNewContext(source('uploader/Code.gs') + '\n({setApp})', {
    ScriptApp: { getOAuthToken: () => 'test-oauth' },
    LockService: {
      getScriptLock: () => ({
        waitLock() { assert.equal(state.held, false); state.held = true; },
        releaseLock() { assert.equal(state.held, true); state.held = false; },
      }),
    },
    UrlFetchApp: {
      fetch(url, options) {
        assert.equal(state.held, true);
        if (options.method === 'patch') state.writes.push([url, JSON.parse(options.payload)]);
        return { getResponseCode: () => 200, getContentText: () => JSON.stringify({ code: state.current }) };
      },
    },
  });
  const url = 'https://drive.usercontent.google.com/download?id=test&export=download&confirm=t';
  assert.equal(setApp({ code: 42, url }, props).error, 'version already announced');
  assert.equal(state.writes.length, 0);
  const update = { code: 44, name: '0.44', url, notes: '' };
  assert.equal(setApp(update, props).ok, true);
  assert.deepEqual(state.writes, [['https://example.invalid/.json', {
    app: update,
    'g/legacy-demo/app': update,
  }]]);
  assert.equal(state.held, false);
});

test('deployment status requires the rotated token and matching Firebase target', () => {
  const props = new Map([['UPLOAD_TOKEN', 'new-test-token'], ['FIREBASE_DB_URL', 'https://example.invalid']]);
  const { doPost } = runInNewContext(source('uploader/Code.gs') + '\n({doPost})', {
    PropertiesService: { getScriptProperties: () => ({ getProperty: key => props.get(key) }) },
    ContentService: {
      createTextOutput: text => ({ setMimeType: () => JSON.parse(text) }),
      MimeType: { JSON: 'json' },
    },
  });
  const request = (token, db) => doPost({postData: {contents: JSON.stringify({action: 'status', token, db})}});
  assert.deepEqual(request('old-test-token', 'https://example.invalid'), {error: 'auth'});
  assert.deepEqual(request('new-test-token', 'https://wrong.invalid'), {error: 'bad config'});
  assert.deepEqual(request('new-test-token', 'https://example.invalid/'), {protocol: 2});
});
