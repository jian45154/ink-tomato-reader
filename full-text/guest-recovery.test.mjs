import assert from 'node:assert/strict';
import test from 'node:test';
import { shouldRenewGuest } from './guest-recovery.mjs';

test('renews a stale anonymous device after the full-text endpoint stops returning JSON', () => {
  assert.equal(shouldRenewGuest({
    status: 200, code: -1, path: '/reading/reader/full/v', message: '响应不是 JSON'
  }, 0, 100_000), true);
  assert.equal(shouldRenewGuest({
    status: 200, code: 1, path: '/reading/reader/full/v', message: '响应不是JSON'
  }, 0, 100_000), true);
});

test('does not reset the anonymous identity for unrelated failures or too frequently', () => {
  const error = { status: 200, code: -1, path: '/reading/reader/full/v', message: '响应不是 JSON' };
  assert.equal(shouldRenewGuest(error, 50_000, 100_000), false);
  assert.equal(shouldRenewGuest({ ...error, path: '/some/other/api' }, 0, 100_000), false);
  assert.equal(shouldRenewGuest({ ...error, status: 500 }, 0, 100_000), false);
});
