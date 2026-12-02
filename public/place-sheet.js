/* Google-Maps-style mobile bottom sheet for a selected place. */
(function () {
  'use strict';
  const endpoint = '/api/place-contributions';
  const STAR = '★', EMPTY = '☆';
  const COLORS = ['#1a73e8', '#188038', '#d93025', '#f9ab00', '#8e24aa', '#00acc1'];

  function el(tag, cls, text) {
    const n = document.createElement(tag);
    if (cls) n.className = cls;
    if (text != null) n.textContent = text;
    return n;
  }
  function esc(s) {
    return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
      return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c];
    });
  }
  function stars(n) {
    const w = Math.max(0, Math.min(5, Math.round(Number(n) || 0)));
    return STAR.repeat(w) + EMPTY.repeat(5 - w);
  }
  function relative(created) {
    const t = Number(created);
    if (!Number.isFinite(t) || t <= 0) return '';
    const s = Math.max(0, Math.floor(Date.now() / 1000 - t));
    if (s < 60) return 'just now';
    const m = Math.floor(s / 60); if (m < 60) return m + ' min ago';
    const h = Math.floor(m / 60); if (h < 24) return h + ' hr ago';
    const d = Math.floor(h / 24); if (d < 7) return d + ' day' + (d === 1 ? '' : 's') + ' ago';
    const w = Math.floor(d / 7); if (w < 5) return w + ' wk ago';
    const mo = Math.floor(d / 30); if (mo < 12) return mo + ' mo ago';
    return Math.floor(d / 365) + ' yr ago';
  }
  function color(id) {
    let h = 0; for (let i = 0; i < id.length; i++) h = (h * 31 + id.charCodeAt(i)) >>> 0;
    return COLORS[h % COLORS.length];
  }
  function imageSource(v) {
    if (typeof v !== 'string') return null;
    if (/^data:image\/(?:jpeg|png|webp);base64,[A-Za-z0-9+/=]+$/i.test(v)) return v;
    try { const u = new URL(v, location.href); return u.origin === location.origin && /^https?:$/.test(u.protocol) && !u.username && !u.password ? u.href : null; }
    catch (_) { return null; }
  }

  let sheet = null, generation = 0;

  function build() {
    sheet = el('div', 'place-sheet');
    sheet.setAttribute('role', 'dialog');
    sheet.setAttribute('aria-label', 'Place details');
    sheet.hidden = true;
    sheet.innerHTML = '<div class="ps-scrim"></div><div class="ps-panel"><div class="ps-handle"></div><button type="button" class="ps-close" aria-label="Close">&#10005;</button><div class="ps-scroll"></div></div>';
    document.body.appendChild(sheet);
    sheet.querySelector('.ps-scrim').addEventListener('click', hide);
    sheet.querySelector('.ps-close').addEventListener('click', hide);
  }

  function render(place) {
    const gen = ++generation;
    const scroll = sheet.querySelector('.ps-scroll');
    scroll.replaceChildren();

    const name = el('h2', 'ps-name', place.name || 'Location');
    scroll.appendChild(name);

    const sub = el('div', 'ps-sub');
    const cat = (place.category_group || place.category || '').replace(/^[a-z]+:/, '').replace(/_/g, ' ');
    const bits = [cat, place.address].filter(Boolean);
    if (bits.length) sub.textContent = bits.join(' · ');
    if (place.status === 'open') sub.appendChild(el('span', 'ps-open', 'Open'));
    scroll.appendChild(sub);

    // Rating summary
    const ratingBox = el('div', 'ps-rating');
    ratingBox.appendChild(el('span', 'ps-rating-stars', ''));
    ratingBox.appendChild(el('span', 'ps-rating-num', ''));
    ratingBox.appendChild(el('span', 'ps-rating-count', ''));
    scroll.appendChild(ratingBox);

    // Actions
    const actions = el('div', 'ps-actions');
    const rateBtn = el('button', 'ps-action', '★ Rate & review');
    rateBtn.type = 'button';
    const shareBtn = el('button', 'ps-action', 'Share');
    shareBtn.type = 'button';
    actions.append(rateBtn, shareBtn);
    scroll.appendChild(actions);

    // Photos
    scroll.appendChild(el('div', 'ps-label', 'Photos'));
    const photos = el('div', 'ps-photos');
    scroll.appendChild(photos);

    // Reviews
    scroll.appendChild(el('div', 'ps-label', 'Reviews'));
    const reviews = el('div', 'ps-reviews');
    scroll.appendChild(reviews);

    // Details
    scroll.appendChild(el('div', 'ps-label', 'Details'));
    const details = el('div', 'ps-details');
    function row(label, value, link) {
      if (value == null || value === '') return;
      const r = el('div', 'ps-detail');
      r.appendChild(el('span', 'ps-detail-label', label));
      const v = el('span', 'ps-detail-value');
      if (link) {
        const a = el('a', '', value);
        let href = value; if (!/^https?:\/\//i.test(href)) href = 'https://' + href;
        a.href = href; a.target = '_blank'; a.rel = 'noopener noreferrer';
        v.appendChild(a);
      } else v.textContent = value;
      r.appendChild(v);
      details.appendChild(r);
    }
    row('Hours', place.opening_hours);
    row('Phone', place.phone);
    row('Website', place.website, true);
    row('Address', place.address);
    row('Source', place.source === 'overture' ? 'Overture' : (place.origin === 'osm' ? 'OpenStreetMap' : 'datom.maps'));
    scroll.appendChild(details);

    function setRating(count, avg) {
      const has = count > 0 && Number.isFinite(avg) && avg >= 1 && avg <= 5;
      ratingBox.querySelector('.ps-rating-stars').textContent = has ? stars(avg) : '';
      ratingBox.querySelector('.ps-rating-num').textContent = has ? avg.toFixed(1) : '';
      ratingBox.querySelector('.ps-rating-count').textContent = has ? '(' + count + ')' : 'No reviews yet';
    }

    fetch(endpoint + '?place=' + encodeURIComponent(place.id), {cache: 'no-store'})
      .then(function (r) { if (!r.ok) throw Error(); return r.json(); })
      .then(function (data) {
        if (gen !== generation) return;
        const count = Number.isInteger(data.count) && data.count >= 0 ? data.count : 0;
        setRating(count, Number(data.average));
        const ph = Array.isArray(data.photos) ? data.photos : [];
        photos.replaceChildren();
        ph.forEach(function (p) {
          const src = imageSource(p && (p.url || p.photo));
          if (!src) return;
          const img = el('img'); img.src = src; img.alt = 'Community photo'; img.loading = 'lazy';
          photos.appendChild(img);
        });
        if (!photos.childElementCount) photos.appendChild(el('p', 'ps-empty', 'No photos yet. Be the first to contribute a photo.'));
        const rv = Array.isArray(data.reviews) ? data.reviews : [];
        reviews.replaceChildren();
        if (!rv.length) reviews.appendChild(el('p', 'ps-empty', 'No reviews yet. Be the first to review.'));
        rv.forEach(function (review) {
          const item = el('article', 'ps-review');
          const av = el('div', 'ps-avatar', 'A');
          av.style.backgroundColor = color(String(review.id || '0'));
          const body = el('div', 'ps-review-body');
          const top = el('div', 'ps-review-top');
          top.appendChild(el('span', 'ps-review-name', 'Anonymous'));
          const t = relative(review.created_at);
          if (t) top.appendChild(el('span', 'ps-review-time', t));
          body.appendChild(top);
          const sv = Number(review.stars);
          if (Number.isInteger(sv) && sv >= 1 && sv <= 5) body.appendChild(el('div', 'ps-review-stars', stars(sv)));
          if (review.text) body.appendChild(el('p', 'ps-review-text', String(review.text)));
          item.append(av, body);
          reviews.appendChild(item);
        });
      })
      .catch(function () { if (gen === generation) setRating(0, null); });

    // Share
    function shareURL() { return location.origin + '/maps/mobile/' + encodeURIComponent(place.id); }
    shareBtn.addEventListener('click', function () {
      const url = shareURL();
      if (navigator.share) navigator.share({title: place.name, url: url}).catch(function () {});
      else if (navigator.clipboard && navigator.clipboard.writeText) navigator.clipboard.writeText(url).then(function () { shareBtn.textContent = 'Copied'; setTimeout(function () { shareBtn.textContent = 'Share'; }, 1500); });
      else { const f = el('textarea'); f.value = url; f.style.cssText = 'position:fixed;left:-9999px'; document.body.appendChild(f); f.select(); try { document.execCommand('copy'); shareBtn.textContent = 'Copied'; } catch (_) {} f.remove(); }
    });

    // Rate form (inline expansion)
    const form = el('form', 'ps-form');
    form.hidden = true;
    form.appendChild(el('div', 'ps-form-prompt', 'Rate ' + (place.name || 'this place')));
    const input = el('div', 'ps-stars');
    input.setAttribute('role', 'radiogroup');
    let chosenStars = 0;
    for (let n = 1; n <= 5; n++) {
      const b = el('button', 'ps-star', STAR);
      b.type = 'button'; b.dataset.value = String(n);
      b.setAttribute('aria-label', n + ' stars');
      b.addEventListener('mouseenter', function () { paint(n); });
      b.addEventListener('mouseleave', function () { paint(chosenStars); });
      b.addEventListener('click', function () { chosenStars = n; paint(n); });
      input.appendChild(b);
    }
    function paint(n) { Array.from(input.children).forEach(function (b, i) { b.classList.toggle('is-on', i < n); }); }
    const ta = el('textarea', 'ps-textarea');
    ta.placeholder = 'Share details of your own experience at this place';
    ta.maxLength = 2000; ta.rows = 3;
    const pf = el('label', 'ps-photo-field');
    const pi = el('input'); pi.type = 'file'; pi.accept = 'image/jpeg,image/png,image/webp';
    pf.append(el('span', '', 'Add photos'), pi);
    const hint = el('p', 'ps-hint', 'Anonymous · reviewed before publication');
    const acts = el('div', 'ps-form-actions');
    const cancel = el('button', 'ps-cancel', 'Cancel'); cancel.type = 'button';
    const submit = el('button', 'ps-submit', 'Post'); submit.type = 'submit';
    acts.append(cancel, submit);
    const status = el('p', 'ps-status');
    status.setAttribute('role', 'status');
    form.append(input, ta, pf, hint, acts, status);
    scroll.appendChild(form);

    rateBtn.addEventListener('click', function () { form.hidden = false; form.scrollIntoView({block: 'nearest'}); });
    cancel.addEventListener('click', function () { form.hidden = true; });
    form.addEventListener('submit', async function (e) {
      e.preventDefault();
      if (submit.disabled) return;
      const text = ta.value.trim();
      const file = pi.files[0];
      if (text && !chosenStars) { status.textContent = 'Choose a star rating for your review.'; return; }
      if (!chosenStars && !file) { status.textContent = 'Choose a rating or add a photo.'; return; }
      if (file && (!['image/jpeg','image/png','image/webp'].includes(file.type) || file.size > 2000000 || file.size === 0)) { status.textContent = 'JPEG, PNG or WebP up to 2 MB.'; return; }
      submit.disabled = true; status.textContent = 'Posting…';
      try {
        const payload = {place: place.id, stars: chosenStars || null, text: text};
        if (file) payload.photo = await new Promise(function (res, rej) { const r = new FileReader(); r.onload = function () { res(r.result); }; r.onerror = rej; r.readAsDataURL(file); });
        const res = await fetch(endpoint, {method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(payload)});
        const data = await res.json();
        if (!res.ok || data.status !== 'pending') throw Error(data.error || 'Submission failed.');
        form.reset(); chosenStars = 0; paint(0); form.hidden = true;
        rateBtn.textContent = 'Review pending'; rateBtn.disabled = true;
      } catch (err) {
        status.textContent = err.message || 'Submission failed.';
      } finally { submit.disabled = false; }
    });
  }

  function show(place) {
    if (!sheet) build();
    render(place);
    sheet.hidden = false;
    // Commit the off-screen initial state (forced reflow) before transitioning in.
    // Avoids requestAnimationFrame, which is throttled/never fires in hidden tabs.
    void sheet.offsetWidth;
    sheet.classList.add('is-open');
  }
  function hide() {
    if (!sheet) return;
    sheet.classList.remove('is-open');
    setTimeout(function () { sheet.hidden = true; }, 220);
  }

  window.PlaceSheet = {show: show, hide: hide};
})();
