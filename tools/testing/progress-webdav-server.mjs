// Local-only WebDAV fixture. Never use real credentials; two Android emulators use test/test.
import http from "node:http";
import { createHash } from "node:crypto";

const files = new Map();
const directories = new Set(["/dav/"]);
const counts = { PUT: 0, GET: 0, PROPFIND: 0, MKCOL: 0 };
let mode = "normal";
const etag = data => `"${createHash("sha256").update(data).digest("hex")}"`;
const server = http.createServer(async (req, res) => {
  const path = new URL(req.url, "http://localhost").pathname;
  if (path === "/__control" && req.socket.remoteAddress?.includes("127.0.0.1")) {
    if (req.method === "POST") {
      let body = ""; for await (const chunk of req) body += chunk;
      mode = JSON.parse(body).mode;
    }
    res.setHeader("Content-Type", "application/json");
    res.end(JSON.stringify({ mode, counts, files: [...files].map(([path, data]) => ({ path, event: JSON.parse(data) })) }));
    return;
  }
  if (req.headers.authorization !== "Basic " + Buffer.from("test:test").toString("base64")) {
    res.writeHead(401); res.end(); return;
  }
  if (mode === "offline") { res.writeHead(503); res.end(); return; }
  if (req.method in counts) counts[req.method]++;
  if (req.method === "MKCOL") {
    const exists = directories.has(path);
    directories.add(path); res.writeHead(exists ? 405 : 201); res.end();
  } else if (req.method === "PROPFIND") {
    if (!directories.has(path)) { res.writeHead(404); res.end(); return; }
    const children = [...files.keys()].filter(p => p.startsWith(path) && !p.slice(path.length).includes("/"));
    const response = p => `<d:response><d:href>${p}</d:href><d:status>HTTP/1.1 200 OK</d:status></d:response>`;
    res.writeHead(207, { "Content-Type": "application/xml" });
    res.end(`<d:multistatus xmlns:d="DAV:">${[path, ...children].map(response).join("")}</d:multistatus>`);
  } else if (req.method === "GET") {
    const data = files.get(path);
    if (!data) { res.writeHead(404); res.end(); return; }
    res.writeHead(200, { ETag: (mode === "weakEtag" ? "W/" : "") + etag(data), "Content-Type": "application/json" });
    res.end(data);
  } else if (req.method === "PUT") {
    let body = ""; for await (const chunk of req) body += chunk;
    const previous = files.get(path);
    if ((req.headers["if-none-match"] === "*" && previous) ||
        (req.headers["if-match"] && (!previous || req.headers["if-match"] !== etag(previous))) || mode === "preconditionOnce") {
      if (mode === "preconditionOnce") mode = "normal";
      res.writeHead(412); res.end(); return;
    }
    if (!req.headers["if-match"] && !req.headers["if-none-match"]) { res.writeHead(428); res.end(); return; }
    files.set(path, body);
    if (mode === "dropPut") { req.socket.destroy(); return; }
    res.writeHead(previous ? 204 : 201, { ETag: etag(body) }); res.end();
  } else { res.writeHead(405); res.end(); }
});
server.listen(Number(process.env.PORT || 18991), "127.0.0.1", () => process.stdout.write("WebDAV test server ready\n"));
