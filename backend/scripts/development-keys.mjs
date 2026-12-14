import { execFileSync } from 'node:child_process';
import { generateKeyPairSync, X509Certificate } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';
import { createSecureContext } from 'node:tls';

const [action, directory] = process.argv.slice(2);
process.chdir(directory);
const passphrase = process.env.STOCKFLOW_TLS_PFX_PASSWORD;
if (!passphrase) throw new Error('Missing local keystore password.');

if (action === 'create') {
  const keys = generateKeyPairSync('rsa', { modulusLength: 3072 });
  writeFileSync('jwt-private.pem', keys.privateKey.export({ type: 'pkcs8', format: 'pem' }), { flag: 'wx' });
  writeFileSync('jwt-public.pem', keys.publicKey.export({ type: 'spki', format: 'pem' }), { flag: 'wx' });
}

if (action === 'create' || action === 'renew') {
  const store = ['-keystore', 'localhost.pfx', '-storetype', 'PKCS12',
    '-storepass:env', 'STOCKFLOW_TLS_PFX_PASSWORD', '-alias', 'localhost'];
  execFileSync('keytool', ['-genkeypair', ...store, '-keyalg', 'RSA', '-keysize', '3072',
    '-dname', 'CN=localhost', '-validity', '180', '-ext', 'SAN=dns:localhost',
    '-ext', 'BC=ca:false', '-ext', 'EKU=serverAuth']);
  const pem = execFileSync('keytool', ['-exportcert', ...store, '-rfc']);
  writeFileSync('localhost.pem', pem, { flag: 'wx' });
  writeFileSync('localhost.cer', new X509Certificate(pem).raw, { flag: 'wx' });
}

const cert = new X509Certificate(readFileSync('localhost.pem'));
if (cert.ca || cert.subjectAltName !== 'DNS:localhost' || !cert.verify(cert.publicKey) ||
    !cert.raw.equals(readFileSync('localhost.cer')) ||
    Date.now() < Date.parse(cert.validFrom) || Date.now() >= Date.parse(cert.validTo)) {
  throw new Error('Invalid or expired localhost certificate.');
}
createSecureContext({ pfx: readFileSync('localhost.pfx'), passphrase });
console.log(cert.fingerprint256);
