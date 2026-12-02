from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit, unquote, parse_qs
import json, os, subprocess, threading, unicodedata, re
from local_support import project_hours, inject_preview
from contributions import ContributionStore, handle_http
from category_groups import load_mapping, group_place
from wallet_auth import WalletStore, handle_wallet_http
from wallet_account import handle_wallet_account_http

ROOT = Path(__file__).resolve().parent
LEGACY = ROOT.parent / 'chinatown-maps-data' / 'webapp'
def norm(s):
    return ''.join(c for c in unicodedata.normalize('NFD', s.lower()) if not unicodedata.category(c).startswith('M')).replace('đ', 'd')

places = json.loads((LEGACY / 'places.json').read_text())
snapshot = ROOT / 'current-datoms.json'
if snapshot.exists():
    places = project_hours(places, json.loads(snapshot.read_text()))
category_mapping = load_mapping(ROOT / 'category_group_events.jsonl')
places = [group_place(p, category_mapping) for p in places]
places_by_id = {p['id']: p for p in places}
contribution_store = ContributionStore(private_dir=Path(os.environ.get('DATOM_MAPS_CONTRIBUTIONS_DIR', str(Path.home() / '.local/share/jolt-map-contributions'))))
wallet_store = WalletStore(Path(os.environ.get('DATOM_MAPS_WALLET_DIR', str(Path.home() / '.local/share/jolt-map-wallets'))))
rows = [[norm(' '.join(str(p[k]) for k in ('name','brand','category','canonical','address') if p.get(k))), p.get('category_group') or '', 'datom.maps', p.get('status') or ''] for p in places]
(ROOT / 'places-index.edn').write_text(json.dumps(rows, ensure_ascii=False))
jolt = os.environ.get('JOLT_BIN', str(Path.home() / '.hermes/cache/scratch/jolt-probe-0832/jolt-v0.8.32-aarch64-macos/jolt'))
engine = subprocess.Popen([jolt, 'search-server.clj'], cwd=ROOT, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, encoding='utf-8')
if engine.stdout.readline().strip() != 'READY':
    raise RuntimeError('Native Jolt did not initialize')
lock = threading.Lock()

html = (LEGACY / 'index.html').read_text()
html = html.replace('if (p.category) cats[p.category] = true;', 'if (p.category_group) cats[p.category_group] = true;')
html = html.replace('Object.keys(cats).sort().forEach', "Object.keys(cats).sort(function(a,b) { var order = ['Food & Drink','Shopping','Groceries & Markets','Health & Wellness','Travel & Transport']; var x = order.indexOf(a), y = order.indexOf(b); return (x < 0 ? 99 : x) - (y < 0 ? 99 : y) || a.localeCompare(b); }).forEach")
html = html.replace('<script src="/maps/vendor/leaflet/leaflet.js">', '<script src="/maps/bridge.js"></script><script src="/maps/vendor/leaflet/leaflet.js">', 1)
html = html.replace('  function applyFilters() {','  var revision = 0;\n  async function applyFilters() {\n    var rev = ++revision;',1)
a = html.index('    var norm = function')
b = html.index('    out.sort', a)
html = html[:a] + '''    var out;
    try { out = await window.datomJoltSearch(PLACES, q, cat, src, st); }
    catch (err) {
      if (rev === revision) document.getElementById('count').textContent = 'Jolt search failed: ' + err.message;
      console.error(err);
      return;
    }
    if (rev !== revision) return;
''' + html[b:]
html = html.replace('    applyFilters();\n  }\n\n  function setMobileView', '    return applyFilters();\n  }\n\n  function setMobileView')
html = html.replace("'popstate', function ()", "'popstate', async function ()").replace('if (!markersById[id]) resetFilters();','if (!markersById[id]) await resetFilters();')
html = html.replace(']).then(function (data) {',']).then(async function (data) {').replace('    applyFilters();\n    var sharedId', '    await applyFilters();\n    var sharedId')
a = html.index("    h += '<section class=\"contributions\"")
b = html.index('    return h',a)
html = html[:a] + html[b:]
a = html.index('  function setupContributions(')
b = html.index('  function renderMarkers',a)
html = html[:a] + html[b:]
html = html.replace("      m.on('popupopen', function () { setupContributions(m, p); });\n", "      m.on('popupopen', function () { var popup = m.getPopup(); window.JoltContributions.attach(popup.getElement().querySelector('.leaflet-popup-content'), p.id); });\n")
html = html.replace('m.bindPopup(popupHTML(p));', 'm.placeData = p;\n      m.bindPopup(popupHTML(p), { maxWidth: 360, minWidth: 280, maxHeight: 460 });')
html = html.replace('</head>', '<link rel="stylesheet" href="/maps/contributions-ui.css"><link rel="stylesheet" href="/maps/category-pills.css"><link rel="stylesheet" href="/maps/account-ui.css"><link rel="stylesheet" href="/maps/wallet-view.css"><script src="/maps/category-pills.js" defer></script><script src="/maps/pera-connect.js" defer></script><script src="/maps/account-adapter.js?v=1" defer></script><script src="/maps/qrcode.js" defer></script><script src="/maps/jsQR.js" defer></script><script src="/maps/algosdk.js" defer></script><script src="/maps/wallet-view.js?v=1" defer></script><script src="/maps/account-ui.js?v=2" defer></script></head>', 1)
html = html.replace('<script src="/maps/bridge.js">', '<script src="/maps/contributions-ui.js"></script><script src="/maps/bridge.js">', 1)
html = html.replace('      \'<a class="share-url" href="\' + esc(url) + \'">\' + esc(url) + \'</a>\' +\n', '', 1)
html = html.replace("    function fallback() { status.textContent = 'Copy the link above to share.'; }", """    function fallback() {
      var field = document.createElement('textarea');
      field.value = url;
      field.readOnly = true;
      field.style.cssText = 'position:fixed;left:-9999px;top:0';
      document.body.appendChild(field);
      field.select();
      var copied = false;
      try { copied = document.execCommand('copy'); } catch (_) {}
      field.remove();
      button.focus();
      status.textContent = copied ? 'Link copied.' : 'Could not copy the link. Try again.';
    }""", 1)
