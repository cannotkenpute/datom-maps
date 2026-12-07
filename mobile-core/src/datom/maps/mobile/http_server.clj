(ns datom.maps.mobile.http-server
  (:require [datom.maps.mobile.ffi :as ffi]
            [jolt-http.server :as server]))

(def app-html
  "<!doctype html>
<html lang=\"en\">
<head>
<meta charset=\"utf-8\">
<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,viewport-fit=cover\">
<title>datom.maps — Jolt Mobile</title>
<link rel=\"stylesheet\" href=\"https://unpkg.com/leaflet@1.9.4/dist/leaflet.css\">
<style>
*{box-sizing:border-box}
html,body{margin:0;padding:0;width:100%;height:100%;overflow:hidden;font-family:system-ui,-apple-system,Roboto,sans-serif;background:#e6ecdf;color:#202124}
.app{position:relative;width:100%;max-width:430px;height:100dvh;margin:0 auto;display:flex;flex-direction:column;background:#e6ecdf;box-shadow:0 0 32px rgba(0,0,0,.12);overflow:hidden}
#map{flex:1;width:100%;z-index:1}
.top{position:absolute;top:0;left:0;right:0;z-index:500;padding:12px 12px 0;pointer-events:none;display:flex;flex-direction:column;gap:8px}
.top>*{pointer-events:auto}
.search-row{display:flex;align-items:center;gap:8px;width:100%;min-width:0}
.search-pill{flex:1;min-width:0;height:46px;border-radius:24px;background:#fff;box-shadow:0 2px 8px rgba(32,33,36,.22);display:flex;align-items:center;padding:0 14px;gap:8px}
.search-pill input{flex:1;min-width:0;border:0;outline:0;font:15px inherit;background:transparent}
.profile-btn{flex:none;width:44px;height:44px;border-radius:50%;border:0;background:#d3e3fd;color:#0b57d0;font-weight:700;cursor:pointer;box-shadow:0 2px 8px rgba(32,33,36,.22);display:grid;place-items:center;padding:0}
.profile-btn svg,.nav svg,.search-pill svg{display:block;fill:none;stroke:currentColor;stroke-width:1.8;stroke-linecap:round;stroke-linejoin:round}
.pills{display:flex;gap:8px;overflow-x:auto;scrollbar-width:none;padding-bottom:4px}
.pills::-webkit-scrollbar{display:none}
.pill{flex:none;height:36px;padding:0 14px;border-radius:18px;border:1px solid #dadce0;background:#fff;color:#202124;font:500 13px inherit;cursor:pointer;white-space:nowrap;box-shadow:0 1px 4px rgba(32,33,36,.12)}
.pill.active{background:#d3e3fd;color:#0b57d0;border-color:transparent}
.nav{flex:none;display:grid;grid-template-columns:repeat(3,minmax(0,1fr));background:#fff;border-top:1px solid #dadce0;padding:6px 8px calc(6px + env(safe-area-inset-bottom));z-index:500}
.nav button{border:0;background:transparent;display:flex;flex-direction:column;align-items:center;gap:3px;padding:6px 4px;border-radius:12px;color:#5f6368;font:600 11px inherit;cursor:pointer}
.nav button.active{color:#0b57d0}
.nav button.active .ic{background:#d3e3fd;border-radius:16px;padding:2px 14px}
.sheet{position:absolute;left:0;right:0;bottom:62px;max-height:55%;background:#fff;border-radius:20px 20px 0 0;box-shadow:0 -4px 20px rgba(32,33,36,.2);z-index:600;display:none;flex-direction:column;padding:10px 18px 18px;overflow:auto}
.sheet.open{display:flex}
.handle{width:38px;height:4px;border-radius:2px;background:#dadce0;margin:0 auto 10px;flex:none}
.sheet-hdr{display:flex;justify-content:space-between;align-items:flex-start;gap:8px}
.sheet h2{margin:0;font-size:20px}
.muted{color:#5f6368;font-size:13px;margin-top:4px}
.close-btn{border:0;background:#f1f3f4;width:32px;height:32px;border-radius:50%;cursor:pointer;font-size:16px;flex:none}
.actions{display:flex;gap:8px;margin-top:12px;flex-wrap:wrap}
.chip{padding:8px 14px;border-radius:18px;border:1px solid #dadce0;background:#fff;color:#0b57d0;font:600 13px inherit;cursor:pointer}
.list-pane{position:absolute;inset:108px 0 62px 0;background:#fff;z-index:450;overflow:auto;padding:8px 12px;display:none}
.list-pane.open{display:block}
.card{padding:12px;border-bottom:1px solid #eee;cursor:pointer}
</style>
</head>
<body>
<div class=\"app\">
  <div class=\"top\">
    <div class=\"search-row\">
      <div class=\"search-pill\">
        <svg width=\"16\" height=\"16\" viewBox=\"0 0 24 24\" aria-hidden=\"true\"><circle cx=\"11\" cy=\"11\" r=\"7\"/><path d=\"M21 21l-4.35-4.35\"/></svg>
        <input id=\"q\" type=\"search\" placeholder=\"Search places worldwide…\">
        <button id=\"viewBtn\" class=\"chip\" style=\"padding:4px 10px;font-size:12px\">List</button>
      </div>
      <button id=\"settingsBtn\" class=\"profile-btn\" style=\"background:#fff;color:#3c4043\" title=\"Settings\" aria-label=\"Settings\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" aria-hidden=\"true\"><circle cx=\"12\" cy=\"12\" r=\"3\"/><path d=\"M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 0 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 0 1-4 0v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 0 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 0 1 0-4h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 0 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 0 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 0 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9c.26.6.85 1 1.51 1H21a2 2 0 0 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z\"/></svg></button>
      <button id=\"profileBtn\" class=\"profile-btn\" title=\"You\" aria-label=\"You\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" aria-hidden=\"true\"><circle cx=\"12\" cy=\"8\" r=\"4\"/><path d=\"M4 20a8 8 0 0 1 16 0\"/></svg></button>
    </div>
    <div id=\"mapControls\" class=\"pills\"></div>
    <div id=\"pills\" class=\"pills\"></div>
  </div>
  <div id=\"map\"></div>
  <button id=\"locBtn\" class=\"profile-btn\" style=\"position:absolute;right:12px;bottom:76px;z-index:500;background:#fff;color:#0b57d0\" title=\"My Location\" aria-label=\"My Location\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" aria-hidden=\"true\"><circle cx=\"12\" cy=\"12\" r=\"6\"/><circle cx=\"12\" cy=\"12\" r=\"2\"/><path d=\"M12 2v3m0 14v3M2 12h3m14 0h3\"/></svg></button>
  <div id=\"searchDrop\" style=\"position:absolute;top:110px;left:12px;right:12px;max-height:260px;overflow:auto;background:#fff;border-radius:16px;box-shadow:0 4px 18px rgba(32,33,36,.22);z-index:550;display:none\"></div>
  <div id=\"list\" class=\"list-pane\"></div>
  <div id=\"sheet\" class=\"sheet\">
    <div class=\"handle\"></div>
    <div class=\"sheet-hdr\">
      <div><h2 id=\"sTitle\"></h2><div id=\"sSub\" class=\"muted\"></div></div>
      <button id=\"sClose\" class=\"close-btn\">&times;</button>
    </div>
    <div id=\"sBody\" style=\"margin-top:12px\"></div>
  </div>
  <nav class=\"nav\">
    <button data-tab=\"explore\" class=\"active\"><span class=\"ic\"><svg width=\"19\" height=\"19\" viewBox=\"0 0 24 24\" aria-hidden=\"true\"><path d=\"M3 6l6-3 6 3 6-3v15l-6 3-6-3-6 3zM9 3v15m6-12v15\"/></svg></span>Explore</button>
    <button data-tab=\"you\"><span class=\"ic\"><svg width=\"19\" height=\"19\" viewBox=\"0 0 24 24\" aria-hidden=\"true\"><circle cx=\"12\" cy=\"8\" r=\"4\"/><path d=\"M4 20a8 8 0 0 1 16 0\"/></svg></span>You</button>
    <button data-tab=\"contribute\"><span class=\"ic\"><svg width=\"19\" height=\"19\" viewBox=\"0 0 24 24\" aria-hidden=\"true\"><circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M12 8v8m-4-4h8\"/></svg></span>Contribute</button>
  </nav>
</div>
<script src=\"https://unpkg.com/leaflet@1.9.4/dist/leaflet.js\"></script>
<script>
const map = L.map('map', {zoomControl:true}).setView([0, 0], 2);
let tileLayer = null, activeTileLayer = null;
function setTiles(name){ if(activeTileLayer === name) return; activeTileLayer = name; const base = name === 'humanitarian' ? 'https://tile.openstreetmap.fr/hot/{z}/{x}/{y}.png' : name === 'cycle' ? 'https://tile.openstreetmap.fr/cycle/{z}/{x}/{y}.png' : 'https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png'; if(tileLayer) map.removeLayer(tileLayer); tileLayer=L.tileLayer(base,{attribution:'&copy; OpenStreetMap'}).addTo(map); }
setTiles('standard');
const layer = L.layerGroup().addTo(map);
let vm = null;
const debugLogs = [];
function logMsg(msg){
  const line = `[${new Date().toISOString().slice(11,23)}] ${msg}`;
  debugLogs.push(line);
  if(debugLogs.length > 300) debugLogs.shift();
}
logMsg('boot: datom.maps jolt-http UI loaded');

async function dispatch(ev){
  logMsg('dispatch -> ' + JSON.stringify(ev));
  const r = await fetch('/dispatch', {method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(ev)});
  vm = await r.json();
  logMsg('dispatch <- HTTP ' + r.status + ' markers=' + ((vm.map && vm.map.markers && vm.map.markers.length) || 0));
  render();
}
async function boot(){
  logMsg('fetch /view-model');
  const r = await fetch('/view-model');
  vm = await r.json();
  logMsg('boot <- markers=' + ((vm.map && vm.map.markers && vm.map.markers.length) || 0));
  render();
}
let queryTimer;
async function queryGlobal(){
  const b=map.getBounds(), q=document.getElementById('q').value.trim();
  const bbox=[b.getSouth(),b.getWest(),b.getNorth(),b.getEast()].join(',');
  try { const r=await fetch('https://68.183.229.229:8791/datoms/query?bbox='+encodeURIComponent(bbox)+(q?'&q='+encodeURIComponent(q):'')); const d=await r.json(); const places=Array.isArray(d)?d:(d.places||d.results||[]); if(places.length) await dispatch({type:'sync-places',places}); } catch(e){logMsg('global query failed: '+e.message);}
}
function scheduleGlobal(){clearTimeout(queryTimer);queryTimer=setTimeout(queryGlobal,350);}
map.on('moveend zoomend', () => { render(); scheduleGlobal(); });
function copyLogs(){
  const text = debugLogs.join('\\n');
  const done = () => {
    const el = document.getElementById('copyStatus');
    if(el) el.textContent = `Copied ${text.length} chars to clipboard.`;
  };
  if(navigator.clipboard && navigator.clipboard.writeText){
    navigator.clipboard.writeText(text).then(done).catch(() => fallbackCopy(text, done));
  } else { fallbackCopy(text, done); }
}
function fallbackCopy(text, done){
  const ta = document.createElement('textarea');
  ta.value = text;
  document.body.appendChild(ta);
  ta.select();
  try { document.execCommand('copy'); } catch (_) {}
  ta.remove();
  done();
}
function render(){
  if(!vm) return;
  const tb = vm.top_bar || {};
  const qEl = document.getElementById('q');
  if(document.activeElement !== qEl) qEl.value = tb.search_query || '';
  const drop = document.getElementById('searchDrop');
  const sres = tb.search_results || [];
  if(((tb.search_query || '').trim() || document.activeElement === qEl) && !(vm.place_sheet && vm.place_sheet.visible) && tb.view_mode !== 'list'){
    drop.style.display = 'block';
    const recent = tb.recent_searches || [];
    drop.innerHTML = !(tb.search_query || '').trim()
      ? recent.map(q => `<div class=\"card\" onclick=\"dispatch({type:'search-submit',value:${JSON.stringify(q)}})\">${q}</div>`).join('') + (recent.length ? `<div class=\"card\" onclick=\"dispatch({type:'clear-recents'})\">Clear recent searches</div>` : '')
      : (sres.length ? sres.map(r => `<div class=\"card\" onclick=\"pickSearch('${r.id}',${r.lat},${r.lng})\"><strong>${r.name}</strong><div class=\"muted\">${[r.category,r.address].filter(Boolean).join(' · ')}</div></div>`).join('') : '<div class=\"card muted\">No matching places found.</div>');
  } else {
    drop.style.display = 'none';
  }
  document.getElementById('viewBtn').textContent = tb.view_mode === 'list' ? 'Map' : 'List';
  const pillsEl = document.getElementById('pills');
  pillsEl.innerHTML = '';
  const controls = document.getElementById('mapControls'); controls.innerHTML = '';
  [['Open now', {type:'open-now'}, !!tb.open_now], ['Standard', {type:'map-layer',value:'standard'}, tb.map_layer === 'standard'], ['Humanitarian', {type:'map-layer',value:'humanitarian'}, tb.map_layer === 'humanitarian'], ['Cycle', {type:'map-layer',value:'cycle'}, tb.map_layer === 'cycle']].forEach(([label,event,active]) => { const b=document.createElement('button'); b.className='pill'+(active?' active':''); b.textContent=label; b.onclick=()=>dispatch(event); controls.appendChild(b); });
  (tb.categories || []).forEach(c => {
    const b = document.createElement('button');
    b.className = 'pill' + (c === tb.active_category ? ' active' : '');
    b.textContent = c;
    b.onclick = () => dispatch({type:'category', value:c});
    pillsEl.appendChild(b);
  });
  if (vm.map && vm.map.layer) setTiles(vm.map.layer);
  const markers = (vm.map && vm.map.markers) || [];
  const bounds = map.getBounds().pad(0.25);
  const inView = markers.filter(m => Number.isFinite(m.lat) && Number.isFinite(m.lng) && bounds.contains([m.lat, m.lng]));
  layer.clearLayers();
  (inView.length ? inView : markers).slice(0, 300).forEach(m => {
    L.circleMarker([m.lat, m.lng], {radius:7, color:'#0b57d0', fillColor:'#fff', fillOpacity:1, weight:2})
      .on('click', () => dispatch({type:'select-place', id:m.id}))
      .addTo(layer);
  });
  const listEl = document.getElementById('list');
  listEl.classList.toggle('open', tb.view_mode === 'list');
  if(tb.view_mode === 'list'){
    listEl.innerHTML = markers.slice(0, 100).map(m => `<div class=\"card\" data-id=\"${m.id}\"><strong>${m.name}</strong></div>`).join('');
    listEl.querySelectorAll('.card').forEach(el => el.onclick = () => dispatch({type:'select-place', id:el.dataset.id}));
  }
  document.querySelectorAll('.nav button').forEach(b => b.classList.toggle('active', b.dataset.tab === (vm.bottom_bar && vm.bottom_bar.active_tab)));
  const sh = document.getElementById('sheet');
  const ps = vm.place_sheet || {};
  const ys = vm.you_sheet || {};
  const ss = vm.settings_sheet || {};
  const cs = vm.contribute_sheet || {};
  if(ss.visible){
    sh.classList.add('open');
    const w = ss.wallet || ys.wallet || {};
    const prof = w.profile || {};
    const st = ss.settings || vm.settings || {};
    const av = prof.avatar || '';
    const connected = w.mode === 'connected' && w.address;
    document.getElementById('sTitle').textContent = 'Settings';
    document.getElementById('sSub').textContent = 'Profile picture, preferences & diagnostics';
    const esc = s => s.replace(/&/g,'&amp;').replace(/</g,'&lt;');
    const presets = [['compass','🧭'],['globe','🌐'],['mountain','⛰️'],['bolt','⚡'],['leaf','🌿'],['wallet','💳']];
    const avHtml = av.startsWith('data:image/') ? `<img src=\"${av}\" style=\"width:56px;height:56px;border-radius:50%;object-fit:cover;border:2px solid #0b57d0\">`
      : av.startsWith('preset:') ? `<div style=\"width:56px;height:56px;border-radius:50%;background:#0b57d0;color:#fff;display:grid;place-items:center;font-size:24px\">${(presets.find(x=>x[0]===av.slice(7))||['','🧭'])[1]}</div>`
      : `<div style=\"width:56px;height:56px;border-radius:50%;background:#0b57d0;color:#fff;display:grid;place-items:center;font-size:20px;font-weight:700\">${(prof.name||'U')[0].toUpperCase()}</div>`;
    document.getElementById('sBody').innerHTML = `
      <div class=\"card\" style=\"display:flex;gap:12px;align-items:center;margin-bottom:10px\">
        ${avHtml}
        <div style=\"flex:1\">
          <div style=\"font-weight:700\">${esc(prof.name||'Datom Explorer')}</div>
          <div class=\"muted\">${connected ? 'Pera · '+w.address.slice(0,6)+'...'+w.address.slice(-4) : 'Guest Mode'}</div>
          <div class=\"actions\" style=\"margin-top:6px\">
            <label class=\"chip\" style=\"background:#0b57d0;color:#fff;border-color:transparent\">Choose Photo<input type=\"file\" accept=\"image/*\" style=\"display:none\" onchange=\"pickWebAvatar(this)\"></label>
            <button class=\"chip\" onclick=\"editNamePrompt()\">Edit Name</button>
            ${av ? `<button class=\"chip\" onclick=\"dispatch({type:'profile-avatar',avatar:''})\">Remove Photo</button>` : ''}
          </div>
        </div>
      </div>
      <div class=\"actions\" style=\"margin-bottom:10px\">${presets.map(([k,em])=>`<button class=\"chip\" onclick=\"dispatch({type:'profile-avatar',avatar:'preset:${k}'})\">${em} ${k}</button>`).join('')}</div>
      <div class=\"card\" style=\"margin-bottom:10px\">
        <div style=\"font-weight:700;margin-bottom:6px\">Preferences</div>
        <div class=\"actions\">
          <button class=\"chip ${st.distance_unit==='km'?'':'active'}\" onclick=\"dispatch({type:'settings-update',distance_unit:'mi'})\">Miles (mi)</button>
          <button class=\"chip ${st.distance_unit==='km'?'active':''}\" onclick=\"dispatch({type:'settings-update',distance_unit:'km'})\">Kilometers (km)</button>
          <button class=\"chip\" onclick=\"dispatch({type:'settings-update',auto_center:${!(st.auto_center??true)}})\">Auto-Center: ${(st.auto_center??true)?'On':'Off'}</button>
          <button class=\"chip\" onclick=\"dispatch({type:'settings-update',show_atls_badge:${!(st.show_atls_badge??true)}})\">ATLS Badge: ${(st.show_atls_badge??true)?'On':'Off'}</button>
        </div>
      </div>
      <div class=\"actions\"><button class=\"chip\" style=\"background:#0b57d0;color:#fff;border-color:transparent\" onclick=\"copyLogs()\">Copy Debug Logs</button></div>
      <div id=\"copyStatus\" class=\"muted\" style=\"color:#188038;margin-top:6px\"></div>
      <pre style=\"margin-top:10px;padding:10px;background:#f1f3f4;border-radius:10px;font:11px/1.4 ui-monospace,monospace;max-height:180px;overflow:auto;white-space:pre-wrap\">${esc(debugLogs.join('\\n'))}</pre>`;
  } else if(ps.visible && ps.place){
    sh.classList.add('open');
    document.getElementById('sTitle').textContent = ps.place.name || '';
    document.getElementById('sSub').textContent = [ps.place.category_group || ps.place.category, ps.place.address].filter(Boolean).join(' · ');
    document.getElementById('sBody').innerHTML = `<div class=\"actions\"><button class=\"chip\" onclick=\"dispatch({type:'open-directions',id:'${ps.place.id}'})\">Directions</button><button class=\"chip\" onclick=\"dispatch({type:'share',id:'${ps.place.id}'})\">Share</button><button class=\"chip\" onclick=\"dispatch({type:'toggle-save',id:'${ps.place.id}'})\">${ps.saved ? 'Saved' : 'Save'}</button>${ps.place.phone ? `<button class=\"chip\" onclick=\"dispatch({type:'open-contact',id:'${ps.place.id}',value:'phone'})\">Call</button>` : ''}${ps.place.website ? `<button class=\"chip\" onclick=\"dispatch({type:'open-contact',id:'${ps.place.id}',value:'website'})\">Website</button>` : ''}</div><div class=\"muted\">${Math.round(ps.distance_meters || 0)} m · ${ps.walk_minutes || 0} min walk · ${ps.drive_minutes || 0} min drive</div>`;
  } else if (ys.visible) {
    sh.classList.add('open');
    const w = ys.wallet || {};
    const connected = w.mode === 'connected' && w.address;
    const bals = w.balances || {};
    const errs = (ys.validation_errors || []).map(e => `<div style=\"color:#d93025;font-size:13px;margin-top:4px\">${e}</div>`).join('');
    document.getElementById('sTitle').textContent = 'You & Pera Wallet';
    document.getElementById('sSub').textContent = connected ? `Connected: ${w.address.slice(0,8)}...${w.address.slice(-6)} · ${bals.atls ?? '—'} ATLS · ${bals.algo != null ? Number(bals.algo).toFixed(4) : '—'} ALGO` : 'Guest mode · Native token: ATLS (ASA 3804567837)';
    document.getElementById('sBody').innerHTML = `${errs}<div class=\"actions\">${connected ? `<button class=\"chip\" onclick=\"refreshAtls('${w.address}')\">Refresh ATLS</button><button class=\"chip\" onclick=\"dispatch({type:'wallet-disconnect'})\">Disconnect Wallet</button>` : `<button class=\"chip\" onclick=\"connectAlgoPrompt()\">Connect Pera / Algorand Address</button>`}<button class=\"chip\" onclick=\"editNamePrompt()\">Edit Name</button><button class=\"chip\" onclick=\"dispatch({type:'export-user-data'})\">Export Datoms</button><button class=\"chip\" onclick=\"dispatch({type:'clear-user-data'})\">Clear Data</button></div><h3>Saved Places</h3>` + ((ys.saved_places||[]).map(p => `<div class=\"card\">${p.name}</div>`).join('') || '<div class=\"muted\">No saved places yet.</div>') + '<div class=\"actions\"><button class=\"chip\" onclick=\"dispatch({type:\\'settings\\',value:\\'open\\'})\">Settings</button></div>';
  } else if (cs.visible) {
    sh.classList.add('open');
    document.getElementById('sTitle').textContent = 'Contribute';
    document.getElementById('sSub').textContent = 'Download public data in a 50 mi or 100 mi radius directly to datom.maps on sol.';
    document.getElementById('sBody').innerHTML = '<div class=\"actions\"><button class=\"chip\" onclick=\"contributeRadius(50)\">Contribute 50 mi</button><button class=\"chip\" onclick=\"contributeRadius(100)\">Contribute 100 mi</button></div><div id=\"radStatus\" class=\"muted\" style=\"margin-top:8px\"></div>';
  } else {
    sh.classList.remove('open');
  }
}
async function refreshAtls(addr){
  try {
    const r = await fetch('https://mainnet-api.algonode.cloud/v2/accounts/' + encodeURIComponent(addr));
    const j = await r.json();
    const algo = (j.amount || 0) / 1e6;
    const asset = (j.assets || []).find(a => a['asset-id'] === 3804567837);
    await dispatch({type:'wallet-balances', algo, atls: asset ? asset.amount : 0});
  } catch(e) { logMsg('ATLS balance fetch error: ' + e.message); }
}
function connectAlgoPrompt(){
  const a = prompt('Paste 58-character Pera / Algorand address:');
  if(a !== null){ const addr = a.trim(); dispatch({type:'wallet-connect-address', address:addr, method:'pera'}).then(() => refreshAtls(addr)); }
}
function editNamePrompt(){
  const n = prompt('Display name:');
  if(n !== null) dispatch({type:'profile-update', name:n});
}
function pickWebAvatar(input){
  const f = input.files && input.files[0];
  if(!f) return;
  const img = new Image();
  img.onload = () => {
    const c = document.createElement('canvas'); c.width = 256; c.height = 256;
    const ctx = c.getContext('2d');
    const s = Math.max(256/img.width, 256/img.height);
    ctx.drawImage(img, (256-img.width*s)/2, (256-img.height*s)/2, img.width*s, img.height*s);
    dispatch({type:'profile-avatar', avatar: c.toDataURL('image/jpeg', 0.72)});
  };
  img.src = URL.createObjectURL(f);
}
function pickSearch(id, lat, lng){
  document.getElementById('searchDrop').style.display = 'none';
  if(lat && lng) map.setView([lat, lng], 17);
  dispatch({type:'select-place', id});
}
async function contributeRadius(miles){
  const c = map.getCenter();
  const el = document.getElementById('radStatus');
  if(el) el.textContent = `Requesting ${miles} mi contribution to sol...`;
  logMsg(`contributeRadius ${miles}mi @ ${c.lat.toFixed(4)},${c.lng.toFixed(4)}`);
  try {
    const r = await fetch('https://68.183.229.229:8791/contribute/radius', {method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify({lat:c.lat, lon:c.lng, radius_miles:miles, contributor:'jolt-http-web'})});
    const j = await r.json();
    if(el) el.textContent = `Job ${j.job_id} (${j.status}): ${j.tiles_total} tiles total, ${j.tiles_already_in_datoms} already in datoms.`;
    if(j.job_id){ const poll=async()=>{try{const s=await (await fetch('https://68.183.229.229:8791/contribute/status/'+encodeURIComponent(j.job_id))).json(); if(el)el.textContent=`Job ${j.job_id}: ${s.status}`; scheduleGlobal(); if(!['complete','completed','failed','error'].includes(String(s.status).toLowerCase()))setTimeout(poll,2500);}catch(e){setTimeout(poll,5000)}}; setTimeout(poll,1500); }
  } catch(err) {
    if(el) el.textContent = 'Error: ' + err.message;
  }
}
let userDot = null;
function requestBrowserLocation(){
  if(!navigator.geolocation){ logMsg('geolocation unsupported'); return; }
  logMsg('requesting browser geolocation...');
  navigator.geolocation.getCurrentPosition(pos => {
    const lat = pos.coords.latitude, lng = pos.coords.longitude;
    logMsg(`geolocation -> ${lat.toFixed(5)},${lng.toFixed(5)}`);
    map.setView([lat, lng], 15);
    if(userDot) userDot.remove();
    userDot = L.circleMarker([lat, lng], {radius:8, color:'#fff', fillColor:'#1a73e8', fillOpacity:1, weight:3}).addTo(map);
    scheduleGlobal();
  }, err => {
    logMsg('geolocation denied/error: ' + err.message);
  }, {enableHighAccuracy:true, timeout:10000});
}
document.getElementById('locBtn').onclick = requestBrowserLocation;
document.getElementById('q').addEventListener('input', e => {dispatch({type:'search', value:e.target.value}); scheduleGlobal();});
document.getElementById('q').addEventListener('keydown', e => { if(e.key === 'Enter') dispatch({type:'search-submit', value:e.target.value}); });
document.getElementById('q').addEventListener('focus', () => render());
document.getElementById('viewBtn').onclick = () => dispatch({type:'view-mode', value: vm && vm.top_bar && vm.top_bar.view_mode === 'list' ? 'map' : 'list'});
document.getElementById('settingsBtn').onclick = () => dispatch({type:'settings', value:'open'});
document.getElementById('profileBtn').onclick = () => dispatch({type:'tab', value:'you'});
document.getElementById('sClose').onclick = () => dispatch(vm && vm.settings_sheet && vm.settings_sheet.visible ? {type:'settings', value:'close'} : (vm && vm.bottom_bar && vm.bottom_bar.active_tab !== 'explore' ? {type:'tab', value:'explore'} : {type:'dismiss-place'}));
document.querySelectorAll('.nav button').forEach(b => b.onclick = () => dispatch({type:'tab', value:b.dataset.tab}));
boot().then(() => { scheduleGlobal(); requestBrowserLocation(); });
</script>
</body>
</html>")

(defn handler [{:keys [method target body]}]
  (let [path (first (.split (or target "/") "\\?"))]
    (cond
      (= path "/health")
      {:status 200
       :headers {"Content-Type" "text/plain"}
       :body "ok"}

      (and (= method :get) (= path "/"))
      {:status 200
       :headers {"Content-Type" "text/html; charset=utf-8"}
       :body app-html}

      (and (= method :get) (= path "/view-model"))
      {:status 200
       :headers {"Content-Type" "application/json; charset=utf-8"}
       :body (or (ffi/snapshot-json) "{}")}

      (and (= method :post) (= path "/dispatch"))
      (let [payload (cond
                      (nil? body) "{}"
                      (string? body) body
                      :else (String. ^bytes body "UTF-8"))
            rc (ffi/dispatch! payload)]
        {:status (if (zero? rc) 200 400)
         :headers {"Content-Type" "application/json; charset=utf-8"}
         :body (or (ffi/snapshot-json) "{}")})

      :else
      {:status 404
       :headers {"Content-Type" "text/plain"}
       :body "not found"})))

(defn -main [& args]
  (let [port (if-let [p (first args)] (Integer/parseInt p) 8788)
        storage-dir (or (System/getenv "DATOM_STORAGE_DIR") "/tmp/datom-mobile-http")]
    (.mkdirs (java.io.File. storage-dir))
    (ffi/initialize! "../ios/resources/places.json" "../ios/resources/search.edn" storage-dir)
    (println (str "datom.maps mobile-core + jolt-http listening on http://127.0.0.1:" port))
    (flush)
    (server/run-server handler {:host "127.0.0.1" :port port})))
