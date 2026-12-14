import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createPrivateKey, createPublicKey, randomBytes, X509Certificate } from 'node:crypto';
import { mkdtempSync, readFileSync, unlinkSync, rmdirSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

test('independent keys, localhost pin, wrong password, tampering and renewal', () => {
  const dir = mkdtempSync(join(tmpdir(), 'sf-key-test-'));
  const helper = fileURLToPath(new URL('../development-keys.mjs', import.meta.url));
  const password = randomBytes(32).toString('hex');
  const run = (action, secret = password) => execFileSync(process.execPath, [helper, action, dir], {
    env: { ...process.env, STOCKFLOW_TLS_PFX_PASSWORD: secret },
    stdio: ['ignore', 'pipe', 'pipe'],
  }).toString().trim();
  const tlsFiles = ['localhost.pem', 'localhost.cer', 'localhost.pfx'];
  try {
    const pin = run('create');
    const cert = new X509Certificate(readFileSync(join(dir, 'localhost.cer')));
    assert.equal(cert.fingerprint256, pin);
    assert.equal(cert.checkHost('localhost'), 'localhost');
    const jwt = createPrivateKey(readFileSync(join(dir, 'jwt-private.pem')));
    assert(createPublicKey(jwt).equals(createPublicKey(readFileSync(join(dir, 'jwt-public.pem')))));
    assert(!cert.publicKey.equals(createPublicKey(jwt)));
    assert.equal(run('check'), pin);
    assert.throws(() => run('check', 'incorrect'));
    assert.throws(() => run('create'));
    writeFileSync(join(dir, 'localhost.cer'), 'tampered');
    assert.throws(() => run('check'));
    for (const name of tlsFiles) unlinkSync(join(dir, name));
    assert.notEqual(run('renew'), pin);
    assert(createPublicKey(jwt).equals(createPublicKey(readFileSync(join(dir, 'jwt-public.pem')))));
  } finally {
    for (const name of [...tlsFiles, 'jwt-private.pem', 'jwt-public.pem']) {
      try { unlinkSync(join(dir, name)); } catch (error) { if (error.code !== 'ENOENT') throw error; }
    }
    rmdirSync(dir);
  }
});