page = html.encode()
mobile_html = html.replace('@media (max-width: 760px)', '@media all', 1)
mobile_html = mobile_html.replace("window.matchMedia('(max-width: 760px)')", "window.matchMedia('all')", 1)
mobile_html = mobile_html.replace("'/maps/' + encodeURIComponent(id)", "'/maps/mobile/' + encodeURIComponent(id)")
mobile_html = mobile_html.replace(r'/^\/maps\/([^/]+)', r'/^\/maps\/mobile\/([^/]+)')
mobile_html = mobile_html.replace('</head>', '''<style>
  html { display:grid; place-items:center; background:#e6ebef; }
  body { box-sizing:border-box; position:relative; width:min(410px, calc(100vw - 24px)); height:min(840px, calc(100dvh - 24px)); border:8px solid #182027; border-radius:38px; overflow:hidden; box-shadow:0 18px 55px #18202740; }
  .phone-status { flex:none; height:27px; display:flex; align-items:center; justify-content:space-between; padding:0 19px; color:#182027; background:#fff; font:600 11px system-ui; position:relative; }
  .phone-status::after { content:""; position:absolute; top:5px; left:50%; transform:translateX(-50%); width:68px; height:15px; border-radius:12px; background:#182027; }
  .phone-home { flex:none; height:15px; display:grid; place-items:center; background:#fff; }
  .phone-home::after { content:""; width:105px; height:4px; border-radius:8px; background:#182027; }
  @media(max-width:435px) { body {width:100vw;height:100dvh;border:0;border-radius:0;box-shadow:none;} }
</style></head>''', 1)
mobile_html = mobile_html.replace('<body>', '<body><div class="phone-status" aria-hidden="true"><span>9:41</span><span>▮▮▮ ▰</span></div>', 1)
mobile_html = mobile_html.replace('<script src="/maps/bridge.js">', '<div class="phone-home" aria-hidden="true"></div><script src="/maps/place-sheet.js"></script><script src="/maps/bridge.js">', 1)
mobile_html = mobile_html.replace("  document.getElementById('search').addEventListener('input', applyFilters);", """  document.getElementById('search').addEventListener('input', function () {
    if (this.value.trim() && mobileView !== 'list') setMobileView('list');
    applyFilters();
  });""", 1)
