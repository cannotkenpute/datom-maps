// Embed as a classic script after the app's Leaflet map is initialized.
;(() => {
  'use strict';
  if (typeof map === 'undefined' || typeof L === 'undefined') return;

  // --- Fully customizable place info card + location/community dots ---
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
      .info-card{padding:14px 16px 12px;color:#202124;font-size:13px;min-width:290px;max-width:340px}
      .info-card h3{margin:0 0 2px;font-size:16px;font-weight:600;line-height:1.25;padding-right:6px}
      .info-card-cat{color:#5f6368;font-size:12px;margin-bottom:8px}
      .info-card-status{display:inline-block;font-size:11px;font-weight:700;border-radius:999px;padding:2px 9px;margin-left:8px;vertical-align:2px}
      .info-card-status.open{background:#e6f4ea;color:#137333}
      .info-card-status.closed{background:#fce8e6;color:#c5221f}
      .info-card-photos{display:flex;gap:6px;overflow-x:auto;margin:0 0 10px;scrollbar-width:none}
      .info-card-photos::-webkit-scrollbar{display:none}
      .info-card-photos img{width:72px;height:72px;border-radius:8px;object-fit:cover;flex:none;background:#eef1f4;cursor:pointer;border:1px solid #eee}
      .info-card-desc{margin:0 0 10px;color:#3c4043;line-height:1.45;white-space:pre-wrap}
      .info-card-fields{display:grid;gap:6px;margin-bottom:10px}
      .info-card-row{display:flex;align-items:flex-start;gap:8px}
      .info-card-row svg{width:14px;height:14px;color:#5f6368;flex:none;margin-top:2px}
      .info-card-row .lbl{color:#5f6368;flex:none;min-width:56px}
      .info-card-row .val{text-align:right;flex:1;word-break:break-word;color:#202124}
      .info-card-row a{color:#1769d2;text-decoration:none}
      .info-card-row a:hover{text-decoration:underline}
      .info-card-meta{display:flex;justify-content:space-between;gap:8px;border-top:1px solid #eee;padding-top:8px;color:#9aa0a6;font-size:10.5px;margin-bottom:8px}
      .info-card-actions{display:flex;gap:6px}
      .info-card-btn{flex:1;padding:8px;border:1px solid #dadce0;border-radius:8px;background:#fff;color:#1769d2;font-weight:600;cursor:pointer;font-size:12.5px}
      .info-card-btn:hover{background:#f1f6fd}
      .info-card-btn.directions{color:#3c4043}
      .info-card-btn.directions:hover{background:#f4f7fa}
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
  document.addEventListener('pointerdown', e => {
    if (!loc || !loc.contains(e.target)) cancelCenter();
  }, true);

  function center() {
    if (!centerNext || !fix) return;
    centerNext = false;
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
  if (centerNext) start(false);

  // "You are here" dot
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
      id: 'user-location', name: 'You are here', category: 'your current location',
      lat: fix[0], lon: fix[1], source: 'gps', editable: false,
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
  function esc(s) { return String(s == null ? '' : s); }

  // --- Full info card ---
  const communityLayer = L.layerGroup().addTo(map);
  let requestId = 0;
  const communityPopup = L.popup({closeButton: true, autoPanPadding: [30, 110], maxWidth: 360, className: 'place-card-popup'});

  const STATUS_STYLE = { open:'open', closed:'closed', opening_soon:'open', closing_soon:'open' };
  function openIcon(name, path) {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.innerHTML = path;
    return svg;
  }
  const ICONS = {
    address: '<path d="M12 21s-7-5.1-7-11a7 7 0 0 1 14 0c0 5.9-7 11-7 11z"/><circle cx="12" cy="10" r="2.5"/>',
    phone: '<path d="M22 16.9v3a2 2 0 0 1-2.2 2 19.8 19.8 0 0 1-8.6-3.1 19.5 19.5 0 0 1-6-6A19.8 19.8 0 0 1 2.1 4.2 2 2 0 0 1 4.1 2h3a2 2 0 0 1 2 1.7c.1 1 .4 2 .7 2.9a2 2 0 0 1-.5 2.1L8.1 10a16 16 0 0 0 6 6l1.3-1.3a2 2 0 0 1 2.1-.5c.9.3 1.9.5 2.9.7a2 2 0 0 1 1.6 2z"/>',
    website: '<circle cx="12" cy="12" r="10"/><path d="M2 12h20M12 2a15 15 0 0 1 0 20 15 15 0 0 1 0-20z"/>',
    hours: '<circle cx="12" cy="12" r="10"/><path d="M12 6v6l4 2"/>'
  };
  function infoRow(icon, label, value, href) {
    const row = element('div'); row.className = 'info-card-row';
    row.append(openIcon('ico', ICONS[icon] || ''));
    const l = element('span', label); l.className = 'lbl'; row.append(l);
    let v;
    if (href) { v = element('a', esc(value)); v.href = href; v.target = '_blank'; v.rel = 'noopener'; }
    else { v = element('span', esc(value)); }
    v.className = 'val'; row.append(v);
    return row;
  }

  function showInfoCard(place) {
    const node = element('div'); node.className = 'info-card';
    const name = element('h3', place.name || 'Unnamed place');
    if (place.status) {
      const st = element('span', place.status.replace(/_/g, ' '));
      st.className = 'info-card-status ' + (STATUS_STYLE[place.status] || 'closed');
      name.append(st);
    }
    const cat = element('div', place.category_group || place.category || place.cat || '');
    cat.className = 'info-card-cat';
    node.append(name, cat);

    const photos = Array.isArray(place.photo_urls) && place.photo_urls.length ? place.photo_urls : [];
    if (photos.length) {
      const strip = element('div'); strip.className = 'info-card-photos';
      photos.forEach(src => {
        const img = document.createElement('img');
        img.src = src; img.loading = 'lazy'; img.alt = place.name || '';
        img.onclick = () => { if (typeof openLightbox === 'function') openLightbox(src); };
        strip.append(img);
      });
      node.append(strip);
    }
    if (place.description) {
      const d = element('p', place.description); d.className = 'info-card-desc'; node.append(d);
    }

    const fields = element('div'); fields.className = 'info-card-fields';
    if (place.address) fields.append(infoRow('address', 'Address', place.address));
    if (place.phone) fields.append(infoRow('phone', 'Phone', place.phone, 'tel:' + place.phone.replace(/[^\d+]/g, '')));
    if (place.website) fields.append(infoRow('website', 'Website', place.website.replace(/^https?:\/\//,''), /^https?:\/\//i.test(place.website) ? place.website : 'https://' + place.website));
    if (place.opening_hours) fields.append(infoRow('hours', 'Hours', place.opening_hours));
    // extra fields for the gps location card
    (place.fields || []).forEach(f => {
      const row = element('div'); row.className = 'info-card-row';
      row.append(element('span', f[0] + ' ')); const v = element('span', String(f[1])); v.className = 'val'; row.append(v);
      fields.append(row);
    });
    if (fields.children.length) node.append(fields);

    const meta = element('div'); meta.className = 'info-card-meta';
    meta.append(element('span', ('source/' + esc(place.source || '—')).slice(0, 26)));
    if (place.id && place.id !== 'user-location') meta.append(element('span', place.id.slice(-18)));
    node.append(meta);

    const actions = element('div'); actions.className = 'info-card-actions';
    if (place.id && place.id !== 'user-location') {
      const dir = element('button', 'Directions'); dir.className = 'info-card-btn directions';
      dir.onclick = () => { map.closePopup(); if (typeof openDirections === 'function') openDirections(Number(place.lat), Number(place.lon), place.name); };
      actions.append(dir);
    }
    if (place.editable !== false && place.id && place.id !== 'user-location') {
      const edit = element('button', 'Customize'); edit.className = 'info-card-btn';
      edit.onclick = () => { map.closePopup(); openEditorWith(place); };
      actions.append(edit);
    }
    if (actions.children.length) node.append(actions);

    communityPopup.setLatLng([place.lat, place.lon]).setContent(node).openOn(map);
  }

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

  // --- Editor (manual or Overture autofill, incl. rich fields) ---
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

  function openEditorWith(existing) {
    openEditor(Number(existing.lat), Number(existing.lon), existing);
  }

  function openEditor(lat, lon, existing) {
    const dialog = editor = element('dialog');
    dialog.setAttribute('aria-label', 'Add or edit a place');
    dialog.style.cssText = 'width:min(28rem,92vw);max-height:88vh;overflow:auto;box-sizing:border-box;border:1px solid #ccc;border-radius:14px;padding:1.25rem;color:#202124;background:white';
    const form = element('form');
    form.style.cssText = 'display:grid;gap:.7rem';
    function field(title, tag, val) {
      const label = element('label', title);
      const control = element(tag);
      if (tag === 'textarea') control.style.cssText = 'display:block;width:100%;box-sizing:border-box;font:inherit;padding:.45rem;margin-top:.2rem;min-height:54px;resize:vertical';
      else control.style.cssText = 'display:block;width:100%;box-sizing:border-box;font:inherit;padding:.45rem;margin-top:.2rem';
      if (val !== undefined) control.value = val;
      label.append(control);
      form.append(label);
      return control;
    }
    form.append(element('h2', existing ? 'Customize place' : 'Add a place'),
      element('p', 'Pick a nearby Overture place to autofill, or type your own. Saving publishes and stores the datoms.'));
    const select = field('Nearby Overture places', 'select');
    select.append(element('option', 'Manual entry'));
    const name = field('Name', 'input', existing && existing.name);
    const category = field('Category', 'input', existing ? (existing.category || '') : '');
    const categoryGroup = field('Category group', 'input', existing && (existing.category_group || ''));
    const address = field('Address', 'input', existing && existing.address);
    const phone = field('Phone', 'input', existing && existing.phone);
    const website = field('Website', 'input', existing && existing.website);
    const hours = field('Opening hours', 'input', existing && existing.opening_hours);
    const description = field('Description', 'textarea', existing && existing.description);
    const photos = field('Photo URLs (one per line, max 6)', 'textarea', existing && Array.isArray(existing.photo_urls) ? existing.photo_urls.join('\n') : '');
    name.required = category.required = true;
    const point = element('small');
    const status = element('span', existing ? 'Editing an existing place.' : 'Looking for nearby places…');
    status.setAttribute('role', 'status');
    const save = element('button', 'Save place'), cancel = element('button', 'Cancel');
    save.type = 'submit'; cancel.type = 'button';
    form.append(point, status, save, cancel);
    dialog.append(form);
    document.body.append(dialog);
    let picked = null, places = [], manual = {name:'', category:'', category_group:'', address:'', phone:'', website:'', opening_hours:'', description:'', photo_urls:[]}, sending = false;
    const controller = new AbortController();
    const coords = () => picked ? [picked.lat, picked.lon] : [lat, lon];
    const updatePoint = () => { point.textContent = 'Place location: ' + coords().map(n => n.toFixed(5)).join(', '); };
    updatePoint();
    const captureManual = () => { manual = {name:name.value, category:category.value, category_group:categoryGroup.value, address:address.value, phone:phone.value, website:website.value, opening_hours:hours.value, description:description.value, photo_urls:photos.value.split('\n')}; };
    const fillFrom = p => {
      name.value = p.name || '';
      category.value = p.category || '';
      categoryGroup.value = p.category_group || '';
      address.value = p.address || '';
      phone.value = p.phone || '';
      website.value = p.website || '';
      hours.value = p.opening_hours || '';
      if (!description.value) description.value = p.description || '';
    };
    select.onchange = () => {
      if (!picked) captureManual();
      picked = places[select.selectedIndex - 1] || null;
      if (picked) fillFrom(picked); else { name.value = manual.name; category.value = manual.category; categoryGroup.value = manual.category_group; address.value = manual.address; phone.value = manual.phone; website.value = manual.website; hours.value = manual.opening_hours; description.value = manual.description; photos.value = manual.photo_urls.join('\n'); }
      updatePoint();
    };
    cancel.onclick = () => dialog.close();
    dialog.addEventListener('cancel', event => { if (sending) event.preventDefault(); });
    dialog.addEventListener('close', () => { controller.abort(); editor = null; dialog.remove(); });
    dialog.showModal();
    if (existing) { fillFrom(existing); }
    name.focus();
    (async () => {
      try {
        const r = await fetch('/api/places/suggestions?' + new URLSearchParams({lat, lon}), {signal: controller.signal});
        if (!r.ok) throw Error();
        const data = await r.json();
        if (controller.signal.aborted || sending) return;
        places = data.places.filter(p => p && typeof p.name === 'string' && p.name.trim() && typeof p.id === 'string' && p.id && validPoint(p.lat, p.lon));
        for (const p of places) select.append(element('option', p.name + (p.category ? ' · ' + p.category : '')));
        status.textContent = places.length ? (existing ? 'Nearby places available to merge fields.' : 'Nearby places available.') : 'No nearby suggestions. Enter the place manually.';
      } catch (_) {
        if (!controller.signal.aborted && !sending) status.textContent = 'Suggestions unavailable. You can still enter a place.';
      }
    })();
    form.onsubmit = async event => {
      event.preventDefault();
      if (sending) return;
      const [plat, plon] = coords();
      const payload = {
        name: name.value.trim(), category: category.value.trim(), lat: plat, lon: plon,
        category_group: categoryGroup.value.trim() || undefined,
        address: address.value.trim() || undefined,
        phone: phone.value.trim() || undefined,
        website: website.value.trim() || undefined,
        opening_hours: hours.value.trim() || undefined,
        description: description.value.trim() || undefined
      };
      const photoList = photos.value.split('\n').map(s => s.trim()).filter(Boolean).slice(0, 6);
      if (photoList.length) payload.photo_urls = photoList;
      if (!payload.name || !payload.category) { status.textContent = 'Enter a name and category.'; return; }
      if (picked) payload.overture_id = picked.id;
      sending = true;
      const controls = Array.from(form.querySelectorAll('input,select,textarea,button'));
      controls.forEach(c => c.disabled = true);
      status.textContent = 'Saving…';
      try {
        const r = await fetch('/api/places', {method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(payload)});
        if (!r.ok) throw Error();
      } catch (_) {
        sending = false;
        controls.forEach(c => c.disabled = false);
        status.textContent = 'Could not confirm the save. Your entries are still here.';
        return;
      }
      dialog.close();
      showToast('Place saved.');
      refreshCommunity();
    };
  }
})();
