import http from 'node:http';
import https from 'node:https';
import { readFileSync } from 'node:fs';

const upstream = new URL(process.env.STOCKFLOW_FRONTEND_UPSTREAM ?? 'http://127.0.0.1:4201');
const pfxPath = process.env.STOCKFLOW_TLS_PFX;
const passphrase = process.env.STOCKFLOW_TLS_PFX_PASSWORD;
if (!pfxPath || !passphrase) throw new Error('Protected local HTTPS certificate configuration is unavailable.');

const pfx = readFileSync(pfxPath);
const server = https.createServer({ pfx, passphrase, minVersion: 'TLSv1.2' }, (request, response) => {
  const proxy = http.request({
    hostname: upstream.hostname,
    port: upstream.port,
    method: request.method,
    path: request.url,
    headers: { ...request.headers, host: `${upstream.hostname}:${upstream.port}` },
  }, (upstreamResponse) => {
    response.writeHead(upstreamResponse.statusCode ?? 502, upstreamResponse.headers);
    upstreamResponse.pipe(response);
  });
  proxy.on('error', () => {
    if (!response.headersSent) response.writeHead(502, { 'Content-Type': 'text/plain; charset=utf-8' });
    response.end('The local StockFlow development server is unavailable.');
  });
  request.pipe(proxy);
});

server.on('upgrade', (request, client, head) => {
  const proxy = http.request({
    hostname: upstream.hostname,
    port: upstream.port,
    method: 'GET',
    path: request.url,
    headers: { ...request.headers, host: `${upstream.hostname}:${upstream.port}` },
  });
  proxy.on('upgrade', (response, socket, upstreamHead) => {
    const headers = Object.entries(response.headers).flatMap(([name, value]) =>
      (Array.isArray(value) ? value : [value]).map((item) => `${name}: ${item}`));
    client.write(`HTTP/1.1 ${response.statusCode} ${response.statusMessage}\r\n${headers.join('\r\n')}\r\n\r\n`);
    if (upstreamHead.length) client.write(upstreamHead);
    if (head.length) socket.write(head);
    socket.pipe(client);
    client.pipe(socket);
  });
  proxy.on('error', () => client.destroy());
  proxy.end();
});

server.listen(4200, '::1', () => console.log('StockFlow HTTPS frontend: https://localhost:4200'));
server.on('error', (error) => { console.error(`StockFlow HTTPS frontend failed: ${error.message}`); process.exitCode = 1; });
for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => server.close(() => process.exit(0)));
}
pfx.fill(0);
delete process.env.STOCKFLOW_TLS_PFX_PASSWORD;