mobile_html = mobile_html.replace('</head>', '<link rel="stylesheet" href="/maps/place-sheet.css"><link rel="stylesheet" href="/maps/field-guide.css"></head>', 1)
mobile_html = mobile_html.replace('<span class="sub">Philadelphia Chinatown</span>', '<span class="guide-title">Chinatown</span><span class="sub">datom.maps · Philadelphia</span>', 1)
mobile_html = mobile_html.replace('☰ List', 'List').replace('🗺 Map', 'Map')
mobile_html = mobile_html.replace('<div class="phone-home"', '''<nav class="guide-nav" aria-label="Map navigation">
<button type="button" data-guide="map" aria-current="page"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M3 6l6-3 6 3 6-3v15l-6 3-6-3-6 3zM9 3v15m6-12v15"/></svg>Explore</button>
<button type="button" data-guide="you" aria-haspopup="dialog"><svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="8" r="3"/><path d="M5 20v-2a7 7 0 0114 0v2"/></svg>You</button>
<button type="button" data-guide="contribute" aria-haspopup="dialog"><svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="9"/><path d="M12 8v8m-4-4h8"/></svg>Contribute</button>
</nav><dialog class="guide-profile guide-contribute" aria-labelledby="guide-contribute-title"><h2 id="guide-contribute-title">Contribute to the map</h2><p>Select a place on the map to submit a review or photo.</p><form method="dialog"><button type="submit">Done</button></form></dialog><dialog class="guide-profile guide-guest" aria-labelledby="guide-profile-title"><h2 id="guide-profile-title">Your profile</h2><p>You’re exploring as a guest. Profiles aren’t available in this preview.</p><form method="dialog"><button type="submit">Done</button></form></dialog><div class="phone-home"''', 1)
mobile_html = mobile_html.replace("    mobileView = v;", """    mobileView = v;
    document.querySelectorAll('[data-guide=map]').forEach(function (button) {
      if (v === 'map') button.setAttribute('aria-current', 'page');
      else button.removeAttribute('aria-current');
    });
    if (v === 'map') guideFilters(false);""", 1)
mobile_html = mobile_html.replace('<div class="search-wrap">', '''<button class="guide-account" type="button" aria-label="Profile" aria-haspopup="dialog"><svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="8" r="3"/><path d="M5 20v-2a7 7 0 0114 0v2"/></svg></button><div class="search-wrap">''', 1)
mobile_html = mobile_html.replace('  // boot', '''  document.querySelector('.guide-account').addEventListener('click', function (event) {
    event.stopPropagation();
    document.querySelector('[data-account-toggle]').click();
  });
  function guideFilters(show) {
    document.querySelector('.filters').classList.toggle('guide-filters-open', show);
  }
  document.querySelector('.guide-nav').addEventListener('click', function (event) {
    var button = event.target.closest('[data-guide]');
    if (!button) return;
    var target = button.dataset.guide;
    if (target === 'contribute') document.querySelector('.guide-contribute').showModal();
    else if (target === 'you') {
      event.stopPropagation();
      var accountToggle = document.querySelector('[data-account-toggle]');
      if (accountToggle) accountToggle.click();
      else document.querySelector('.guide-guest').showModal();
    } else { guideFilters(false); setMobileView('map'); }
  });
  // boot''', 1)
# Mobile: swap Leaflet popup for the bottom sheet (desktop keeps the popup).
mobile_html = mobile_html.replace(
  "      m.placeData = p;\n      m.bindPopup(popupHTML(p), { maxWidth: 360, minWidth: 280, maxHeight: 460 });\n      m.on('popupopen', function () { var popup = m.getPopup(); window.JoltContributions.attach(popup.getElement().querySelector('.leaflet-popup-content'), p.id, function () { popup.update(); }); });\n      m.on('click', function () { selectCard(p.id); setPlaceRoute(p.id); });",
  "      m.placeData = p;\n      m.on('click', function () { selectCard(p.id); setPlaceRoute(p.id); window.PlaceSheet.show(m.placeData); });",
  1)
mobile_html = mobile_html.replace(
  "    var tries = 0;\n    (function tryOpen() {\n      if (m._map) m.openPopup();\n      else if (++tries < 40) setTimeout(tryOpen, 75);\n    })();",
  "    window.PlaceSheet.show(m.placeData);",
  1)
# Keep the virtual phone, but let the map extend behind its floating controls.
mobile_html = mobile_html.replace('</head>', '<link rel="stylesheet" href="/maps/map-explore.css?v=1"></head>', 1)
mobile_html = mobile_html.replace('Search name, brand, category, address…', 'Search Chinatown', 1)
mobile_html = mobile_html.replace('  // boot', '''  map.zoomControl.setPosition('bottomright');
  var homeControl = L.control({position: 'bottomright'});
  homeControl.onAdd = function () {
    var button = L.DomUtil.create('button', 'map-home');
    button.type = 'button';
    button.title = 'Recenter on Chinatown';
    button.setAttribute('aria-label', button.title);
    button.innerHTML = '<svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="7"/><circle cx="12" cy="12" r="2"/><path d="M12 2v3m0 14v3M2 12h3m14 0h3"/></svg>';
    L.DomEvent.disableClickPropagation(button);
    button.addEventListener('click', function () { map.setView([39.9552, -75.1560], 16); });
    return button;
  };
  homeControl.addTo(map);
  document.getElementById('search').addEventListener('keydown', function (event) {
    if (event.key !== 'Enter' || event.isComposing || mobileView !== 'list') return;
    var first = document.querySelector('#list .card');
    if (first) { event.preventDefault(); first.focus(); }
  });
  // boot''', 1)
