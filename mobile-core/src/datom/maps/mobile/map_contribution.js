// Embed as a classic script after the app's Leaflet map is initialized.
;(() => {
  'use strict';
  if (typeof map === 'undefined' || typeof L === 'undefined') return;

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
        if (marker) marker.setLatLng(fix);
        else marker = L.circleMarker(fix, {radius: 8, color: '#fff', weight: 3,
          fillColor: '#1769d2', fillOpacity: 1, interactive: false}).addTo(map);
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
        if (validPoint(p.lat,p.lon)) L.marker([p.lat,p.lon]).bindPopup(element('span', p.name + ' · ' + p.category)).addTo(communityLayer);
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
