'use strict';
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const handlers = Object.fromEntries(['extract', 'tmdb'].map(name => ['/api/' + name, require('./api/' + name + '.js')]));
const index = fs.readFileSync(path.join(__dirname, 'index.html'));
function createServer() {
  return http.createServer(async (req, res) => {
    res.setHeader('X-Content-Type-Options', 'nosniff');
    res.status = code => { res.statusCode = code; return res; };
    res.json = data => { res.setHeader('Content-Type', 'application/json; charset=utf-8'); res.end(JSON.stringify(data)); };
    try {
      const url = new URL(req.url, 'http://server.invalid');
      if (url.pathname === '/healthz') return res.json({ok: true, source: '9873596aa5cfa36fb8a489b179b2a1241ef7c689'});
      const handler = handlers[url.pathname];
      if (handler) {
        req.query = Object.fromEntries(url.searchParams);
        if (req.method === 'POST') {
          const chunks = []; let size = 0;
          for await (const chunk of req) {
            size += chunk.length;
            if (size > 16384) return res.status(413).json({error: 'Body too large'});
            chunks.push(chunk);
          }
          req.body = Buffer.concat(chunks).toString('utf8');
        }
        return await handler(req, res);
      }
      if (url.pathname.startsWith('/api/')) return res.status(404).json({error: 'Not found'});
      if (req.method !== 'GET' && req.method !== 'HEAD') return res.status(405).json({error: 'Method not allowed'});
      res.setHeader('Content-Type', 'text/html; charset=utf-8');
      res.end(req.method === 'HEAD' ? undefined : index);
    } catch {
      if (!res.headersSent) res.status(500).json({error: 'Request failed'});
      else res.end();
    }
  });
}
if (require.main === module) createServer().listen(process.env.PORT || 3000, '0.0.0.0', () => console.log('ZeroPlay title-specific finder listening on port ' + (process.env.PORT || 3000)));
module.exports = {createServer};
