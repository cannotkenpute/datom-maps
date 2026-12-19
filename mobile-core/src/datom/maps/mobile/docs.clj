(ns datom.maps.mobile.docs
  "Detailed /docs page for the live datom.maps deployment. Pure data: a
  single HTML document describing what datom.maps is, how it works, the
  HTTP routes, the datom.world/d5 data model, deployment, and operation.
  No shell state, no I/O — `docs-page` returns HTML text."
  (:require [clojure.string :as str]))

(defn- esc [s]
  (-> (str (or s ""))
      (str/replace "&" "&amp;")
      (str/replace "<" "&lt;")
      (str/replace ">" "&gt;")))

(def ^:private head
  "<!doctype html>
<html lang=\"en\">
<head>
<meta charset=\"utf-8\">
<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">
<title>datom.maps — Documentation</title>
<meta name=\"description\" content=\"datom.maps: an open, decentralized global map built on the datom.world architecture. Architecture, d5 data model, HTTP API, deployment and operation.\">
<meta property=\"og:type\" content=\"website\">
<meta property=\"og:site_name\" content=\"datom.maps\">
<meta property=\"og:title\" content=\"datom.maps — Documentation\">
<meta property=\"og:description\" content=\"Architecture, d5 data model, HTTP API, deployment and operation of datom.maps.\">
<style>
:root{--bg:#f3f5f7;--panel:#ffffff;--ink:#151a20;--muted:#5f6b78;--faint:#8b95a1;--line:#e2e7ec;--line-2:#d0d7de;--accent:#0a5cd1;--accent-soft:#e7f0fd;--accent-ink:#0a4cab;--ok:#1a7f37;--ok-soft:#e8f5ec;--danger:#c5221f;--danger-soft:#fcecea;--warn:#8a5a00;--warn-soft:#fff4d6;--mono:ui-monospace,SFMono-Regular,\"SF Mono\",Menlo,Consolas,monospace;--radius:10px;--radius-sm:8px;--shadow-sm:0 1px 2px rgba(16,24,40,.06),0 1px 3px rgba(16,24,40,.08);--shadow-md:0 4px 14px rgba(16,24,40,.10),0 1px 3px rgba(16,24,40,.06)}
*{box-sizing:border-box}html,body{margin:0;padding:0;background:var(--bg);color:var(--ink);font:14px/1.55 system-ui,-apple-system,\"Segoe UI\",Roboto,Inter,Arial,sans-serif;-webkit-font-smoothing:antialiased}
a{color:var(--accent);text-decoration:none}a:hover{text-decoration:underline}
code,pre,kbd{font-family:var(--mono)}
code{background:#eef1f4;border:1px solid var(--line);border-radius:5px;padding:1px 5px;font-size:12.5px}
pre{background:#0d1a2d;color:#e6edf3;border-radius:var(--radius);padding:14px 16px;overflow:auto;font-size:12.5px;line-height:1.5;margin:12px 0}
pre code{background:none;border:0;padding:0;color:inherit;font-size:inherit}
.doc{max-width:960px;margin:0 auto;padding:24px 20px 80px}
.doc-head{padding:28px 0 8px}
.doc-head .crumb{font:600 11px var(--mono);letter-spacing:.08em;text-transform:uppercase;color:var(--accent)}
.doc-head h1{font-size:30px;font-weight:800;letter-spacing:-.5px;margin:6px 0 8px}
.doc-head .lede{font-size:16px;color:var(--muted);max-width:720px}
.chips{display:flex;gap:8px;flex-wrap:wrap;margin:14px 0 0}
.pill{display:inline-flex;align-items:center;gap:6px;border:1px solid var(--line-2);background:var(--panel);border-radius:999px;padding:4px 12px;font:600 12px var(--mono);color:var(--muted)}
.pill.on{border-color:transparent;background:var(--ok-soft);color:var(--ok)}
.pill.d5{border-color:transparent;background:var(--accent-soft);color:var(--accent-ink)}
.nav{position:sticky;top:0;z-index:10;display:flex;gap:4px;flex-wrap:wrap;background:rgba(243,245,247,.94);backdrop-filter:blur(6px);border-bottom:1px solid var(--line);padding:10px 0;margin:0 0 24px}
.nav a{font:600 12.5px var(--mono);color:var(--muted);padding:5px 10px;border-radius:7px}
.nav a:hover{background:var(--panel);color:var(--ink);text-decoration:none}
section{margin:0 0 40px}
h2{font-size:21px;font-weight:750;letter-spacing:-.3px;margin:0 0 4px;scroll-margin-top:64px}
h2 .anchor{color:var(--faint);font-weight:400;margin-left:8px;font-family:var(--mono);font-size:15px}
h2:hover .anchor{color:var(--accent)}
h3{font-size:15.5px;font-weight:700;margin:22px 0 6px}
p{margin:8px 0;color:var(--ink)}
.muted{color:var(--muted)}
.card{background:var(--panel);border:1px solid var(--line);border-radius:var(--radius);padding:16px 18px;margin:14px 0;box-shadow:var(--shadow-sm)}
.callout{border-left:4px solid var(--accent);background:var(--accent-soft);border-radius:0 var(--radius-sm) var(--radius-sm) 0;padding:12px 16px;margin:14px 0}
.callout.warn{border-left-color:#e0a01a;background:var(--warn-soft);color:var(--warn)}
.callout.ok{border-left-color:var(--ok);background:var(--ok-soft)}
.callout .t{font-weight:700;display:block;margin-bottom:3px}
table{border-collapse:collapse;width:100%;margin:14px 0;font-size:13px;background:var(--panel);border:1px solid var(--line);border-radius:var(--radius-sm);overflow:hidden}
th,td{text-align:left;padding:9px 12px;border-bottom:1px solid var(--line);vertical-align:top}
th{background:#f7f9fb;font:600 11.5px var(--mono);letter-spacing:.04em;text-transform:uppercase;color:var(--muted)}
tr:last-child td{border-bottom:0}
td code,th code{white-space:nowrap}
.route-verb{display:inline-block;font:700 10.5px var(--mono);padding:1px 6px;border-radius:5px;min-width:42px;text-align:center}
.get{background:#e8f5ec;color:#1a7f37}
.post{background:#e7f0fd;color:#0a4cab}
.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(240px,1fr));gap:12px;margin:14px 0}
.grid .card{margin:0}
.cap{font:600 11px var(--mono);text-transform:uppercase;letter-spacing:.05em;color:var(--faint);margin-bottom:6px}
.flow{font:12.5px var(--mono);color:var(--muted)}
.flow b{color:var(--accent-ink)}
.datum{font:12.5px var(--mono);background:#0d1a2d;color:#9ecbff;border-radius:6px;padding:6px 10px;overflow-x:auto;white-space:pre}
.footer{margin-top:48px;padding-top:18px;border-top:1px solid var(--line);color:var(--muted);font-size:12.5px}
.grid2{display:grid;grid-template-columns:1fr 1fr;gap:14px}
@media(max-width:680px){.grid2{grid-template-columns:1fr}}
</style>
</head>")

(def ^:private nav
  "<body><div class=\"doc\">
<header class=\"doc-head\">
  <div class=\"crumb\">datom.maps · live deployment</div>
  <h1>Documentation</h1>
  <p class=\"lede\">An open, decentralized global map and place-discovery application built on the <b>datom.world</b> architecture — everything is data, streams are the universal I/O boundary, and semantics emerge from interpreters over immutable tuples.</p>
  <div class=\"chips\">
    <span class=\"pill on\">● live node</span>
    <span class=\"pill d5\">datom.world/d5</span>
    <span class=\"pill\">dao.stream.http</span>
    <span class=\"pill\">Clojure · JVM</span>
    <span class=\"pill\">Jolt · iOS / Android</span>
    <span class=\"pill\">Algorand · Pera</span>
  </div>
</header>
<nav class=\"nav\">
  <a href=\"#overview\">Overview</a>
  <a href=\"#architecture\">Architecture</a>
  <a href=\"#data-model\">d5 data model</a>
  <a href=\"#requests\">Request flow</a>
  <a href=\"#api\">HTTP API</a>
  <a href=\"#accounts\">Accounts &amp; keys</a>
  <a href=\"#wallet\">Wallet &amp; token</a>
  <a href=\"#deploy\">Deploying</a>
  <a href=\"#operate\">Operating</a>
  <a href=\"#privacy\">Privacy &amp; terms</a>
  <a href=\"#license\">License</a>
</nav>")

(defn docs-page
  "The full HTML document for /docs (a String)."
  []
  (str head nav

"<section id=\"overview\">
<h2>Overview<a class=\"anchor\" href=\"#overview\">#</a></h2>
<p>datom.maps is a single shared Clojure core (<code>mobile-core/</code>) that drives three thin shells: a <b>JVM web/desktop app</b> served over the <code>dao.stream.http</code> boundary, a <b>native iOS</b> app (<code>ios-uikit-osm/</code>, pure UIKit + a custom OpenStreetMap renderer, zero Apple MapKit), and a <b>native Android</b> app (<code>android/</code>, Kotlin + OSMDroid + JNI). The core owns all product logic; the shells only render a declarative JSON view-model and forward user actions back as JSON events.</p>
<div class=\"grid\">
  <div class=\"card\"><div class=\"cap\">One core, many perspectives</div><p class=\"muted\" style=\"margin:0\">Catalog, search, contributions, wallet, cities and navigation state live once in <code>state.clj</code> / <code>catalog.clj</code> / <code>search.clj</code>. The web shell talks over <code>POST /dispatch</code> + <code>GET /view-model</code>; the native shells use a C FFI (<code>datom_mobile.h</code>).</p></div>
  <div class=\"card\"><div class=\"cap\">Decentralized, no operator</div><p class=\"muted\" style=\"margin:0\">There is no account database and no central operator. Each node runs the same software and answers its own URLs. You are identified by your self-custodied Algorand wallet.</p></div>
  <div class=\"card\"><div class=\"cap\">Portable datoms</div><p class=\"muted\" style=\"margin:0\">Your profile, saved places, and contributions export at any time as a canonical <code>datom.world/d5</code> document — content-addressed, self-describing, no lock-in.</p></div>
</div>
</section>

<section id=\"architecture\">
<h2>Architecture<a class=\"anchor\" href=\"#architecture\">#</a></h2>
<pre><code>datom-maps/
├── mobile-core/                  # shared Clojure core + dao.stream.http web server
│   ├── deps.edn                  # :dao-stream alias (clojure, data.json, http-kit)
│   ├── include/datom_mobile.h    # C FFI header shared by iOS + Android
│   ├── src/datom/maps/mobile/
│   │   ├── catalog.clj           # place loading, categories, deep-link parsing
│   │   ├── search.clj            # Unicode NFD / diacritic-normalized search
│   │   ├── state.clj             # pure event reducer + view-model projection
│   │   ├── contributions.clj     # review/photo validation, rate limiting, persistence
│   │   ├── wallet.clj            # Algorand/Pera state, ATLS (ASA 3804567837), d5 export
│   │   ├── cities.clj            # d5 cities catalog loader
│   │   ├── ffi.cljc              # state-machine orchestration + C FFI exports (Jolt)
│   │   ├── http_server.clj       # route handler + desktop web app
│   │   ├── http_dao.clj          # JVM entry: dao.stream.http boundary
│   │   └── docs.clj              # this page
│   ├── vendor/dao-stream/        # verbatim copies from sonwh98/datomworld (NOTICE.md)
│   └── test/                     # core tests
├── ios-uikit-osm/                # native iOS UIKit + custom OSM renderer
├── ios/resources/                # places.json, search.edn, cities.d5.json, icons
├── android/                      # native Android Kotlin + OSMDroid shell
└── .github/workflows/            # iOS IPA CI</code></pre>
<p>The web server is not a bespoke HTTP framework. It is a <b>boundary</b> from the datom.world repository: HTTP frames come in, effect tuples go out, mediated by the same <code>dao.stream</code> media abstraction used everywhere in datom.world.</p>
</section>

<section id=\"data-model\">
<h2>datom.world / d5 data model<a class=\"anchor\" href=\"#data-model\">#</a></h2>
<p>Persistent facts are immutable 5-tuples <code>[entity attribute value tx metadata]</code> — the <code>datom.world/d5</code> shape. They project down to the <code>d3</code> semantic floor <code>[subject attribute value]</code> and the <code>d1</code> content-addressing floor (<code>blake3</code>/<code>sha256</code> hashes). Map tiles from Overture Maps, OpenStreetMap and civic datasets are ingested into content-addressed d5 segments.</p>
<div class=\"datum\">[\"user:algo:<ADDR>\" \"profile/name\" \"Alice\" 1765152000 {\"protocol\":\"datom.world/d5\"}]</div>
<h3>Canonical documents</h3>
<table>
<thead><tr><th>Document</th><th>Entity</th><th>Served at</th></tr></thead>
<tbody>
<tr><td>Curated cities catalog</td><td><code>catalog:cities</code></td><td><code>GET /api/cities</code> (11 cities / 117 datoms)</td></tr>
<tr><td>Place catalog</td><td><code>places.json</code></td><td><code>GET /api/places</code></td></tr>
<tr><td>User state export</td><td><code>user:algo:&lt;addr&gt;</code></td><td>in-app → “Your data in datom.maps (d5)”</td></tr>
</tbody>
</table>
</section>

<section id=\"requests\">
<h2>Request flow<a class=\"anchor\" href=\"#requests\">#</a></h2>
<p class=\"flow\">host edge → <b>wire parser</b> (limits, framing, refusals) → <b>ingress ringbuffer</b> → owner loop calls <b>handler</b> → <b>egress ringbuffer</b> (<code>:http/head</code> / <code>:http/chunk</code> / <code>:http/end</code>) → http-kit socket</p>
<p>The handler is pure with respect to HTTP: it returns <code>{:status :headers :body}</code>. The boundary, the handler, and the medium are all swappable without touching one another.</p>
<div class=\"callout\"><span class=\"t\">Swappable seam</span>Point the boundary at a different medium (e.g. a durable log instead of a ringbuffer), or a different host edge (<code>dao.stream.http.jvm</code> vs another <code>:jolt</code>/<code>:cljs</code> listener), and the handler + UI need no change.</div>
</section>

<section id=\"api\">
<h2>HTTP API<a class=\"anchor\" href=\"#api\">#</a></h2>
<table>
<thead><tr><th>Route</th><th>Purpose</th></tr></thead>
<tbody>
<tr><td><span class=\"route-verb get\">GET</span> <code>/</code></td><td>Desktop web application (Leaflet map, rail, detail panel, Pera account)</td></tr>
<tr><td><span class=\"route-verb get\">GET</span> <code>/curated</code></td><td>Same app in Curated / Staff-picks mode with per-city OG/Twitter metadata</td></tr>
<tr><td><span class=\"route-verb get\">GET</span> <code>/docs</code></td><td>This documentation page</td></tr>
<tr><td><span class=\"route-verb get\">GET</span> <code>/account</code></td><td>Account &amp; API-key management page (sign in, key create/list/revoke, delete)</td></tr>
<tr><td><span class=\"route-verb get\">GET</span> <code>/api/cities</code></td><td><code>datom.world/d5</code> cities catalog (<code>X-Datom-Protocol: datom.world/d5</code>)</td></tr>
<tr><td><span class=\"route-verb get\">GET</span> <code>/api/places</code></td><td>Full place catalog JSON</td></tr>
<tr><td><span class=\"route-verb get\">GET</span> <code>/view-model</code></td><td>Current canonical view-model JSON</td></tr>
<tr><td><span class=\"route-verb post\">POST</span> <code>/dispatch</code></td><td>Apply a UI event (plain JSON body) → updated view-model</td></tr>
<tr><td><span class=\"route-verb get\">GET</span> <code>/api/datoms/query</code></td><td>Proxied to the global datom.world node</td></tr>
<tr><td><span class=\"route-verb get\">GET</span>/<span class=\"route-verb post\">POST</span> <code>/api/contribute/*</code></td><td>Contribution radius ingest + status, proxied to the global node</td></tr>
<tr><td><span class=\"route-verb get\">GET</span>/<span class=\"route-verb post\">POST</span> <code>/api/account/*</code></td><td>Pera/Algorand login, API keys, account deletion — see <a href=\"#accounts\">Accounts &amp; keys</a></td></tr>
<tr><td><span class=\"route-verb get\">GET</span> <code>/health</code></td><td><code>ok</code></td></tr>
</tbody>
</table>
<p class=\"muted\">Both <code>/dispatch</code> and <code>/view-model</code> speak the same JSON view-model the native apps consume over FFI — the web shell is just one more client of the shared core.</p>
</section>

<section id=\"accounts\">
<h2>Accounts &amp; API keys<a class=\"anchor\" href=\"#accounts\">#</a></h2>
<p>API accounts are self-custodied: an account is your <b>Algorand address</b> (58 base32 chars). Login is a challenge/response — request a nonce, sign it with your wallet key (Ed25519), and the server verifies the signature against the address. No passwords, no email, no external service. On login the node issues a random session cookie and you can mint API keys.</p>
<h3>Login</h3>
<pre><code>GET  /api/account/nonce?address=&lt;address&gt;
     -&gt; { ok, nonce, message, expires_in: 300 }
POST /api/account/verify   { address, nonce, signature }   (signature = base64url Ed25519 over `message`)
     -&gt; { ok, address, account, token } + Set-Cookie: dm_session=...</code></pre>
<h3>Account</h3>
<table>
<thead><tr><th>Route</th><th>Auth</th><th>Purpose</th></tr></thead>
<tbody>
<tr><td><span class=\"route-verb get\">GET</span> <code>/api/account/me</code></td><td>cookie</td><td>Account + key metadata</td></tr>
<tr><td><span class=\"route-verb post\">POST</span> <code>/api/account/keys</code></td><td>cookie</td><td>Mint a key <code>{name}</code> → secret shown <b>once</b> (<code>dm_…</code>)</td></tr>
<tr><td><span class=\"route-verb get\">GET</span> <code>/api/account/keys</code></td><td>cookie</td><td>List keys (metadata only — no secrets)</td></tr>
<tr><td><span class=\"route-verb post\">POST</span> <code>/api/account/keys/&lt;id&gt;/revoke</code></td><td>cookie</td><td>Revoke a key immediately</td></tr>
<tr><td><span class=\"route-verb get\">GET</span> <code>/api/account/whoami</code></td><td>API key</td><td>Authenticate with <code>X-API-Key: dm_…</code> → account + key</td></tr>
<tr><td><span class=\"route-verb post\">POST</span> <code>/api/account/delete</code></td><td>cookie</td><td>Delete the account <code>{confirm:\"delete\"}</code> — wipes keys + sessions</td></tr>
</tbody>
</table>
<div class=\"callout ok\"><span class=\"t\">Management page</span>Use the browser UI at <a href=\"/account\"><code>/account</code></a> to sign in with your Algorand address, create/list/revoke API keys and delete your account.</div>
<p class=\"muted\">API keys are random <code>dm_…</code> secrets; only their SHA-256 is stored, so a leaked store does not leak usable keys. Revocation is a timestamp — the key stops validating immediately. Account storage is <code>accounts.edn</code> in the node's storage dir, written atomically.</p>
</section>

<section id=\"wallet\">
<h2>Wallet &amp; token<a class=\"anchor\" href=\"#wallet\">#</a></h2>
<div class=\"grid2\">
<div class=\"card\"><div class=\"cap\">ATLS — Algorand Standard Asset</div><p style=\"margin:4px 0\"><code>3804567837</code> · <b>Atlas</b> · 0 decimals · 100,000 total supply on Algorand Mainnet.</p><p class=\"muted\" style=\"margin:6px 0 0\">Reviewing a place costs 5 ATLS. All ATLS is routed to the rewards treasury <code>57NTVFQ…V33734</code>, which also distributes contributor rewards.</p></div>
<div class=\"card\"><div class=\"cap\">Pera Wallet login</div><p style=\"margin:4px 0\">Connect via WalletConnect (QR on desktop, deep-link on mobile) or paste any 58-character Algorand address to view live on-chain ATLS/ALGO balances.</p><p class=\"muted\" style=\"margin:6px 0 0\">Private keys never leave your device or Pera. The node only ever sees your public address.</p></div>
</div>
</section>

<section id=\"deploy\">
<h2>Deploying<a class=\"anchor\" href=\"#deploy\">#</a></h2>
<h3>Prerequisites</h3>
<p><b>Java 17+</b> for the <code>dao.stream.http</code> web server. <b>Clojure CLI</b> (optional — you can run from jars). <b>Jolt v0.8.32+</b> only for the iOS/Android shells.</p>
<pre><code>git clone https://github.com/cannotkenpute/datom-maps.git
cd datom-maps/mobile-core
clojure -M:dao-stream -m datom.maps.mobile.http-dao 8788</code></pre>
<p>Then open <code>http://127.0.0.1:8788</code>. To run from jars without the Clojure CLI (e.g. against a local <code>~/.m2</code>):</p>
<pre><code>DATOM_STORAGE_DIR=/tmp/datom-maps java -cp \"$CP\" clojure.main -m datom.maps.mobile.http-dao 8788</code></pre>
<h3>Environment</h3>
<table>
<thead><tr><th>Variable</th><th>Default</th><th>Meaning</th></tr></thead>
<tbody>
<tr><td><code>DATOM_STORAGE_DIR</code></td><td><code>/tmp/datom-mobile-dao-stream</code></td><td>Local state: contributions, wallet, saved places, settings (EDN)</td></tr>
<tr><td><code>DATOM_MAPS_HOST</code></td><td><code>0.0.0.0</code></td><td>Bind address</td></tr>
<tr><td><code>DATOM_PLACES_PATH</code></td><td><code>../ios/resources/places.json</code></td><td>Place catalog</td></tr>
<tr><td><code>DATOM_CITIES_PATH</code></td><td><code>../ios/resources/cities.d5.json</code></td><td>Curated cities d5 document</td></tr>
</tbody>
</table>
</section>

<section id=\"operate\">
<h2>Operating<a class=\"anchor\" href=\"#operate\">#</a></h2>
<div class=\"callout warn\"><span class=\"t\">You run your own node</span>Every running instance is operated by whoever runs it. No one else can control the data on your node, and no one else can recover it for you — keep your own backups.</div>
<div class=\"grid\">
<div class=\"card\"><div class=\"cap\">Health</div><p class=\"muted\" style=\"margin:0\"><code>GET /health</code> → <code>ok</code>. Watch it for the node to confirm the boundary is serving.</p></div>
<div class=\"card\"><div class=\"cap\">State on disk</div><p class=\"muted\" style=\"margin:0\">All durable state is under <code>DATOM_STORAGE_DIR</code>. Back it up to preserve profiles, saved places, contributions and settings.</p></div>
<div class=\"card\"><div class=\"cap\">Attributions</div><p class=\"muted\" style=\"margin:0\">Map data: Overture Maps, OpenStreetMap (ODbL). Routing/tiles/geocoding: Esri, OpenTopoMap, OSRM, Nominatim. Photos: Unsplash.</p></div>
</div>
</section>

<section id=\"privacy\">
<h2>Privacy &amp; terms<a class=\"anchor\" href=\"#privacy\">#</a></h2>
<p>datom.maps has no central operator, no account database and no analytics. Your data lives on the node you use (or in the datom.world streams you publish to), is identified by your self-custodied Algorand wallet, and is exportable as <code>datom.world/d5</code> datoms at any time. <b>No one except you can control it.</b> Published datoms and on-chain payments are public and permanent.</p>
<p><a href=\"https://github.com/cannotkenpute/datom-maps/blob/datom-maps-global/TERMS.md\">Terms of Service</a> · <a href=\"https://github.com/cannotkenpute/datom-maps/blob/datom-maps-global/PRIVACY.md\">Privacy Policy</a></p>
</section>

<section id=\"license\">
<h2>License<a class=\"anchor\" href=\"#license\">#</a></h2>
<p>Released into the public domain under <b>The Unlicense</b> (<code>SPDX: Unlicense</code>). The vendored <code>mobile-core/vendor/dao-stream/</code> files retain their upstream datom.world license (GPL-2.0 with license exception). Third-party map datasets (OpenStreetMap under ODbL, Overture Maps) retain their respective licenses.</p>
</section>

<footer class=\"footer\">© datom.maps · built on datom.world · <a href=\"/\">open the map</a> · <a href=\"/curated\">curated</a> · <a href=\"/account\">account &amp; API keys</a></footer>
</div></body></html>"))
