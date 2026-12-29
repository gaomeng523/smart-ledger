const test = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');

const source = fs.readFileSync(require.resolve('../miniprogram/config/env'), 'utf8');
function readConfig(miniProgram) {
  const module = { exports: {} };
  const wx = miniProgram && { getAccountInfoSync: () => ({ miniProgram }) };
  vm.runInNewContext(source, { module, wx });
  return module.exports;
}

test('开发版及未知环境不默认请求线上接口', () => {
  for (const envVersion of ['develop', 'unknown', undefined]) {
    const config = readConfig(envVersion && { envVersion });
    assert.equal(config.ENV, 'dev');
    assert.equal(config.BASE_URL, 'http://127.0.0.1:8080');
  }
});

test('体验版连接正式服务，正式版显示微信返回的版本', () => {
  const trial = readConfig({ envVersion: 'trial' });
  const release = readConfig({ envVersion: 'release', version: '9.8.7' });
  assert.equal(trial.ENV, 'prod');
  assert.equal(release.ENV, 'prod');
  assert.match(trial.BASE_URL, /^https:/);
  assert.equal(trial.BASE_URL, release.BASE_URL);
  assert.equal(trial.VERSION, readConfig().VERSION);
  assert.equal(release.VERSION, '9.8.7');
});
