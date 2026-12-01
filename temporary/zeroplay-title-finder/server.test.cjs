const {test} = require('node:test');
const assert = require('node:assert/strict');
const {once} = require('node:events');
const {createServer} = require('./server.cjs');
test('historical UI and API adapters', async () => {
  const server = createServer().listen(0, '127.0.0.1');
  await once(server, 'listening');
  const base = 'http://127.0.0.1:' + server.address().port;
  try {
    const html = await (await fetch(base)).text();
    assert.match(html, /Start continuous search/);
    assert.match(html, /async function findTitleServers/);
    assert.match(html, /function groupStreamsByServer/);
    assert.equal((await (await fetch(base + '/healthz')).json()).source, '9873596aa5cfa36fb8a489b179b2a1241ef7c689');
    assert.equal((await fetch(base + '/api/extract?mode=invalid')).status, 400);
    assert.equal((await fetch(base + '/api/extract', {method: 'POST'})).status, 405);
    assert.equal((await fetch(base + '/api/debrid', {method:'POST', body:'{}'})).status, 404);
    assert.equal((await fetch(base + '/api/not-found')).status, 404);
  } finally { await new Promise(resolve => server.close(resolve)); }
});
