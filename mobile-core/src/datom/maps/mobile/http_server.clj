(ns datom.maps.mobile.http-server
  (:require [clojure.string]
            [clojure.java.shell :as sh]
            [datom.maps.mobile.ffi :as ffi]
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
textarea{resize:none}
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
.sheet{position:absolute;left:0;right:0;bottom:62px;max-height:58%;background:#fff;border-radius:20px 20px 0 0;box-shadow:0 -4px 20px rgba(32,33,36,.2);z-index:600;display:none;flex-direction:column;padding:10px 18px 18px;overflow:auto;transition:max-height .22s ease}
.sheet.expanded{max-height:88%}
.sheet.open{display:flex}
.handle{width:38px;height:4px;border-radius:2px;background:#dadce0;margin:0 auto 10px;flex:none;cursor:pointer}
.sheet-hdr{display:flex;justify-content:space-between;align-items:flex-start;gap:8px}
.sheet h2{margin:0;font-size:20px}
.muted{color:#5f6368;font-size:13px;margin-top:4px}
.close-btn{border:0;background:#f1f3f4;width:32px;height:32px;border-radius:50%;cursor:pointer;font-size:16px;flex:none}
.actions{display:flex;gap:8px;margin-top:12px;flex-wrap:wrap}
.chip{padding:8px 14px;border-radius:18px;border:1px solid #dadce0;background:#fff;color:#0b57d0;font:600 13px inherit;cursor:pointer;display:inline-flex;align-items:center;gap:6px}
.chip svg,.layer-tile svg,.icon-inline{display:inline-block;flex:none;fill:none;stroke:currentColor;stroke-width:1.8;stroke-linecap:round;stroke-linejoin:round}
.list-pane{position:absolute;inset:108px 0 62px 0;background:#fff;z-index:450;overflow:auto;padding:8px 12px;display:none}
.list-pane.open{display:block}
.card{padding:12px;border-bottom:1px solid #eee;cursor:pointer}
.toast{position:absolute;left:50%;bottom:130px;transform:translateX(-50%);z-index:700;background:rgba(32,33,36,.92);color:#fff;padding:9px 16px;border-radius:20px;font:500 13px inherit;box-shadow:0 4px 14px rgba(0,0,0,.25);pointer-events:none;opacity:0;transition:opacity .2s ease;max-width:88%;text-align:center}
.toast.show{opacity:1}
.loc-pulse{width:18px;height:18px;border-radius:50%;background:#1a73e8;border:3px solid #fff;box-shadow:0 0 0 0 rgba(26,115,232,.5);animation:locpulse 2s infinite}
@keyframes locpulse{0%{box-shadow:0 0 0 0 rgba(26,115,232,.55)}70%{box-shadow:0 0 0 16px rgba(26,115,232,0)}100%{box-shadow:0 0 0 0 rgba(26,115,232,0)}}
.profile-btn.locating{animation:spin .9s linear infinite}
@keyframes spin{from{transform:rotate(0)}to{transform:rotate(360deg)}}
.fab-col{position:absolute;right:12px;bottom:76px;z-index:500;display:flex;flex-direction:column;gap:8px}
.fab-col .profile-btn{background:#fff;color:#3c4043}
.fab-col .profile-btn.active{background:#d3e3fd;color:#0b57d0}
.layers-pop{position:absolute;right:64px;bottom:130px;z-index:620;width:236px;background:#fff;border-radius:18px;box-shadow:0 6px 24px rgba(32,33,36,.26);padding:12px;display:none}
.layers-pop.open{display:block}
.layer-grid{display:grid;grid-template-columns:repeat(3,1fr);gap:8px;margin-top:8px}
.layer-tile{border:2px solid #dadce0;border-radius:12px;padding:8px 4px;background:#f8f9fa;font:600 11px inherit;color:#202124;cursor:pointer;text-align:center;display:flex;flex-direction:column;align-items:center;gap:4px}
.layer-tile.active{border-color:#0b57d0;background:#e8f0fe;color:#0b57d0}
.dir-panel{position:absolute;top:12px;left:12px;right:12px;z-index:650;background:#fff;border-radius:18px;box-shadow:0 6px 24px rgba(32,33,36,.26);padding:12px;display:none;max-height:48%;overflow:auto}
.dir-panel.open{display:block}
.dir-modes{display:flex;gap:6px;margin:8px 0}
.dir-step{padding:7px 0;border-bottom:1px solid #f1f3f4;font-size:13px;display:flex;justify-content:space-between;gap:8px}
.map-dark .leaflet-tile-pane{filter:invert(92%) hue-rotate(180deg) brightness(95%) contrast(90%)}
.measure-bar{position:absolute;top:120px;left:50%;transform:translateX(-50%);z-index:620;background:#202124;color:#fff;padding:8px 14px;border-radius:20px;font:600 13px inherit;display:none;align-items:center;gap:10px;box-shadow:0 4px 16px rgba(0,0,0,.28)}
.measure-bar.open{display:flex}
.photo-strip{display:flex;gap:8px;overflow-x:auto;scrollbar-width:none;margin:10px 0}
.photo-strip::-webkit-scrollbar{display:none}
.photo-tile{flex:none;width:136px;height:96px;border-radius:14px;overflow:hidden;background:#f1f3f4;border:1px solid #dadce0;position:relative;cursor:pointer;display:flex;flex-direction:column;align-items:center;justify-content:center;color:#0b57d0;font:600 12px inherit;gap:4px}
.photo-tile img{width:100%;height:100%;object-fit:cover;display:block}
.subtabs{display:flex;border-bottom:1px solid #e8eaed;margin:12px -18px 10px;padding:0 12px;gap:4px;overflow-x:auto;scrollbar-width:none}
.subtabs::-webkit-scrollbar{display:none}
.subtab{border:0;background:transparent;padding:9px 12px;font:600 13px inherit;color:#5f6368;cursor:pointer;border-bottom:2.5px solid transparent;white-space:nowrap}
.subtab.active{color:#0b57d0;border-bottom-color:#0b57d0}
.info-row{display:flex;align-items:center;gap:12px;padding:11px 4px;border-bottom:1px solid #f1f3f4;font-size:13.5px}
.info-row svg{flex:none;color:#0b57d0;fill:none;stroke:currentColor;stroke-width:1.8;stroke-linecap:round;stroke-linejoin:round}
.info-row .info-main{flex:1;min-width:0;word-break:break-word}
.info-row .info-act{border:0;background:#f1f3f4;color:#3c4043;border-radius:14px;padding:5px 10px;font:600 12px inherit;cursor:pointer;flex:none}
.status-open{color:#188038;font-weight:600}
.status-closed{color:#d93025;font-weight:600}
.stars{display:inline-flex;align-items:center;gap:2px;color:#f9ab00;font-size:14px;letter-spacing:1px}
.hist-row{display:flex;align-items:center;gap:8px;font-size:12px;color:#5f6368;margin:3px 0}
.hist-bar{flex:1;height:8px;border-radius:4px;background:#f1f3f4;overflow:hidden}
.hist-fill{height:100%;background:#f9ab00;border-radius:4px}
.review-card{padding:12px 0;border-bottom:1px solid #f1f3f4}
.review-hdr{display:flex;align-items:center;gap:10px;margin-bottom:6px}
.rev-av{width:32px;height:32px;border-radius:50%;background:#d3e3fd;color:#0b57d0;display:grid;place-items:center;font:700 13px inherit;flex:none}
.photo-grid{display:grid;grid-template-columns:repeat(2,1fr);gap:8px;margin-top:8px}
.photo-grid img{width:100%;height:120px;object-fit:cover;border-radius:12px;cursor:pointer;display:block}
.lightbox{position:fixed;inset:0;z-index:900;background:rgba(0,0,0,.92);display:none;align-items:center;justify-content:center;padding:20px}
.lightbox.open{display:flex}
.lightbox img{max-width:100%;max-height:86vh;border-radius:12px}
.star-pick{border:0;background:transparent;font-size:24px;cursor:pointer;padding:2px;color:#dadce0}
.star-pick.on{color:#f9ab00}
.acct-backdrop{position:absolute;inset:0;z-index:750;background:rgba(32,33,36,.52);display:none;align-items:flex-start;justify-content:center;padding:56px 14px 14px;overflow:auto}
.acct-backdrop.open{display:flex}
.acct-modal{width:100%;max-width:388px;background:#e9eef6;border-radius:28px;box-shadow:0 12px 36px rgba(0,0,0,.32);padding:14px 14px 16px;color:#1f1f1f}
.acct-top{display:grid;grid-template-columns:36px 1fr 36px;align-items:center;margin-bottom:10px}
.acct-brand{text-align:center;font:700 17px inherit;letter-spacing:-.2px;color:#1f1f1f}
.acct-card{background:#fff;border-radius:22px;padding:16px;margin-bottom:10px}
.acct-hero{display:flex;align-items:center;gap:14px}
.acct-av-wrap{position:relative;flex:none;width:60px;height:60px}
.acct-cam{position:absolute;right:-2px;bottom:-2px;width:24px;height:24px;border-radius:50%;background:#fff;border:1px solid #dadce0;display:grid;place-items:center;cursor:pointer;color:#1f1f1f;box-shadow:0 1px 4px rgba(0,0,0,.18)}
.acct-menu{background:#fff;border-radius:22px;overflow:hidden;margin-bottom:10px}
.acct-item{width:100%;border:0;background:transparent;padding:13px 16px;display:flex;align-items:center;gap:14px;font:500 14px inherit;color:#1f1f1f;cursor:pointer;text-align:left;border-bottom:1px solid #f1f3f4}
.acct-item:last-child{border-bottom:0}
.acct-item:hover{background:#f8f9fa}
.acct-item svg{flex:none;color:#444746;fill:none;stroke:currentColor;stroke-width:1.8;stroke-linecap:round;stroke-linejoin:round}
.acct-foot{text-align:center;font-size:12px;color:#5f6368;padding-top:4px}
.places-pill{position:absolute;left:12px;bottom:96px;z-index:400;max-width:calc(100% - 80px);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;background:rgba(255,255,255,.94);color:#202124;border:1px solid #dadce0;border-radius:16px;padding:5px 11px;font:600 12px inherit;box-shadow:0 2px 8px rgba(32,33,36,.16);cursor:pointer;display:flex;align-items:center;gap:6px}
.places-pill.hidden{display:none}
.poi-lbl{background:rgba(255,255,255,.94);border:0;box-shadow:0 1px 4px rgba(0,0,0,.22);border-radius:6px;padding:1px 6px;font:600 11px system-ui,-apple-system,sans-serif;color:#202124;white-space:nowrap}
.poi-lbl::before{display:none}
.poi-dot-wrap{background:transparent;border:0}
.poi-dot{width:16px;height:16px;border-radius:50%;border:2.5px solid #fff;box-shadow:0 2px 6px rgba(0,0,0,.38);cursor:pointer;transition:transform .12s ease}
.poi-dot:hover{transform:scale(1.25)}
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
  <button id=\"placesPill\" class=\"places-pill\" onclick=\"placesPillClick()\" title=\"Refresh or populate places in view\"><span style=\"width:8px;height:8px;border-radius:50%;background:#1a73e8;display:inline-block\"></span><span id=\"placesCount\">Loading places…</span></button>
  <div class=\"fab-col\">
    <button id=\"layersBtn\" class=\"profile-btn\" title=\"Map Layers\" aria-label=\"Map Layers\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" aria-hidden=\"true\"><path d=\"M12 2L2 7l10 5 10-5-10-5zM2 17l10 5 10-5M2 12l10 5 10-5\"/></svg></button>
    <button id=\"measureBtn\" class=\"profile-btn\" title=\"Measure Distance\" aria-label=\"Measure Distance\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" aria-hidden=\"true\"><path d=\"M21.3 8.7l-6-6a1 1 0 0 0-1.4 0l-11 11a1 1 0 0 0 0 1.4l6 6a1 1 0 0 0 1.4 0l11-11a1 1 0 0 0 0-1.4zM7.5 11.5l2 2M11 8l2 2M14.5 4.5l2 2\"/></svg></button>
    <button id=\"locBtn\" class=\"profile-btn\" style=\"color:#0b57d0\" title=\"My Location\" aria-label=\"My Location\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" aria-hidden=\"true\"><circle cx=\"12\" cy=\"12\" r=\"6\"/><circle cx=\"12\" cy=\"12\" r=\"2\"/><path d=\"M12 2v3m0 14v3M2 12h3m14 0h3\"/></svg></button>
  </div>
  <div id=\"layersPop\" class=\"layers-pop\">
    <div style=\"display:flex;justify-content:space-between;align-items:center\"><strong style=\"font-size:14px\">Map Type</strong><button class=\"close-btn\" style=\"width:26px;height:26px;font-size:14px\" onclick=\"toggleLayersPop(false)\">&times;</button></div>
    <div class=\"layer-grid\">
      <button class=\"layer-tile active\" data-layer=\"standard\" onclick=\"pickMapLayer('standard')\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><path d=\"M3 6l6-3 6 3 6-3v15l-6 3-6-3-6 3zM9 3v15m6-12v15\"/></svg><span>Default</span></button>
      <button class=\"layer-tile\" data-layer=\"satellite\" onclick=\"pickMapLayer('satellite')\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M3.6 9h16.8M3.6 15h16.8M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18\"/></svg><span>Satellite</span></button>
      <button class=\"layer-tile\" data-layer=\"terrain\" onclick=\"pickMapLayer('terrain')\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><path d=\"M3 19l6-11 4 7 3-5 5 9z\"/></svg><span>Terrain</span></button>
      <button class=\"layer-tile\" data-layer=\"humanitarian\" onclick=\"pickMapLayer('humanitarian')\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><rect x=\"3\" y=\"3\" width=\"18\" height=\"18\" rx=\"3\"/><path d=\"M12 8v8M8 12h8\"/></svg><span>HOT</span></button>
      <button class=\"layer-tile\" data-layer=\"cycle\" onclick=\"pickMapLayer('cycle')\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><circle cx=\"5.5\" cy=\"17.5\" r=\"3.5\"/><circle cx=\"18.5\" cy=\"17.5\" r=\"3.5\"/><path d=\"M15 6a1 1 0 1 0 0-2 1 1 0 0 0 0 2zm-3 11.5V14l-3-3 4-3 2 3h2\"/></svg><span>Cycle</span></button>
      <button id=\"darkMapBtn\" class=\"layer-tile\" onclick=\"toggleDarkMap()\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><path d=\"M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z\"/></svg><span>Dark</span></button>
    </div>
  </div>
  <div id=\"measureBar\" class=\"measure-bar\"><span id=\"measureTxt\">Tap map to measure</span><button class=\"chip\" style=\"padding:3px 9px;font-size:12px\" onclick=\"clearMeasure()\">Clear</button><button class=\"chip\" style=\"padding:3px 9px;font-size:12px\" onclick=\"toggleMeasure(false)\">Done</button></div>
  <div id=\"dirPanel\" class=\"dir-panel\"></div>
  <div id=\"toast\" class=\"toast\"></div>
  <div id=\"searchDrop\" style=\"position:absolute;top:110px;left:12px;right:12px;max-height:260px;overflow:auto;background:#fff;border-radius:16px;box-shadow:0 4px 18px rgba(32,33,36,.22);z-index:550;display:none\"></div>
  <div id=\"list\" class=\"list-pane\"></div>
  <div id=\"sheet\" class=\"sheet\">
    <div id=\"sheetHandle\" class=\"handle\" title=\"Expand / Collapse\"></div>
    <div class=\"sheet-hdr\">
      <div><h2 id=\"sTitle\"></h2><div id=\"sSub\" class=\"muted\"></div></div>
      <div style=\"display:flex;gap:6px;flex:none\">
        <button id=\"sExpand\" class=\"close-btn\" title=\"Expand / Collapse\" aria-label=\"Expand\"><svg class=\"icon-inline\" width=\"15\" height=\"15\" viewBox=\"0 0 24 24\"><path d=\"M18 15l-6-6-6 6\"/></svg></button>
        <button id=\"sClose\" class=\"close-btn\" aria-label=\"Close\">&times;</button>
      </div>
    </div>
    <div id=\"sBody\" style=\"margin-top:10px\"></div>
  </div>
  <div id=\"lightbox\" class=\"lightbox\" onclick=\"this.classList.remove('open')\"><img id=\"lightboxImg\" alt=\"Place photo\"></div>
  <div id=\"acctModal\" class=\"acct-backdrop\" onclick=\"if(event.target===this)closeAccountModal()\"><div id=\"acctCard\" class=\"acct-modal\"></div></div>
  <nav class=\"nav\">
    <button data-tab=\"explore\" class=\"active\"><span class=\"ic\"><svg width=\"19\" height=\"19\" viewBox=\"0 0 24 24\" aria-hidden=\"true\"><path d=\"M3 6l6-3 6 3 6-3v15l-6 3-6-3-6 3zM9 3v15m6-12v15\"/></svg></span>Explore</button>
    <button data-tab=\"you\"><span class=\"ic\"><svg width=\"19\" height=\"19\" viewBox=\"0 0 24 24\" aria-hidden=\"true\"><circle cx=\"12\" cy=\"8\" r=\"4\"/><path d=\"M4 20a8 8 0 0 1 16 0\"/></svg></span>You</button>
    <button data-tab=\"contribute\"><span class=\"ic\"><svg width=\"19\" height=\"19\" viewBox=\"0 0 24 24\" aria-hidden=\"true\"><circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M12 8v8m-4-4h8\"/></svg></span>Contribute</button>
  </nav>
</div>
<script src=\"https://unpkg.com/leaflet@1.9.4/dist/leaflet.js\"></script>
<script src=\"https://unpkg.com/algosdk@2.9.0/dist/browser/algosdk.min.js\"></script>
<script type=\"module\">
import { PeraWalletConnect } from 'https://esm.sh/@perawallet/connect@1.4.2?bundle';
window.PeraConnect = { PeraWalletConnect };
if (window.reconnectPeraIfPresent) window.reconnectPeraIfPresent();
</script>
<script>
const map = L.map('map', {zoomControl:true, attributionControl:false, worldCopyJump:true, zoomSnap:0.25, zoomDelta:1, wheelDebounceTime:40, inertia:true, inertiaDeceleration:3000}).setView([0, 0], 2);
L.control.attribution({prefix:false, position:'bottomright'}).addTo(map);
L.control.scale({imperial:true, metric:true, position:'bottomleft'}).addTo(map);
let tileLayer = null, activeTileLayer = null, darkMap = false;
function setTiles(name){
  if(activeTileLayer === name) return;
  activeTileLayer = name;
  const urls = {
    standard: 'https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png',
    satellite: 'https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}',
    terrain: 'https://tile.opentopomap.org/{z}/{x}/{y}.png',
    humanitarian: 'https://tile.openstreetmap.fr/hot/{z}/{x}/{y}.png',
    cycle: 'https://tile.openstreetmap.fr/cycle/{z}/{x}/{y}.png'
  };
  const base = urls[name] || urls.standard;
  if(tileLayer) map.removeLayer(tileLayer);
  tileLayer = L.tileLayer(base, {attribution:'<a href=\"#\" onclick=\"event.preventDefault();openAttributions()\" style=\"color:inherit;text-decoration:none;font-weight:600\">&copy; datom.maps</a>', updateWhenIdle:false, updateWhenZooming:false, keepBuffer:4, maxZoom:19}).addTo(map);
  document.querySelectorAll('.layer-tile[data-layer]').forEach(b => b.classList.toggle('active', b.dataset.layer === name));
}
setTiles('standard');
function toggleLayersPop(force){ const el=document.getElementById('layersPop'); const open = force !== undefined ? force : !el.classList.contains('open'); el.classList.toggle('open', open); document.getElementById('layersBtn').classList.toggle('active', open); }
function pickMapLayer(name){ setTiles(name); if(['standard','humanitarian','cycle'].includes(name)) dispatch({type:'map-layer', value:name}); toggleLayersPop(false); }
function toggleDarkMap(){ darkMap = !darkMap; document.getElementById('map').classList.toggle('map-dark', darkMap); document.getElementById('darkMapBtn').classList.toggle('active', darkMap); }
function openAttributions(){
  const sh = document.getElementById('sheet');
  sh.classList.add('open');
  document.getElementById('sTitle').textContent = 'Data & Map Attributions';
  document.getElementById('sSub').textContent = '© datom.maps';
  document.getElementById('sBody').innerHTML = `
    <div class=\"card\"><strong>datom.maps</strong><div class=\"muted\">Global decentralized map datoms &amp; user contributions</div></div>
    <div class=\"card\"><strong>Overture Maps</strong><div class=\"muted\">Open map data by Overture Maps Foundation</div></div>
    <div class=\"card\"><strong>OpenStreetMap</strong><div class=\"muted\">&copy; OpenStreetMap contributors (ODbL)</div></div>
    <div class=\"card\"><strong>Other Public Data Sources</strong><div class=\"muted\">Esri World Imagery, OpenTopoMap, OSRM routing, Nominatim geocoding, and open civic datasets</div></div>`;
}
const layer = L.layerGroup().addTo(map);
let vm = null, lastMarkerSig = '';
let toastTimer = null;
function showToast(msg, ms=2800){
  const el = document.getElementById('toast');
  if(!el) return;
  el.textContent = msg;
  el.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.classList.remove('show'), ms);
}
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
let queryTimer, markerTimer, lastQueryBbox = '';
const livePlaces = new Map();
function poiColor(cat){
  const c = String(cat || '').toLowerCase();
  if(c.includes('food') || c.includes('cafe') || c.includes('restaurant') || c.includes('drink') || c.includes('bar')) return '#f97316';
  if(c.includes('shop') || c.includes('market') || c.includes('grocer') || c.includes('store')) return '#1a73e8';
  if(c.includes('park') || c.includes('nature') || c.includes('garden')) return '#188038';
  if(c.includes('health') || c.includes('doctor') || c.includes('hospital') || c.includes('clinic')) return '#d93025';
  if(c.includes('art') || c.includes('museum') || c.includes('entertain')) return '#9333ea';
  return '#ea4335';
}
async function queryGlobal(force){
  const b=map.getBounds(), c=map.getCenter(), q=document.getElementById('q').value.trim();
  const south = Math.max(-85, b.getSouth()), north = Math.min(85, b.getNorth());
  const west = Math.max(-180, b.getWest()), east = Math.min(180, b.getEast());
  const bbox=[south.toFixed(4),west.toFixed(4),north.toFixed(4),east.toFixed(4)].join(',');
  const qKey = bbox + '|' + q;
  if(!force && qKey === lastQueryBbox) return;
  lastQueryBbox = qKey;
  try {
    const url = '/api/datoms/query?bbox='+encodeURIComponent(bbox)+'&limit=500'+(q?'&q='+encodeURIComponent(q):'')+(force?'&_='+Date.now():'');
    const r=await fetch(url);
    const d=await r.json();
    const places=Array.isArray(d)?d:(d.places||d.results||[]);
    logMsg(`sol query bbox=${bbox} -> ${places.length} places`);
    if(places.length){
      places.forEach(p => {
        if(p && p.id && Number.isFinite(Number(p.lat)) && Number.isFinite(Number(p.lng ?? p.lon))){
          livePlaces.set(p.id, {id:p.id, name:p.name||'', cat:p.category_group||p.category||'', lat:Number(p.lat), lng:Number(p.lng ?? p.lon)});
        }
      });
      if(livePlaces.size > 3000){
        const keys = Array.from(livePlaces.keys()).slice(0, livePlaces.size - 2200);
        keys.forEach(k => livePlaces.delete(k));
      }
      lastMarkerSig = '';
      renderMarkers();
      await dispatch({type:'sync-places', places, lat:c.lat, lng:c.lng, zoom:Math.round(map.getZoom())});
      if(force) showToast(`Loaded ${places.length} places in view`, 2200);
    } else {
      await dispatch({type:'map-camera', lat:c.lat, lng:c.lng, zoom:Math.round(map.getZoom())});
      renderMarkers();
    }
  } catch(e){logMsg('global query failed: '+e.message);}
}
function scheduleGlobal(force){clearTimeout(queryTimer);queryTimer=setTimeout(() => queryGlobal(!!force), force ? 150 : 300);}
function renderMarkers(){
  if(!vm) return;
  const tb = vm.top_bar || {};
  const filtered = (tb.active_category && tb.active_category !== 'All categories') || !!tb.open_now || !!(tb.search_query||'').trim();
  const byId = new Map();
  ((vm.map && vm.map.markers) || []).forEach(m => {
    const la = Number(m.lat), lo = Number(m.lng ?? m.lon);
    if(m.id && Number.isFinite(la) && Number.isFinite(lo)) byId.set(m.id, {id:m.id, name:m.name||'', cat:m.category||'', lat:la, lng:lo});
  });
  if(!filtered){
    livePlaces.forEach((m, id) => { if(!byId.has(id)) byId.set(id, m); });
  }
  const all = Array.from(byId.values());
  const bounds = map.getBounds().pad(0.15);
  const inView = all.filter(m => bounds.contains([m.lat, m.lng])).slice(0, 220);
  const list = inView.length ? inView : all.slice(0, 120);
  const z = map.getZoom();
  const showLabels = z >= 14;
  const pill = document.getElementById('placesCount');
  if(pill) pill.textContent = (inView.length === 0 && z >= 10) ? '0 places here · Tap to populate' : `${inView.length} places in view`;
  window._lastInViewCount = inView.length;
  const sig = (showLabels ? 'L:' : 'D:') + list.map(m => m.id).join(',');
  if(sig === lastMarkerSig) return;
  lastMarkerSig = sig;
  layer.clearLayers();
  list.forEach((m, idx) => {
    const col = poiColor(m.cat);
    const icon = L.divIcon({className:'poi-dot-wrap', html:`<div class=\"poi-dot\" style=\"background:${col}\"></div>`, iconSize:[16,16], iconAnchor:[8,8]});
    const mk = L.marker([m.lat, m.lng], {icon, zIndexOffset: 200})
      .on('click', (e) => { L.DomEvent.stopPropagation(e); dispatch({type:'select-place', id:m.id}); });
    if(showLabels && idx < 30 && m.name){
      mk.bindTooltip(m.name, {permanent:true, direction:'right', offset:[10,0], className:'poi-lbl'});
    } else if(m.name){
      mk.bindTooltip(m.name, {direction:'top', offset:[0,-8]});
    }
    mk.addTo(layer);
  });
}
map.on('moveend zoomend', () => { clearTimeout(markerTimer); markerTimer=setTimeout(renderMarkers, 80); scheduleGlobal(); });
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
const PRESET_SVG = {
  compass: '<svg class=\"icon-inline\" width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><circle cx=\"12\" cy=\"12\" r=\"9\"/><polygon points=\"16.24 7.76 14.12 14.12 7.76 16.24 9.88 9.88 16.24 7.76\"/></svg>',
  globe: '<svg class=\"icon-inline\" width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M3.6 9h16.8M3.6 15h16.8M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18\"/></svg>',
  mountain: '<svg class=\"icon-inline\" width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><path d=\"M3 19l6-11 4 7 3-5 5 9z\"/></svg>',
  bolt: '<svg class=\"icon-inline\" width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><polygon points=\"13 2 3 14 12 14 11 22 21 10 12 10 13 2\"/></svg>',
  leaf: '<svg class=\"icon-inline\" width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><path d=\"M11 20A7 7 0 0 1 4 13C4 7 11 3 20 3c0 9-4 17-9 17z\"/><path d=\"M4 20l8-8\"/></svg>',
  wallet: '<svg class=\"icon-inline\" width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><rect x=\"2\" y=\"5\" width=\"20\" height=\"14\" rx=\"2\"/><path d=\"M16 12h4\"/></svg>'
};
const MODE_SVG = {
  drive: '<svg width=\"15\" height=\"15\" viewBox=\"0 0 24 24\"><path d=\"M5 17h14v-5l-2-5H7l-2 5v5z\"/><circle cx=\"7.5\" cy=\"17.5\" r=\"1.5\"/><circle cx=\"16.5\" cy=\"17.5\" r=\"1.5\"/></svg>',
  walk: '<svg width=\"15\" height=\"15\" viewBox=\"0 0 24 24\"><circle cx=\"13\" cy=\"4\" r=\"2\"/><path d=\"M10 21l2-6 3 2v4M9 11l3-3 3 2 3-1\"/></svg>',
  bike: '<svg width=\"15\" height=\"15\" viewBox=\"0 0 24 24\"><circle cx=\"5.5\" cy=\"17.5\" r=\"3.5\"/><circle cx=\"18.5\" cy=\"17.5\" r=\"3.5\"/><path d=\"M12 17.5V14l-3-3 4-3 2 3h2\"/></svg>'
};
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
    const c = map.getCenter(), bPad = map.getBounds().pad(0.6), maxDistM = map.getZoom() >= 11 ? 25000 : 80000;
    const localSres = sres
      .map(r => {
        const la = Number(r.lat), lo = Number(r.lng ?? r.lon);
        const dist = (Number.isFinite(la) && Number.isFinite(lo)) ? c.distanceTo(L.latLng(la, lo)) : Infinity;
        return Object.assign({}, r, {lat: la, lng: lo, _dist: dist});
      })
      .filter(r => map.getZoom() < 4 || bPad.contains([r.lat, r.lng]) || r._dist <= maxDistM)
      .sort((a, b) => a._dist - b._dist);
    drop.innerHTML = !(tb.search_query || '').trim()
      ? recent.map(q => `<div class=\"card\" onclick=\"dispatch({type:'search-submit',value:${JSON.stringify(q)}})\">${q}</div>`).join('') + (recent.length ? `<div class=\"card\" onclick=\"dispatch({type:'clear-recents'})\">Clear recent searches</div>` : '')
      : (localSres.length ? localSres.map(r => `<div class=\"card\" onclick=\"pickSearch('${r.id}',${r.lat},${r.lng})\"><strong>${escHtml(r.name)}</strong><div class=\"muted\">${[r.category,r.address,Number.isFinite(r._dist)?fmtDist(r._dist):''].filter(Boolean).join(' · ')}</div></div>`).join('') : '<div class=\"card muted\">No matching places in this area.</div>') + `<div class=\"card\" style=\"color:#0b57d0;font-weight:600;display:flex;align-items:center;gap:8px\" onclick=\"geocodeGlobal(document.getElementById('q').value)\"><svg class=\"icon-inline\" width=\"15\" height=\"15\" viewBox=\"0 0 24 24\"><circle cx=\"11\" cy=\"11\" r=\"7\"/><path d=\"M21 21l-4.35-4.35\"/></svg><span>Search in this area for \"${(tb.search_query||'').replace(/</g,'&lt;')}\"</span></div>`;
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
  renderMarkers();
  const wtop = (vm.you_sheet && vm.you_sheet.wallet) || {};
  const ptop = wtop.profile || {};
  const pbtn = document.getElementById('profileBtn');
  if(pbtn){
    const av = ptop.avatar || '';
    pbtn.style.border = wtop.mode === 'connected' ? '2px solid #188038' : '0';
    if(av.startsWith('data:image/')){ pbtn.innerHTML = `<img src=\"${av}\" style=\"width:100%;height:100%;border-radius:50%;object-fit:cover\">`; }
    else if(av.startsWith('preset:')){ pbtn.innerHTML = PRESET_SVG[av.slice(7)] || PRESET_SVG.compass; }
    else if(ptop.name){ pbtn.textContent = ptop.name[0].toUpperCase(); pbtn.style.fontSize = '16px'; }
  }
  if(document.getElementById('acctModal') && document.getElementById('acctModal').classList.contains('open')) renderAccountModal();
  const markers = (vm.map && vm.map.markers) || [];
  const listEl = document.getElementById('list');
  listEl.classList.toggle('open', tb.view_mode === 'list');
  if(tb.view_mode === 'list'){
    listEl.innerHTML = markers.slice(0, 100).map(m => `<div class=\"card\" style=\"display:flex;justify-content:space-between;align-items:center;gap:10px\" data-id=\"${m.id}\"><div><strong>${m.name}</strong><div class=\"muted\">${Number(m.lat).toFixed(4)}, ${Number(m.lng).toFixed(4)}</div></div><button class=\"chip\" style=\"padding:6px 10px;font-size:12px\" onclick=\"event.stopPropagation();openDirections(${m.lat},${m.lng},${JSON.stringify(m.name||'')})\">Directions</button></div>`).join('');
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
    const presets = ['compass','globe','mountain','bolt','leaf','wallet'];
    const avHtml = av.startsWith('data:image/') ? `<img src=\"${av}\" style=\"width:56px;height:56px;border-radius:50%;object-fit:cover;border:2px solid #0b57d0\">`
      : av.startsWith('preset:') ? `<div style=\"width:56px;height:56px;border-radius:50%;background:#0b57d0;color:#fff;display:grid;place-items:center\">${PRESET_SVG[av.slice(7)] || PRESET_SVG.compass}</div>`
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
      <div class=\"actions\" style=\"margin-bottom:10px\">${presets.map(k=>`<button class=\"chip\" onclick=\"dispatch({type:'profile-avatar',avatar:'preset:${k}'})\">${PRESET_SVG[k]}<span>${k}</span></button>`).join('')}</div>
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
    renderPlaceSheet(ps);
  } else if (ys.visible) {
    sh.classList.add('open');
    const w = ys.wallet || {};
    const connected = w.mode === 'connected' && w.address;
    const bals = w.balances || {};
    const errs = (ys.validation_errors || []).map(e => `<div style=\"color:#d93025;font-size:13px;margin-top:4px\">${e}</div>`).join('');
    document.getElementById('sTitle').textContent = 'You & Pera Wallet';
    document.getElementById('sSub').textContent = connected ? `Connected: ${w.address.slice(0,8)}...${w.address.slice(-6)} · ${bals.atls ?? '—'} ATLS · ${bals.algo != null ? Number(bals.algo).toFixed(4) : '—'} ALGO` : 'Guest mode · Native token: ATLS (ASA 3804567837)';
    document.getElementById('sBody').innerHTML = `${errs}<div class=\"actions\">${connected ? `<button class=\"chip\" style=\"background:#0b57d0;color:#fff;border-color:transparent\" onclick=\"refreshAtls('${w.address}')\">Refresh ATLS</button><button class=\"chip\" style=\"color:#d93025\" onclick=\"disconnectPeraWallet()\">Disconnect Wallet</button>` : `<button class=\"chip\" style=\"background:#ffee55;color:#111;border-color:#e5d22b\" onclick=\"connectPeraWallet()\">Connect Pera Wallet</button><button class=\"chip\" onclick=\"connectAlgoPrompt()\">Enter Address</button>`}<button class=\"chip\" onclick=\"editNamePrompt()\">Edit Name</button><button class=\"chip\" onclick=\"dispatch({type:'export-user-data'})\">Export Datoms</button><button class=\"chip\" style=\"color:#d93025\" onclick=\"dispatch({type:'clear-user-data'})\">Clear Data</button></div><div class=\"card\" style=\"margin-top:10px;background:#f8f9fa;border-radius:14px;border:1px solid #e8eaed\"><strong>ATLS Treasury &amp; Rewards Pool</strong><div class=\"muted\" style=\"font-family:ui-monospace,monospace;font-size:11.5px;word-break:break-all;margin-top:4px\">${TREASURY_ADDRESS}</div><div class=\"muted\">All ATLS payments (ASA 3804567837) are routed here, and contributor rewards are distributed from this address.</div><div class=\"actions\" style=\"margin-top:6px\"><button class=\"chip\" style=\"padding:4px 10px;font-size:12px\" onclick=\"navigator.clipboard&&navigator.clipboard.writeText(TREASURY_ADDRESS);showToast('Treasury address copied')\">Copy Treasury Address</button></div></div><h3>Saved Places</h3>` + ((ys.saved_places||[]).map(p => `<div class=\"card\">${p.name}</div>`).join('') || '<div class=\"muted\">No saved places yet.</div>') + '<div class=\"actions\"><button class=\"chip\" onclick=\"dispatch({type:\\'settings\\',value:\\'open\\'})\">Settings</button></div>';
  } else if (cs.visible) {
    sh.classList.add('open');
    const w = (ys && ys.wallet) || {};
    const connected = w.mode === 'connected' && w.address;
    const atlsBal = w.balances && w.balances.atls != null ? w.balances.atls : '—';
    document.getElementById('sTitle').textContent = 'Contribute';
    document.getElementById('sSub').textContent = 'Contribute public map data or post reviews (5 ATLS per review).';
    document.getElementById('sBody').innerHTML = `${!connected ? `<div class=\"card\" style=\"margin-bottom:10px\"><strong>Login required for reviews</strong><div class=\"muted\">Connect Pera Wallet to post reviews (5 ATLS · ASA 3804567837). Payments &amp; rewards route via <code>${TREASURY_ADDRESS.slice(0,8)}...${TREASURY_ADDRESS.slice(-6)}</code>.</div><div class=\"actions\"><button class=\"chip\" style=\"background:#ffee55;color:#111;border-color:#e5d22b\" onclick=\"connectPeraWallet()\">Connect Pera Wallet</button><button class=\"chip\" onclick=\"connectAlgoPrompt()\">Enter Address</button></div></div>` : `<div class=\"muted\" style=\"margin-bottom:8px\">Connected · Balance: <strong>${atlsBal} ATLS</strong> · Reviews cost 5 ATLS (Treasury: ${TREASURY_ADDRESS.slice(0,6)}...${TREASURY_ADDRESS.slice(-6)})</div>`}<div class=\"actions\"><button class=\"chip\" onclick=\"contributeRadius(50)\">Contribute 50 mi</button><button class=\"chip\" onclick=\"contributeRadius(100)\">Contribute 100 mi</button></div><div id=\"radStatus\" class=\"muted\" style=\"margin-top:8px\"></div>`;
  } else {
    sh.classList.remove('open');
  }
  const pillBtn = document.getElementById('placesPill');
  if(pillBtn) pillBtn.classList.toggle('hidden', sh.classList.contains('open') || listEl.classList.contains('open') || drop.style.display === 'block');
}
const ATLS_ASSET_ID = 3804567837;
const TREASURY_ADDRESS = '57NTVFQXZ6TQCVK4QR6EGXLRXKUZEOYQRBCTYIOW2CPX6UV64YARV33734';
let activePlaceTab = 'overview', draftRating = 0, draftPhoto = null, localPlacePhotos = {};
const UI_SVG = {
  dir: '<svg width=\"15\" height=\"15\" viewBox=\"0 0 24 24\"><path d=\"M3 11l19-9-9 19-2-8-8-2z\"/></svg>',
  save: '<svg width=\"15\" height=\"15\" viewBox=\"0 0 24 24\"><path d=\"M19 21l-7-5-7 5V5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2z\"/></svg>',
  share: '<svg width=\"15\" height=\"15\" viewBox=\"0 0 24 24\"><circle cx=\"18\" cy=\"5\" r=\"3\"/><circle cx=\"6\" cy=\"12\" r=\"3\"/><circle cx=\"18\" cy=\"19\" r=\"3\"/><path d=\"M8.59 13.51l6.83 3.98M15.41 6.51l-6.82 3.98\"/></svg>',
  phone: '<svg width=\"15\" height=\"15\" viewBox=\"0 0 24 24\"><path d=\"M22 16.92v3a2 2 0 0 1-2.18 2 19.79 19.79 0 0 1-8.63-3.07 19.5 19.5 0 0 1-6-6 19.79 19.79 0 0 1-3.07-8.67A2 2 0 0 1 4.11 2h3a2 2 0 0 1 2 1.72c.12.96.36 1.9.7 2.81a2 2 0 0 1-.45 2.11L8.09 9.91a16 16 0 0 0 6 6l1.27-1.27a2 2 0 0 1 2.11-.45c.91.34 1.85.58 2.81.7A2 2 0 0 1 22 16.92z\"/></svg>',
  web: '<svg width=\"15\" height=\"15\" viewBox=\"0 0 24 24\"><circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M3.6 9h16.8M3.6 15h16.8M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18\"/></svg>',
  pin: '<svg width=\"16\" height=\"16\" viewBox=\"0 0 24 24\"><path d=\"M21 10c0 7-9 13-9 13s-9-6-9-13a9 9 0 0 1 18 0z\"/><circle cx=\"12\" cy=\"10\" r=\"3\"/></svg>',
  clock: '<svg width=\"16\" height=\"16\" viewBox=\"0 0 24 24\"><circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M12 7v5l3 2\"/></svg>',
  cam: '<svg width=\"16\" height=\"16\" viewBox=\"0 0 24 24\"><path d=\"M23 19a2 2 0 0 1-2 2H3a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h4l2-3h6l2 3h4a2 2 0 0 1 2 2z\"/><circle cx=\"12\" cy=\"13\" r=\"4\"/></svg>',
  cross: '<svg width=\"16\" height=\"16\" viewBox=\"0 0 24 24\"><circle cx=\"12\" cy=\"12\" r=\"6\"/><path d=\"M12 2v3m0 14v3M2 12h3m14 0h3\"/></svg>'
};
function escHtml(s){ return String(s||'').replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;'); }
function renderStars(avg){
  const n = Math.round(avg || 0);
  return `<span class=\"stars\">${'★'.repeat(n)}${'☆'.repeat(5-n)}</span>`;
}
function openLightbox(src){
  document.getElementById('lightboxImg').src = src;
  document.getElementById('lightbox').classList.add('open');
}
function setPlaceTab(t){
  activePlaceTab = t;
  if(vm && vm.place_sheet && vm.place_sheet.visible) renderPlaceSheet(vm.place_sheet);
}
function setDraftStar(n){
  draftRating = n;
  if(vm && vm.place_sheet && vm.place_sheet.visible) renderPlaceSheet(vm.place_sheet);
}
function pickPlacePhoto(input, placeId){
  const f = input.files && input.files[0];
  if(!f) return;
  const img = new Image();
  img.onload = () => {
    const maxW = 640, s = Math.min(1, maxW / Math.max(img.width, img.height));
    const c = document.createElement('canvas'); c.width = Math.round(img.width*s); c.height = Math.round(img.height*s);
    c.getContext('2d').drawImage(img, 0, 0, c.width, c.height);
    const dataUrl = c.toDataURL('image/jpeg', 0.78);
    draftPhoto = dataUrl;
    localPlacePhotos[placeId] = localPlacePhotos[placeId] || [];
    localPlacePhotos[placeId].unshift(dataUrl);
    showToast('Photo added to place');
    if(vm && vm.place_sheet && vm.place_sheet.visible) renderPlaceSheet(vm.place_sheet);
  };
  img.src = URL.createObjectURL(f);
}
async function payAtlsToTreasury(senderAddr, amount, noteText){
  const pw = getPeraWallet();
  if(!pw || !pw.isConnected || !window.algosdk) return null;
  showToast(`Approve ${amount} ATLS payment in Pera Wallet…`, 4500);
  const client = new window.algosdk.Algodv2('', 'https://mainnet-api.algonode.cloud', '');
  const sp = await client.getTransactionParams().do();
  const txn = window.algosdk.makeAssetTransferTxnWithSuggestedParamsFromObject({
    from: senderAddr,
    to: TREASURY_ADDRESS,
    assetIndex: ATLS_ASSET_ID,
    amount: Number(amount),
    note: new TextEncoder().encode(noteText || 'datom.maps ATLS payment'),
    suggestedParams: sp
  });
  const signed = await pw.signTransaction([[{txn, signers: [senderAddr]}]]);
  const res = await client.sendRawTransaction(signed[0]).do();
  return res && (res.txId || res.txid) || null;
}
async function submitPlaceReview(placeId){
  const w = (vm && vm.you_sheet && vm.you_sheet.wallet) || {};
  if(w.mode !== 'connected' || !w.address){
    showToast('Connect Pera Wallet to post a review (5 ATLS)', 3200);
    return;
  }
  const atls = w.balances && w.balances.atls;
  if(atls == null || Number(atls) < 5){
    showToast('Insufficient ATLS balance (5 ATLS required)', 3200);
    return;
  }
  const ta = document.getElementById('revInput');
  const txt = ta ? ta.value.trim() : '';
  if(!draftRating){ showToast('Select a star rating first'); return; }
  if(!txt){ showToast('Write a short review first'); return; }
  let txId = null;
  const pw = getPeraWallet();
  if(pw && pw.isConnected && window.algosdk){
    try {
      txId = await payAtlsToTreasury(w.address, 5, 'datom.maps review:' + placeId);
    } catch(e) {
      showToast('Pera ATLS payment cancelled: ' + (e && e.message || 'rejected'), 4000);
      return;
    }
  }
  await dispatch({type:'rating', value: draftRating});
  await dispatch({type:'review', value: txt});
  if(draftPhoto) await dispatch({type:'photo', value: draftPhoto});
  await dispatch(txId ? {type:'submit-contribution', tx_id: txId} : {type:'submit-contribution'});
  const cs = (vm && vm.contribute_sheet) || {};
  if(cs.errors && cs.errors.length){
    showToast(cs.errors[0], 3500);
    return;
  }
  draftRating = 0;
  draftPhoto = null;
  if(txId) refreshAtls(w.address);
  showToast(cs.status || 'Review posted (-5 ATLS)', 3200);
}
function renderPlaceSheet(ps){
  const p = ps.place || {};
  const lat = p.lat, lng = p.lng != null ? p.lng : p.lon;
  const rs = ps.rating_summary || {};
  const reviews = ps.contributions || [];
  const photos = [];
  if(p.photo) photos.push(p.photo);
  if(Array.isArray(p.photos)) p.photos.forEach(x => photos.push(x));
  reviews.forEach(r => { if(r.photo) photos.push(r.photo); });
  (localPlacePhotos[p.id] || []).forEach(x => { if(!photos.includes(x)) photos.push(x); });

  const isOpen = String(p.status||'').toLowerCase().includes('open') || p.open_now === true;
  const hoursTxt = typeof p.opening_hours === 'string' ? p.opening_hours : (isOpen ? 'Open now' : 'Hours not listed');
  document.getElementById('sTitle').textContent = p.name || 'Place';
  document.getElementById('sSub').innerHTML = `${rs.count ? `<strong>${Number(rs.average).toFixed(1)}</strong> ${renderStars(rs.average)} (${rs.count}) · ` : ''}${escHtml(p.category_group || p.category || 'Place')} · <span class=\"${isOpen?'status-open':'status-closed'}\">${isOpen?'Open':'Hours vary'}</span> · ${fmtDist(ps.distance_meters || 0)}`;

  const actionRow = `<div class=\"actions\" style=\"flex-wrap:nowrap;overflow-x:auto;padding-bottom:2px\">
    <button class=\"chip\" style=\"background:#0b57d0;color:#fff;border-color:transparent\" onclick=\"openDirections(${lat},${lng},${JSON.stringify(p.name||'')})\">${UI_SVG.dir}<span>Directions</span></button>
    <button class=\"chip\" onclick=\"dispatch({type:'toggle-save',id:'${p.id}'})\">${UI_SVG.save}<span>${ps.saved?'Saved':'Save'}</span></button>
    <button class=\"chip\" onclick=\"dispatch({type:'share',id:'${p.id}'})\">${UI_SVG.share}<span>Share</span></button>
    ${p.phone?`<button class=\"chip\" onclick=\"dispatch({type:'open-contact',id:'${p.id}',value:'phone'})\">${UI_SVG.phone}<span>Call</span></button>`:''}
    ${p.website?`<button class=\"chip\" onclick=\"dispatch({type:'open-contact',id:'${p.id}',value:'website'})\">${UI_SVG.web}<span>Website</span></button>`:''}
  </div>`;

  const photoStrip = `<div class=\"photo-strip\">
    ${photos.map(src => `<div class=\"photo-tile\" onclick=\"openLightbox('${src}')\"><img src=\"${src}\" alt=\"Place photo\"></div>`).join('')}
    <label class=\"photo-tile\">${UI_SVG.cam}<span>Add photo</span><input type=\"file\" accept=\"image/*\" style=\"display:none\" onchange=\"pickPlacePhoto(this,'${p.id}')\"></label>
  </div>`;

  const tabs = `<div class=\"subtabs\">
    ${[['overview','Overview'],['reviews',`Reviews (${reviews.length})`],['photos',`Photos (${photos.length})`],['about','About']].map(([k,lbl]) =>
      `<button class=\"subtab ${activePlaceTab===k?'active':''}\" onclick=\"setPlaceTab('${k}')\">${lbl}</button>`
    ).join('')}
  </div>`;

  let tabBody = '';
  if(activePlaceTab === 'overview'){
    tabBody = `
      <div class=\"info-row\">${UI_SVG.pin}<div class=\"info-main\">${escHtml(p.address || 'Address not listed')}</div>${p.address?`<button class=\"info-act\" onclick=\"navigator.clipboard&&navigator.clipboard.writeText(${JSON.stringify(p.address)});showToast('Address copied')\">Copy</button>`:''}</div>
      <div class=\"info-row\">${UI_SVG.clock}<div class=\"info-main\">${escHtml(hoursTxt)}</div></div>
      ${p.phone?`<div class=\"info-row\">${UI_SVG.phone}<div class=\"info-main\">${escHtml(p.phone)}</div><button class=\"info-act\" onclick=\"dispatch({type:'open-contact',id:'${p.id}',value:'phone'})\">Call</button></div>`:''}
      ${p.website?`<div class=\"info-row\">${UI_SVG.web}<div class=\"info-main\">${escHtml(p.website)}</div><button class=\"info-act\" onclick=\"dispatch({type:'open-contact',id:'${p.id}',value:'website'})\">Open</button></div>`:''}
      <div class=\"info-row\">${UI_SVG.cross}<div class=\"info-main\">${Number(lat).toFixed(5)}, ${Number(lng).toFixed(5)} · ${ps.walk_minutes||0} min walk · ${ps.drive_minutes||0} min drive</div><button class=\"info-act\" onclick=\"navigator.clipboard&&navigator.clipboard.writeText('${Number(lat).toFixed(6)},${Number(lng).toFixed(6)}');showToast('Coordinates copied')\">Copy</button></div>
      <div style=\"margin-top:12px;padding:12px;background:#f8f9fa;border-radius:14px\">
        <div style=\"font-weight:700;font-size:14px\">Rate and review · 5 ATLS</div>
        <div class=\"muted\">Login with Pera Wallet to contribute reviews (costs 5 ATLS)</div>
        <div style=\"margin-top:6px\">${[1,2,3,4,5].map(n => `<button class=\"star-pick ${n<=draftRating?'on':''}\" onclick=\"setDraftStar(${n});setPlaceTab('reviews')\">★</button>`).join('')}</div>
      </div>`;
  } else if(activePlaceTab === 'reviews'){
    const w = (vm && vm.you_sheet && vm.you_sheet.wallet) || {};
    const connected = w.mode === 'connected' && w.address;
    const atlsBal = w.balances && w.balances.atls != null ? Number(w.balances.atls) : null;
    const counts = [5,4,3,2,1].map(st => reviews.filter(r => Number(r.rating) === st).length);
    const total = reviews.length || 1;
    const composerHtml = !connected
      ? `<div style=\"padding:12px;margin:10px 0;background:#f8f9fa;border-radius:14px\">
           <div style=\"font-weight:700;font-size:14px\">Login to contribute reviews</div>
           <div class=\"muted\">Posting a review costs <strong>5 ATLS</strong> (ASA 3804567837). Connect your Pera Wallet to continue.</div>
           <div class=\"actions\" style=\"margin-top:8px\">
             <button class=\"chip\" style=\"background:#ffee55;color:#111;border-color:#e5d22b\" onclick=\"connectPeraWallet()\">Connect Pera Wallet</button>
             <button class=\"chip\" onclick=\"connectAlgoPrompt()\">Enter Address</button>
           </div>
         </div>`
      : `<div style=\"padding:10px 0;border-bottom:1px solid #f1f3f4\">
           <div style=\"display:flex;justify-content:space-between;align-items:center;margin-bottom:4px\">
             <span class=\"muted\">Review fee: <strong>5 ATLS</strong> · Balance: <strong>${atlsBal != null ? atlsBal : '—'} ATLS</strong></span>
             <button class=\"chip\" style=\"padding:4px 10px;font-size:12px\" onclick=\"refreshAtls('${w.address}')\">Refresh ATLS</button>
           </div>
           ${(atlsBal == null || atlsBal < 5) ? '<div style=\"color:#d93025;font-size:12.5px;margin-bottom:6px\">You need at least 5 ATLS in your connected wallet to post a review.</div>' : ''}
           <div style=\"margin-bottom:4px\">${[1,2,3,4,5].map(n => `<button class=\"star-pick ${n<=draftRating?'on':''}\" onclick=\"setDraftStar(${n})\">★</button>`).join('')}</div>
           <textarea id=\"revInput\" rows=\"3\" placeholder=\"Share details of your own experience at this place…\" style=\"width:100%;padding:9px;border:1px solid #dadce0;border-radius:12px;font:13.5px inherit;resize:none\"></textarea>
           <div class=\"actions\" style=\"margin-top:8px\">
             <button class=\"chip\" style=\"background:#0b57d0;color:#fff;border-color:transparent\" onclick=\"submitPlaceReview('${p.id}')\">Post Review (5 ATLS)</button>
             <label class=\"chip\">${UI_SVG.cam}<span>${draftPhoto?'Photo attached':'Add Photo'}</span><input type=\"file\" accept=\"image/*\" style=\"display:none\" onchange=\"pickPlacePhoto(this,'${p.id}')\"></label>
           </div>
         </div>`;
    tabBody = `
      <div style=\"display:flex;gap:14px;align-items:center;padding:8px 0 12px;border-bottom:1px solid #f1f3f4\">
        <div style=\"text-align:center;min-width:74px\">
          <div style=\"font-size:32px;font-weight:700;line-height:1\">${rs.count ? Number(rs.average).toFixed(1) : '—'}</div>
          <div>${renderStars(rs.average)}</div>
          <div class=\"muted\">${rs.count || 0} reviews</div>
        </div>
        <div style=\"flex:1\">${[5,4,3,2,1].map((st,i) => `<div class=\"hist-row\"><span>${st}</span><div class=\"hist-bar\"><div class=\"hist-fill\" style=\"width:${Math.round(counts[i]/total*100)}%\"></div></div></div>`).join('')}</div>
      </div>
      ${composerHtml}
      ${reviews.length ? reviews.map(r => `
        <div class=\"review-card\">
          <div class=\"review-hdr\">
            <div class=\"rev-av\">${escHtml((r.author||r.client||'U')[0].toUpperCase())}</div>
            <div><div style=\"font-weight:600;font-size:13.5px\">${escHtml(r.author|| (r.client ? r.client.slice(0,6)+'...'+r.client.slice(-4) : 'Datom Explorer'))}</div><div>${renderStars(r.rating)}</div></div>
          </div>
          <div style=\"font-size:13.5px;line-height:1.45\">${escHtml(r.text)}</div>
          ${r.photo?`<img src=\"${r.photo}\" onclick=\"openLightbox('${r.photo}')\" style=\"margin-top:8px;max-width:140px;border-radius:10px;cursor:pointer\">`:''}
        </div>`).join('') : '<div class=\"muted\" style=\"padding:14px 0\">No reviews yet. Be the first to review!</div>'}`;
  } else if(activePlaceTab === 'photos'){
    tabBody = `
      <div class=\"actions\"><label class=\"chip\" style=\"background:#0b57d0;color:#fff;border-color:transparent\">${UI_SVG.cam}<span>Add a photo</span><input type=\"file\" accept=\"image/*\" style=\"display:none\" onchange=\"pickPlacePhoto(this,'${p.id}')\"></label></div>
      ${photos.length ? `<div class=\"photo-grid\">${photos.map(src => `<img src=\"${src}\" onclick=\"openLightbox('${src}')\" alt=\"Place photo\">`).join('')}</div>` : '<div class=\"muted\" style=\"padding:16px 0\">No photos yet — upload one to help the community.</div>'}`;
  } else {
    tabBody = `
      <div class=\"info-row\"><strong>Category</strong><div class=\"info-main\" style=\"text-align:right\">${escHtml(p.category_group || p.category || 'General')}</div></div>
      <div class=\"info-row\"><strong>Datom ID</strong><div class=\"info-main\" style=\"text-align:right;font-family:ui-monospace,monospace;font-size:12px\">${escHtml(p.id)}</div></div>
      <div class=\"info-row\"><strong>Coordinates</strong><div class=\"info-main\" style=\"text-align:right\">${Number(lat).toFixed(6)}, ${Number(lng).toFixed(6)}</div></div>
      <div class=\"actions\"><button class=\"chip\" onclick=\"dispatch({type:'tab',value:'contribute'})\">Suggest an edit / Contribute nearby</button></div>`;
  }
  document.getElementById('sBody').innerHTML = actionRow + photoStrip + tabs + tabBody;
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
let peraWallet = null;
function getPeraWallet(){
  if(!peraWallet && window.PeraConnect && window.PeraConnect.PeraWalletConnect){
    peraWallet = new window.PeraConnect.PeraWalletConnect({chainId: 416001});
  }
  return peraWallet;
}
async function connectPeraWallet(){
  const pw = getPeraWallet();
  if(!pw){ showToast('Pera Connect SDK not loaded — use Enter Address instead', 3500); return; }
  try {
    showToast('Opening Pera Wallet…', 2400);
    const accounts = await pw.connect();
    const addr = accounts && accounts[0];
    if(!addr){ showToast('No Algorand account returned by Pera', 3000); return; }
    pw.connector && pw.connector.on('disconnect', () => { dispatch({type:'wallet-disconnect'}); });
    await dispatch({type:'wallet-connect-address', address: addr, method:'pera'});
    await refreshAtls(addr);
    showToast('Connected Pera Wallet: ' + addr.slice(0,6) + '...' + addr.slice(-4), 3000);
  } catch(e) {
    if(String(e && e.message || '').toLowerCase().includes('closed')) return;
    logMsg('Pera connect error: ' + (e && e.message || e));
    showToast('Pera Wallet login failed: ' + (e && e.message || 'cancelled'), 3500);
  }
}
async function disconnectPeraWallet(){
  try { const pw = getPeraWallet(); if(pw) await pw.disconnect(); } catch(_){}
  await dispatch({type:'wallet-disconnect'});
  showToast('Wallet disconnected');
}
async function reconnectPeraIfPresent(){
  try {
    const pw = getPeraWallet();
    if(!pw) return;
    const accounts = await pw.reconnectSession();
    if(accounts && accounts[0]){
      await dispatch({type:'wallet-connect-address', address: accounts[0], method:'pera'});
      await refreshAtls(accounts[0]);
    }
  } catch(_){}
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
function placesPillClick(){
  if(window._lastInViewCount === 0 && map.getZoom() >= 10){
    showToast('Populating 50 mi radius on datom.maps…', 3500);
    contributeRadius(50);
  } else {
    queryGlobal(true);
  }
}
async function contributeRadius(miles){
  const c = map.getCenter();
  const el = document.getElementById('radStatus');
  if(el) el.textContent = `Requesting ${miles} mi contribution to sol...`;
  logMsg(`contributeRadius ${miles}mi @ ${c.lat.toFixed(4)},${c.lng.toFixed(4)}`);
  try {
    const r = await fetch('/api/contribute/radius', {method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify({lat:c.lat, lon:c.lng, radius_miles:miles, contributor:'jolt-http-web'})});
    const j = await r.json();
    if(el) el.textContent = `Job ${j.job_id} (${j.status}): ${j.tiles_total} tiles total, ${j.tiles_already_in_datoms} already in datoms.`;
    if(j.job_id){ const poll=async()=>{try{const s=await (await fetch('/api/contribute/status/'+encodeURIComponent(j.job_id))).json(); if(el)el.textContent=`Job ${j.job_id}: ${s.status} (${s.tiles_converted||0} new tiles)`; const pill=document.getElementById('placesCount'); if(pill && s.tiles_remaining) pill.textContent=`Populating… ${s.tiles_remaining} tiles left`; scheduleGlobal(true); if(!['complete','completed','failed','error'].includes(String(s.status).toLowerCase()))setTimeout(poll,2500);}catch(e){setTimeout(poll,5000)}}; setTimeout(poll,1500); }
  } catch(err) {
    if(el) el.textContent = 'Error: ' + err.message;
  }
}
let userDot = null, userAccRing = null, userLatLng = null;
let routeLayer = null, routeCasing = null, routeDest = null, routeMode = 'driving';
let droppedPin = null;
let measureMode = false, measurePts = [], measureLine = null, measureDots = [];

function fmtDist(m){
  const km = vm && vm.settings && vm.settings.distance_unit === 'km';
  if(km) return m >= 1000 ? (m/1000).toFixed(2) + ' km' : Math.round(m) + ' m';
  return (m / 1609.344).toFixed(2) + ' mi';
}
function fmtDur(sec){
  const mins = Math.max(1, Math.round(sec / 60));
  return mins >= 60 ? `${Math.floor(mins/60)} hr ${mins%60} min` : `${mins} min`;
}
function clearRoute(){
  if(routeLayer){ routeLayer.remove(); routeLayer=null; }
  if(routeCasing){ routeCasing.remove(); routeCasing=null; }
  document.getElementById('dirPanel').classList.remove('open');
  routeDest = null;
}
async function openDirections(dLat, dLng, dName, mode){
  routeDest = {lat: dLat, lng: dLng, name: dName || `${dLat.toFixed(4)}, ${dLng.toFixed(4)}`};
  routeMode = mode || routeMode || 'driving';
  const orig = userLatLng || map.getCenter();
  const panel = document.getElementById('dirPanel');
  panel.classList.add('open');
  panel.innerHTML = `<div style=\"display:flex;justify-content:space-between;align-items:center\"><strong>Directions to ${routeDest.name}</strong><button class=\"close-btn\" onclick=\"clearRoute()\">&times;</button></div><div class=\"muted\">Calculating route…</div>`;
  const prof = routeMode === 'foot' ? 'foot' : (routeMode === 'cycling' ? 'bike' : 'driving');
  try {
    const url = `https://router.project-osrm.org/route/v1/${prof}/${orig.lng},${orig.lat};${dLng},${dLat}?overview=full&geometries=geojson&steps=true`;
    const r = await fetch(url);
    const j = await r.json();
    const rt = j.routes && j.routes[0];
    if(!rt){ panel.innerHTML += '<div class=\"muted\" style=\"color:#d93025\">No route found between these points.</div>'; return; }
    const coords = rt.geometry.coordinates.map(([lo,la]) => [la, lo]);
    if(routeCasing) routeCasing.remove();
    if(routeLayer) routeLayer.remove();
    routeCasing = L.polyline(coords, {color:'#fff', weight:9, opacity:0.95}).addTo(map);
    routeLayer = L.polyline(coords, {color:'#1a73e8', weight:5, opacity:0.95}).addTo(map);
    map.fitBounds(routeLayer.getBounds(), {padding:[60, 80]});
    const steps = (rt.legs && rt.legs[0] && rt.legs[0].steps || []).slice(0, 14).map(s => {
      const m = s.maneuver || {};
      const label = [m.type, m.modifier, s.name ? 'onto ' + s.name : ''].filter(Boolean).join(' ');
      return `<div class=\"dir-step\"><span>${label || 'Continue'}</span><span class=\"muted\">${fmtDist(s.distance || 0)}</span></div>`;
    }).join('');
    panel.innerHTML = `
      <div style=\"display:flex;justify-content:space-between;align-items:center\">
        <div><strong style=\"font-size:16px\">${fmtDur(rt.duration)}</strong> <span class=\"muted\">(${fmtDist(rt.distance)})</span></div>
        <button class=\"close-btn\" onclick=\"clearRoute()\">&times;</button>
      </div>
      <div class=\"muted\">${userLatLng ? 'Your Location' : 'Map Center'} → ${routeDest.name}</div>
      <div class=\"dir-modes\">
        <button class=\"chip\" style=\"${routeMode==='driving'?'background:#0b57d0;color:#fff;border-color:transparent':''}\" onclick=\"openDirections(${dLat},${dLng},${JSON.stringify(routeDest.name)},'driving')\">${MODE_SVG.drive}<span>Drive</span></button>
        <button class=\"chip\" style=\"${routeMode==='foot'?'background:#0b57d0;color:#fff;border-color:transparent':''}\" onclick=\"openDirections(${dLat},${dLng},${JSON.stringify(routeDest.name)},'foot')\">${MODE_SVG.walk}<span>Walk</span></button>
        <button class=\"chip\" style=\"${routeMode==='cycling'?'background:#0b57d0;color:#fff;border-color:transparent':''}\" onclick=\"openDirections(${dLat},${dLng},${JSON.stringify(routeDest.name)},'cycling')\">${MODE_SVG.bike}<span>Bike</span></button>
      </div>
      <div>${steps || '<div class=\"muted\">Follow highlighted route on map.</div>'}</div>`;
  } catch(e) {
    panel.innerHTML += `<div class=\"muted\" style=\"color:#d93025\">Routing failed: ${e.message}</div>`;
  }
}
function toggleMeasure(force){
  measureMode = force !== undefined ? force : !measureMode;
  document.getElementById('measureBtn').classList.toggle('active', measureMode);
  document.getElementById('measureBar').classList.toggle('open', measureMode);
  if(!measureMode) clearMeasure();
  else showToast('Tap anywhere on the map to measure distance', 2600);
}
function clearMeasure(){
  measurePts = [];
  if(measureLine){ measureLine.remove(); measureLine=null; }
  measureDots.forEach(d => d.remove()); measureDots = [];
  document.getElementById('measureTxt').textContent = 'Tap map to measure';
}
function addMeasurePoint(ll){
  measurePts.push(ll);
  measureDots.push(L.circleMarker(ll, {radius:5, color:'#202124', fillColor:'#fff', fillOpacity:1, weight:2}).addTo(map));
  if(measureLine) measureLine.remove();
  measureLine = L.polyline(measurePts, {color:'#202124', weight:3, dashArray:'6 6'}).addTo(map);
  let total = 0;
  for(let i=1;i<measurePts.length;i++) total += measurePts[i-1].distanceTo(measurePts[i]);
  document.getElementById('measureTxt').textContent = measurePts.length > 1 ? `Total: ${fmtDist(total)}` : 'Tap next point…';
}
async function geocodeGlobal(query){
  const q = (query || '').trim();
  if(!q) return;
  document.getElementById('searchDrop').style.display = 'none';
  showToast('Searching this area…', 2000);
  const b = map.getBounds().pad(0.5);
  const vb = [Math.max(-180,b.getWest()).toFixed(4), Math.min(85,b.getNorth()).toFixed(4), Math.min(180,b.getEast()).toFixed(4), Math.max(-85,b.getSouth()).toFixed(4)].join(',');
  try {
    let r = await fetch('https://nominatim.openstreetmap.org/search?format=json&limit=5&bounded=1&viewbox=' + encodeURIComponent(vb) + '&q=' + encodeURIComponent(q));
    let rows = await r.json();
    if(!rows.length){
      showToast('No match in this area.', 2600);
      return;
    }
    const best = rows[0];
    const lat = parseFloat(best.lat), lng = parseFloat(best.lon);
    map.flyTo([lat, lng], 16, {duration:1.1});
    showDroppedPin(L.latLng(lat, lng), best.display_name);
  } catch(e){ showToast('Area search failed: ' + e.message, 3000); }
}
async function showDroppedPin(ll, knownName){
  if(droppedPin) droppedPin.remove();
  droppedPin = L.marker(ll).addTo(map);
  const sh = document.getElementById('sheet');
  sh.classList.add('open');
  document.getElementById('sTitle').textContent = knownName ? knownName.split(',')[0] : 'Dropped Pin';
  document.getElementById('sSub').textContent = knownName || `${ll.lat.toFixed(5)}, ${ll.lng.toFixed(5)}`;
  const renderPinBody = (label) => {
    document.getElementById('sBody').innerHTML = `<div class=\"actions\"><button class=\"chip\" style=\"background:#0b57d0;color:#fff;border-color:transparent\" onclick=\"openDirections(${ll.lat},${ll.lng},${JSON.stringify(label)})\">Directions</button><button class=\"chip\" onclick=\"toggleMeasure(true);addMeasurePoint(L.latLng(${ll.lat},${ll.lng}))\">Measure</button><button class=\"chip\" onclick=\"navigator.clipboard&&navigator.clipboard.writeText('${ll.lat.toFixed(6)},${ll.lng.toFixed(6)}');showToast('Coordinates copied')\">Copy Coords</button></div><div class=\"muted\">${ll.lat.toFixed(5)}, ${ll.lng.toFixed(5)}</div>`;
  };
  renderPinBody(knownName || 'Dropped Pin');
  if(!knownName){
    try {
      const r = await fetch(`https://nominatim.openstreetmap.org/reverse?format=json&lat=${ll.lat}&lon=${ll.lng}`);
      const j = await r.json();
      if(j && j.display_name){
        document.getElementById('sTitle').textContent = j.name || j.display_name.split(',')[0];
        document.getElementById('sSub').textContent = j.display_name;
        renderPinBody(j.name || j.display_name.split(',')[0]);
      }
    } catch(_){}
  }
}
map.on('click', e => {
  if(measureMode){ addMeasurePoint(e.latlng); return; }
  if(document.getElementById('layersPop').classList.contains('open')){ toggleLayersPop(false); return; }
  showDroppedPin(e.latlng);
});
function applyUserLocation(pos){
  const lat = pos.coords.latitude, lng = pos.coords.longitude, acc = pos.coords.accuracy || 30;
  userLatLng = L.latLng(lat, lng);
  logMsg(`geolocation -> ${lat.toFixed(5)},${lng.toFixed(5)} (±${Math.round(acc)}m)`);
  const btn = document.getElementById('locBtn');
  if(btn) btn.classList.remove('locating');
  map.flyTo([lat, lng], 17, {duration: 1.25, easeLinearity: 0.25});
  if(userAccRing) userAccRing.remove();
  if(userDot) userDot.remove();
  userAccRing = L.circle([lat, lng], {radius: Math.min(Math.max(acc, 15), 500), color:'#1a73e8', fillColor:'#1a73e8', fillOpacity:0.15, weight:1, interactive:false}).addTo(map);
  userDot = L.marker([lat, lng], {icon: L.divIcon({className:'', html:'<div class=\"loc-pulse\"></div>', iconSize:[18,18], iconAnchor:[9,9]}), interactive:false, zIndexOffset: 1000}).addTo(map);
  showToast(`Located (±${Math.round(acc)} m)`, 2200);
  map.once('moveend', () => queryGlobal(true));
}
function requestBrowserLocation(){
  if(!navigator.geolocation){ showToast('Geolocation is not supported in this browser.', 3500); logMsg('geolocation unsupported'); return; }
  const btn = document.getElementById('locBtn');
  if(btn) btn.classList.add('locating');
  showToast('Requesting location permission…', 3000);
  logMsg('requesting browser geolocation (user gesture)...');
  navigator.geolocation.getCurrentPosition(applyUserLocation, err => {
    if(err.code === 3){
      navigator.geolocation.getCurrentPosition(applyUserLocation, err2 => {
        if(btn) btn.classList.remove('locating');
        showToast('Location error: ' + err2.message, 4000);
        logMsg('geolocation fallback error: ' + err2.message);
      }, {enableHighAccuracy:false, timeout:10000, maximumAge:60000});
      return;
    }
    if(btn) btn.classList.remove('locating');
    const hint = err.code === 1 ? 'Location permission denied — allow Location in browser settings.' : ('Location unavailable: ' + err.message);
    showToast(hint, 4500);
    logMsg('geolocation denied/error: ' + err.message);
  }, {enableHighAccuracy:true, timeout:10000, maximumAge:5000});
}
document.getElementById('locBtn').onclick = requestBrowserLocation;
document.getElementById('layersBtn').onclick = () => toggleLayersPop();
document.getElementById('measureBtn').onclick = () => toggleMeasure();
document.getElementById('q').addEventListener('input', e => {dispatch({type:'search', value:e.target.value}); scheduleGlobal();});
document.getElementById('q').addEventListener('keydown', e => { if(e.key === 'Enter'){ dispatch({type:'search-submit', value:e.target.value}); geocodeGlobal(e.target.value); } });
document.getElementById('q').addEventListener('focus', () => render());
document.getElementById('viewBtn').onclick = () => dispatch({type:'view-mode', value: vm && vm.top_bar && vm.top_bar.view_mode === 'list' ? 'map' : 'list'});
document.getElementById('settingsBtn').onclick = () => dispatch({type:'settings', value:'open'});
function openAccountModal(){
  renderAccountModal();
  document.getElementById('acctModal').classList.add('open');
}
function closeAccountModal(){
  document.getElementById('acctModal').classList.remove('open');
}
function renderAccountModal(){
  const card = document.getElementById('acctCard');
  if(!card || !vm) return;
  const ys = vm.you_sheet || {};
  const w = ys.wallet || {};
  const prof = w.profile || {};
  const bals = w.balances || {};
  const connected = w.mode === 'connected' && w.address;
  const av = prof.avatar || '';
  const avInner = av.startsWith('data:image/')
    ? `<img src=\"${av}\" style=\"width:60px;height:60px;border-radius:50%;object-fit:cover;border:2px solid ${connected?'#188038':'#0b57d0'}\">`
    : av.startsWith('preset:')
      ? `<div style=\"width:60px;height:60px;border-radius:50%;background:#0b57d0;color:#fff;display:grid;place-items:center\">${PRESET_SVG[av.slice(7)] || PRESET_SVG.compass}</div>`
      : `<div style=\"width:60px;height:60px;border-radius:50%;background:${connected?'#188038':'#0b57d0'};color:#fff;display:grid;place-items:center;font-size:22px;font-weight:700\">${escHtml((prof.name||'U')[0].toUpperCase())}</div>`;
  const atlsStr = bals.atls != null ? `${bals.atls} ATLS` : '— ATLS';
  const algoStr = bals.algo != null ? `${Number(bals.algo).toFixed(4)} ALGO` : '— ALGO';
  card.innerHTML = `
    <div class=\"acct-top\">
      <button class=\"close-btn\" style=\"background:transparent\" onclick=\"closeAccountModal()\" aria-label=\"Close\">&times;</button>
      <div class=\"acct-brand\">datom.maps</div>
      <div></div>
    </div>
    <div class=\"acct-card\">
      <div class=\"acct-hero\">
        <div class=\"acct-av-wrap\">
          ${avInner}
          <label class=\"acct-cam\" title=\"Change profile picture\"><svg width=\"13\" height=\"13\" viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M23 19a2 2 0 0 1-2 2H3a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h4l2-3h6l2 3h4a2 2 0 0 1 2 2z\"/><circle cx=\"12\" cy=\"13\" r=\"4\"/></svg><input type=\"file\" accept=\"image/*\" style=\"display:none\" onchange=\"pickWebAvatar(this)\"></label>
        </div>
        <div style=\"min-width:0;flex:1\">
          <div style=\"font:700 16px inherit\">${escHtml(prof.name || 'Datom Explorer')}</div>
          <div class=\"muted\" style=\"overflow:hidden;text-overflow:ellipsis;white-space:nowrap\">${connected ? w.address.slice(0,8)+'...'+w.address.slice(-6) : 'Guest account'}</div>
          <div style=\"margin-top:4px;font:600 12.5px inherit;color:#0b57d0\">${atlsStr} · ${algoStr}</div>
        </div>
      </div>
      <div class=\"actions\" style=\"margin-top:12px\">
        ${connected
          ? `<button class=\"chip\" style=\"border-radius:10px;border-color:#747775;color:#1f1f1f\" onclick=\"refreshAtls('${w.address}')\">Refresh ATLS</button><button class=\"chip\" style=\"border-radius:10px;color:#d93025\" onclick=\"disconnectPeraWallet()\">Sign out</button>`
          : `<button class=\"chip\" style=\"border-radius:10px;background:#ffee55;color:#111;border-color:#e5d22b\" onclick=\"connectPeraWallet()\">Connect Pera Wallet</button><button class=\"chip\" style=\"border-radius:10px;border-color:#747775;color:#1f1f1f\" onclick=\"connectAlgoPrompt()\">Enter Address</button>`}
      </div>
    </div>
    <div class=\"acct-menu\">
      <button class=\"acct-item\" onclick=\"closeAccountModal();dispatch({type:'tab',value:'you'})\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><circle cx=\"12\" cy=\"8\" r=\"4\"/><path d=\"M4 20a8 8 0 0 1 16 0\"/></svg><span>Your profile &amp; saved places</span></button>
      <button class=\"acct-item\" onclick=\"editNamePrompt()\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><path d=\"M12 20h9M16.5 3.5a2.12 2.12 0 0 1 3 3L7 19l-4 1 1-4L16.5 3.5z\"/></svg><span>Edit display name</span></button>
      <button class=\"acct-item\" onclick=\"closeAccountModal();dispatch({type:'export-user-data'})\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><path d=\"M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4M7 10l5 5 5-5M12 15V3\"/></svg><span>Your data in datom.maps (d5)</span></button>
      <button class=\"acct-item\" onclick=\"navigator.clipboard&&navigator.clipboard.writeText(TREASURY_ADDRESS);showToast('ATLS Treasury address copied')\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><rect x=\"2\" y=\"5\" width=\"20\" height=\"14\" rx=\"2\"/><path d=\"M16 12h4\"/></svg><span>ATLS Treasury &amp; Rewards (${TREASURY_ADDRESS.slice(0,6)}...${TREASURY_ADDRESS.slice(-4)})</span></button>
      <button class=\"acct-item\" onclick=\"closeAccountModal();dispatch({type:'settings',value:'open'})\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><circle cx=\"12\" cy=\"12\" r=\"3\"/><path d=\"M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 0 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 0 1-4 0v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 0 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 0 1 0-4h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 0 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 0 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 0 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9c.26.6.85 1 1.51 1H21a2 2 0 0 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z\"/></svg><span>Settings</span></button>
      <button class=\"acct-item\" onclick=\"closeAccountModal();openAttributions()\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><path d=\"M12 16v-4M12 8h.01\"/></svg><span>Help &amp; attributions</span></button>
    </div>
    <div class=\"acct-foot\"><a href=\"#\" onclick=\"event.preventDefault();closeAccountModal();openAttributions()\" style=\"color:inherit;text-decoration:none\">Privacy · Terms · &copy; datom.maps</a></div>`;
}
document.getElementById('profileBtn').onclick = openAccountModal;
document.getElementById('sClose').onclick = () => { document.getElementById('sheet').classList.remove('expanded'); dispatch(vm && vm.settings_sheet && vm.settings_sheet.visible ? {type:'settings', value:'close'} : (vm && vm.bottom_bar && vm.bottom_bar.active_tab !== 'explore' ? {type:'tab', value:'explore'} : {type:'dismiss-place'})); };
document.getElementById('sExpand').onclick = () => document.getElementById('sheet').classList.toggle('expanded');
document.getElementById('sheetHandle').onclick = () => document.getElementById('sheet').classList.toggle('expanded');
document.addEventListener('keydown', e => {
  if(e.key === 'Escape'){
    if(document.getElementById('acctModal').classList.contains('open')){ closeAccountModal(); return; }
    const lb = document.getElementById('lightbox');
    if(lb.classList.contains('open')){ lb.classList.remove('open'); return; }
    if(document.getElementById('dirPanel').classList.contains('open')){ clearRoute(); return; }
    if(document.getElementById('layersPop').classList.contains('open')){ toggleLayersPop(false); return; }
    if(document.getElementById('sheet').classList.contains('open')) document.getElementById('sClose').click();
  }
});
document.querySelectorAll('.nav button').forEach(b => b.onclick = () => dispatch({type:'tab', value:b.dataset.tab}));
boot().then(() => { scheduleGlobal(); reconnectPeraIfPresent(); });
</script>
</body>
</html>")

(def sol-base "https://68.183.229.229:8791")

(defn- proxy-sol [method path-and-query body]
  (try
    (let [url (str sol-base path-and-query)
          args (if (= method :post)
                 (let [bs (if (string? body) body (String. ^bytes (or body (byte-array 0)) "UTF-8"))]
                   ["curl" "-sS" "-m" "20" "-X" "POST" "-H" "Content-Type: application/json" "-d" bs url])
                 ["curl" "-sS" "-m" "15" url])
          {:keys [exit out err]} (apply sh/sh args)]
      (if (zero? exit)
        {:status 200
         :headers {"Content-Type" "application/json; charset=utf-8"}
         :body (if (clojure.string/blank? out) "{}" out)}
        {:status 502
         :headers {"Content-Type" "application/json; charset=utf-8"}
         :body (str "{\"error\":" (pr-str (or err "upstream error")) "}")}))
    (catch Exception e
      {:status 502
       :headers {"Content-Type" "application/json; charset=utf-8"}
       :body (str "{\"error\":" (pr-str (.getMessage e)) "}")})))

(defn handler [{:keys [method target body]}]
  (let [path (first (.split (or target "/") "\\?"))]
    (cond
      (= path "/health")
      {:status 200
       :headers {"Content-Type" "text/plain"}
       :body "ok"}

      (and (= method :get) (= path "/api/datoms/query"))
      (proxy-sol :get (clojure.string/replace-first (or target "/api/datoms/query") #"^/api" "") nil)

      (and (= method :post) (= path "/api/contribute/radius"))
      (proxy-sol :post "/contribute/radius" body)

      (and (= method :get) (clojure.string/starts-with? path "/api/contribute/status/"))
      (proxy-sol :get (clojure.string/replace-first (or target path) #"^/api" "") nil)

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