mobile_page = mobile_html.encode()

class Handler(SimpleHTTPRequestHandler):
    def do_GET(self):
        if handle_wallet_http(self, wallet_store):
            return
        if handle_wallet_account_http(self, wallet_store):
            return
        if handle_http(self, contribution_store, port=self.server.server_address[1]):
            return
        request = urlsplit(self.path)
        path = request.path
        if path in ('/api/places', '/maps/places.json'):
            payload = json.dumps(places, ensure_ascii=False).encode('utf-8')
            self.send_response(200)
            self.send_header('Content-Type', 'application/json; charset=utf-8')
            self.send_header('Content-Length', str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
            return
        mobile = path in ('/maps/mobile', '/maps/mobile/') or bool(re.fullmatch(r'/maps/mobile/[^/]+/?', path))
        body = mobile_page if mobile else page
        prefix = '/maps/mobile/' if mobile else '/maps/'
        entity = unquote(path[len(prefix):].rstrip('/')) if path.startswith(prefix) else ''
        if entity in places_by_id:
            origin = 'http://127.0.0.1:' + str(self.server.server_address[1])
            body = inject_preview(body.decode('utf-8'), places_by_id[entity], origin, prefix).encode('utf-8')
        if path == '/api/search':
            self.search(request.query)
        elif mobile or path in ('/', '/maps', '/maps/') or re.fullmatch(r'/maps/[^/]+/?', path) and path.rsplit('/', 1)[-1] not in ASSETS and not path.endswith(('.json','.png','.html')) or path == '/maps/index.html':
            self.send_response(200)
            self.send_header('Content-Type', 'text/html; charset=utf-8')
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        else:
            super().do_GET()

    def do_POST(self):
        if handle_wallet_http(self, wallet_store):
            return
        if handle_wallet_account_http(self, wallet_store):
            return
        if not handle_http(self, contribution_store, port=self.server.server_address[1]):
            self.send_error(404)

    def do_PATCH(self):
        if not handle_wallet_http(self, wallet_store):
            self.send_error(404)

    def search(self, query):
        try:
            if len(query) > 4096:
                self.send_error(414)
                return
            values = parse_qs(query)
            args = [values.get(k, [''])[0] for k in ('q','cat','src','st')]
            args[0] = norm(args[0])
            with lock:
                engine.stdin.write(json.dumps(args, ensure_ascii=False) + '\n')
                engine.stdin.flush()
                result = engine.stdout.readline().strip()
            if not re.fullmatch(r'\[(?:\d+(?: \d+)*)?\]', result):
                raise ValueError('Invalid Jolt response')
            payload = json.dumps([int(x) for x in result[1:-1].split()]).encode()
            self.send_response(200)
            self.send_header('Content-Type', 'application/json')
            self.send_header('X-Datom-Search-Engine', 'jolt')
            self.send_header('Content-Length', str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
        except (OSError, ValueError):
            self.send_error(502, 'Jolt search unavailable')

    def translate_path(self, path):
        path = unquote(urlsplit(path).path)
        if path in ('/api/places','/api/licenses'):
            return str(LEGACY / (path.split('/')[-1]+'.json'))
        if path.startswith('/maps/'):
            rel = path[6:]
            if rel in ASSETS:
                return str(ROOT / 'public' / rel)
            if '..' not in Path(rel).parts and not rel.startswith('/') and (rel.startswith('vendor/') or rel in ('places.json','licenses.json','logo.png','logo-white.png','docs.html')):
                return str(LEGACY / rel)
        return str(ROOT / '__not_found__')

ASSETS = {'map-explore.css', 'pera-connect.js', 'account-adapter.js', 'bridge.js', 'field-guide.css', 'contributions-ui.js', 'contributions-ui.css', 'category-pills.js', 'category-pills.css', 'account-ui.js', 'account-ui.css', 'place-sheet.js', 'place-sheet.css', 'wallet-view.js', 'wallet-view.css', 'qrcode.js', 'jsQR.js', 'algosdk.js'}
ThreadingHTTPServer(('127.0.0.1', int(os.environ.get('DATOM_MAPS_PORT', '8786'))), Handler).serve_forever()
