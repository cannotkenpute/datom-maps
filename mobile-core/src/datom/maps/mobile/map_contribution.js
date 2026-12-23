// Embed as a classic script after the app's Leaflet map is initialized.
;(() => {
  'use strict';
  if (typeof map === 'undefined' || typeof L === 'undefined') return;

  // --- Customizable info card + location/community dots: style once ---
  if (!document.getElementById('dmap-contribution-css')) {
    const css = document.createElement('style');
    css.id = 'dmap-contribution-css';
    css.textContent = `
      .loc-dot-wrap{position:relative;width:22px;height:22px;pointer-events:none}
      .loc-dot-core{position:absolute;left:6px;top:6px;width:10px;height:10px;border-radius:50%;background:#1769d2;box-shadow:0 0 0 2px #fff,0 1px 3px rgba(0,0,0,.4)}
      .loc-dot-ring{position:absolute;left:0;top:0;width:22px;height:22px;border-radius:50%;background:rgba(23,105,210,.25);animation:dmap-loc-pulse 2s ease-out infinite}
      @keyframes dmap-loc-pulse{0%{transform:scale(.4);opacity:.9}70%{transform:scale(1.6);opacity:0}100%{transform:scale(1.6);opacity:0}}
      .community-dot-wrap{width:16px;height:16px}
      .community-dot{position:absolute;left:3px;top:3px;width:10px;height:10px;border-radius:50%;background:#16a34a;box-shadow:0 0 0 2px #fff,0 1px 3px rgba(0,0,0,.35)}
      .place-card-popup .leaflet-popup-content-wrapper{border-radius:14px;box-shadow:0 8px 26px rgba(0,0,0,.18);overflow:hidden;padding:0}
      .place-card-popup .leaflet-popup-content{margin:0;width:auto !important}
      .info-card{padding:14px 16px 12px;color:#202124;font-size:13px;min-width:240px}
      .info-card h3{margin:0 0 2px;font-size:15px;font-weight:600}
      .info-card-cat{color:#5f6368;font-size:12px;margin-bottom:8px}
      .info-card-fields{display:grid;gap:4px;margin-bottom:10px}
      .info-card-row{display:flex;justify-content:space-between;gap:10px;border-top:1px solid #eee;padding-top:4px}
      .info-card-row span{color:#5f6368}
      .info-card-row strong{font-weight:500;text-align:right;word-break:break-all}
      .info-card-btn{width:100%;padding:8px;border:1px solid #dadce0;border-radius:8px;background:#fff;color:#1769d2;font-weight:600;cursor:pointer}
      .info-card-btn:hover{background:#f1f6fd}
    `;
    document.head.append(css);
  }

  const loc = document.getElementById('locBtn');
  const geo = navigator.geolocation;
  let marker, fix, watch = null, generation = 0;
  let centerNext = !/^\/curated\/?$/.test(location.pathname);
  const cancelCenter = () => { centerNext = false; };
  const canvas = map.getContainer();
  map.on('dragstart boxzoomstart', cancelCenter);
  for (const event of ['pointerdown', 'wheel', 'keydown']) {
    canvas.addEventListener(event, cancelCenter, {capture: true, passive: true});
  }
  // Also respect navigation from the search panel or a place card before a fix.
  document.addEventListener('pointerdown', e => {
    if (!loc || !loc.contains(e.target)) cancelCenter();
  }, true);

  function center() {
    if (!centerNext || !fix) return;
    centerNext = false;
    // The existing map fetches tiles and a viewport bbox after navigation.
    // Center on a nearby grid point, not the precise device coordinates.
    map.setView(fix.map(n => Math.round(n * 1000) / 1000), 16, {animate: false});
  }
  function stop() {
    ++generation;
    if (watch !== null) geo.clearWatch(watch);
    if (marker) marker.remove();
    if (locDot) { locDot.remove(); locDot = null; }
    marker = fix = null;
    watch = null;
    if (loc) loc.classList.remove('locating');
  }
  function start(explicit) {
    if (explicit) centerNext = true;
    if (!geo) {
      if (explicit) showToast('Location is unavailable in this browser.');
      return;
    }
    if (watch !== null) { center(); return; }
    const token = ++generation;
    if (loc) loc.classList.add('locating');
    try {
      watch = geo.watchPosition(({coords}) => {
        if (token !== generation) return;
        const {latitude: lat, longitude: lon} = coords;
        if (!validPoint(lat, lon)) return;
        fix = [lat, lon];
        updateLocDot();
        if (loc) loc.classList.remove('locating');
        center();
      }, error => {
        if (token !== generation) return;
        if (loc) loc.classList.remove('locating');
        if (error.code === 1) stop();
        if (explicit || error.code === 1) showToast(error.code === 1
          ? 'Location permission is off. You can still explore the map.' : 'Waiting for a location fix.');
      }, {enableHighAccuracy: false, maximumAge: 30000, timeout: 15000});
    } catch (_) {
      stop();
      if (explicit) showToast('Location is unavailable in this browser.');
    }
  }
  if (loc) loc.onclick = () => start(true);
  // The browser enforces consent. Never persist fixes or pass them to application APIs.
  if (centerNext) start(false);
  // Customizable "you are here" dot: a distinct pulsing marker with a small card.
  let locDot = null;
  function updateLocDot() {
  if (!fix) { if (locDot) { locDot.remove(); locDot = null; } return; }
  const icon = L.divIcon({
    className: 'loc-dot-wrap',
    html: '<span class="loc-dot-ring"></span><span class="loc-dot-core"></span>',
    iconSize: [22, 22], iconAnchor: [11, 11]
  });
  if (locDot) locDot.setLatLng(fix).setIcon(icon);
  else locDot = L.marker(fix, {icon, zIndexOffset: 9999, interactive: true}).addTo(map);
  locDot.off('click').on('click', () => showInfoCard(locationCard()));
  }
  function locationCard() {
  return {
    id: 'user-location', name: 'You are here',
    category: 'your current location',
    lat: fix[0], lon: fix[1],
    source: 'gps', editable: false,
    fields: [['Latitude', fix[0].toFixed(6)], ['Longitude', fix[1].toFixed(6)]]
  };
  }
  window.addEventListener('pagehide', stop);
  window.addEventListener('pageshow', e => { if (e.persisted && !/^\/curated\/?$/.test(location.pathname)) start(false); });

  function validPoint(lat, lon) {
    return Number.isFinite(lat) && Math.abs(lat) <= 90 && Number.isFinite(lon) && Math.abs(lon) <= 180;
  }
  function element(tag, text) {
    const node = document.createElement(tag);
    if (text !== undefined) node.textContent = text;
    return node;
  }
  const communityLayer = L.layerGroup().addTo(map);
  let requestId = 0;
  const communityPopup = L.popup({closeButton: true, autoPanPadding: [30, 110], maxWidth: 320, className: 'place-card-popup'});
  const showInfoCard = (place) => {
    const node = document.createElement('div');
    node.className = 'info-card';
    const name = element('h3', place.name || 'Unnamed place');
    const cat = element('div', place.category || place.cat || '');
    cat.className = 'info-card-cat';
    const fields = element('div');
    fields.className = 'info-card-fields';
    (place.fields || []).concat([
      ['Source', place.source || '—'], ['ID', place.id || '']
    ]).filter(f => f[1] !== undefined && f[1] !== '' && !(place.source === 'gps' && f[0] === 'ID'))
      .forEach(f => { const row = element('div'); row.className = 'info-card-row';
        row.append(element('span', f[0]), element('strong', String(f[1]))); fields.append(row); });
    node.append(name, cat, fields);
    if (place.editable !== false && place.id && place.id !== 'user-location') {
      const edit = element('button', 'Customize');
      edit.className = 'info-card-btn';
      edit.onclick = () => { map.closePopup(); openEditor(Number(place.lat), Number(place.lon)); };
      node.append(edit);
    }
    communityPopup.setLatLng([place.lat, place.lon]).setContent(node).openOn(map);
  };

  async function refreshCommunity() {
    const id = ++requestId, b = map.getBounds();
    const q = new URLSearchParams({south:b.getSouth(),west:b.getWest(),north:b.getNorth(),east:b.getEast()});
    try {
      const r = await fetch('/api/places/community?' + q);
      if (!r.ok) return;
      const data = await r.json();
      if (id !== requestId) return;
      communityLayer.clearLayers();
      for (const p of data.places) {
        if (!validPoint(p.lat,p.lon)) continue;
        const icon = L.divIcon({className: 'community-dot-wrap', html: '<span class="community-dot"></span>', iconSize: [16,16], iconAnchor: [8,8]});
        L.marker([p.lat,p.lon], {icon, zIndexOffset: 500})
          .on('click', e => { L.DomEvent.stopPropagation(e); showInfoCard(p); })
          .addTo(communityLayer);
      }
    } catch (_) { /* Keep the last usable set of pins. */ }
  }
  map.on('moveend', refreshCommunity);
  refreshCommunity();
  let editor;
  map.on('contextmenu', e => {
    if (!e.latlng || editor) return;
    if (e.originalEvent) e.originalEvent.preventDefault();
    cancelCenter();
    const {lat, lng} = e.latlng;
    const lon = lng >= -180 && lng <= 180 ? lng : ((lng + 180) % 360 + 360) % 360 - 180;
    if (!validPoint(lat, lon)) return;
    openEditor(lat, lon);
  });

  function openEditor(lat, lon) {
    const dialog = editor = element('dialog');
    dialog.setAttribute('aria-label', 'Add a place');
    dialog.style.cssText = 'width:min(24rem,90vw);max-height:85vh;overflow:auto;box-sizing:border-box;border:1px solid #ccc;border-radius:14px;padding:1.25rem;color:#202124;background:white';
    const form = element('form');
    form.style.cssText = 'display:grid;gap:.75rem';
    function field(title, tag) {
      const label = element('label', title);
      const control = element(tag);
      control.style.cssText = 'display:block;width:100%;box-sizing:border-box;font:inherit;padding:.45rem;margin-top:.2rem';
      label.append(control);
      form.append(label);
      return control;
    }
    form.append(element('h2', 'Add a place'), element('p', 'Choose a nearby Overture place or enter your own. Saving publishes the place shown below.'));
    const select = field('Nearby Overture places', 'select');
    select.append(element('option', 'Manual entry at selected point'));
    const name = field('Name', 'input'), category = field('Category', 'input');
    name.required = category.required = true;
    const point = element('small');
    const status = element('span', 'Looking for nearby places…');
    status.setAttribute('role', 'status');
    const save = element('button', 'Save place'), cancel = element('button', 'Cancel');
    save.type = 'submit'; cancel.type = 'button';
    form.append(point, status, save, cancel);
    dialog.append(form);
    document.body.append(dialog);
    let picked = null, places = [], manual = ['', ''], sending = false;
    const controller = new AbortController();
    const coords = () => picked ? [picked.lat, picked.lon] : [lat, lon];
    const updatePoint = () => { point.textContent = 'Place location: ' + coords().map(n => n.toFixed(5)).join(', '); };
    updatePoint();
    select.onchange = () => {
      if (!picked) manual = [name.value, category.value];
      picked = places[select.selectedIndex - 1] || null;
      [name.value, category.value] = picked ? [picked.name, picked.category || ''] : manual;
      updatePoint();
    };
    cancel.onclick = () => dialog.close();
    dialog.addEventListener('cancel', event => { if (sending) event.preventDefault(); });
    dialog.addEventListener('close', () => { controller.abort(); editor = null; dialog.remove(); });
    dialog.showModal();
    name.focus();
    (async () => {
      try {
        const r = await fetch('/api/places/suggestions?' + new URLSearchParams({lat, lon}), {signal: controller.signal});
        if (!r.ok) throw Error();
        const data = await r.json();
        if (controller.signal.aborted || sending) return;
        places = data.places.filter(p => p && typeof p.name === 'string' && p.name.trim() && typeof p.id === 'string' && p.id && validPoint(p.lat, p.lon));
        for (const p of places) select.append(element('option', p.name + (p.category ? ' · ' + p.category : '')));
        status.textContent = places.length ? 'Nearby places available.' : 'No nearby suggestions. Enter the place manually.';
      } catch (_) {
        if (!controller.signal.aborted && !sending) status.textContent = 'Suggestions unavailable. You can still enter a place.';
      }
    })();
    form.onsubmit = async event => {
      event.preventDefault();
      if (sending) return;
      const [lat, lon] = coords();
      const payload = {name: name.value.trim(), category: category.value.trim(), lat, lon};
      if (!payload.name || !payload.category) { status.textContent = 'Enter a name and category.'; return; }
      if (picked) payload.overture_id = picked.id;
      sending = true;
      const controls = [select, name, category, save, cancel];
      controls.forEach(c => { c.disabled = true; });
      status.textContent = 'Saving…';
      try {
        const r = await fetch('/api/places', {method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(payload)});
        if (!r.ok) throw Error();
      } catch (_) {
        sending = false;
        controls.forEach(c => { c.disabled = false; });
        status.textContent = 'Could not confirm the save. Your entries are still here.';
        return;
      }
      dialog.close();
      showToast('Place saved.');
      refreshCommunity();
    };
  }
})();
