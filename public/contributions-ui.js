/* Anonymous, moderated place contributions — Google-Maps-inspired review card. */
(function () {
  'use strict';
  const endpoint = '/api/place-contributions';
  const STAR = '★', EMPTY = '☆';
  const AVATAR_COLORS = ['#1a73e8', '#188038', '#d93025', '#f9ab00', '#8e24aa', '#00acc1'];

  function imageSource(value) {
    if (typeof value !== 'string') return null;
    if (/^data:image\/(?:jpeg|png|webp);base64,[A-Za-z0-9+/=]+$/i.test(value)) return value;
    try {
      const url = new URL(value, location.href);
      return url.origin === location.origin && /^https?:$/.test(url.protocol) && !url.username && !url.password ? url.href : null;
    } catch (_) { return null; }
  }
  function el(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text != null) node.textContent = text;
    return node;
  }
  function starText(n) {
    const whole = Math.max(0, Math.min(5, Math.round(Number(n) || 0)));
    return STAR.repeat(whole) + EMPTY.repeat(5 - whole);
  }
  function relative(created) {
    const t = Number(created);
    if (!Number.isFinite(t) || t <= 0) return '';
    const secs = Math.max(0, Math.floor(Date.now() / 1000 - t));
    if (secs < 60) return 'just now';
    const mins = Math.floor(secs / 60); if (mins < 60) return mins + ' min ago';
    const hours = Math.floor(mins / 60); if (hours < 24) return hours + ' hr ago';
    const days = Math.floor(hours / 24); if (days < 7) return days + ' day' + (days === 1 ? '' : 's') + ' ago';
    const weeks = Math.floor(days / 7); if (weeks < 5) return weeks + ' week' + (weeks === 1 ? '' : 's') + ' ago';
    const months = Math.floor(days / 30); if (months < 12) return months + ' month' + (months === 1 ? '' : 's') + ' ago';
    const years = Math.floor(days / 365);
    return years + ' year' + (years === 1 ? '' : 's') + ' ago';
  }
  function avatarColor(id) {
    let hash = 0;
    for (let i = 0; i < id.length; i++) hash = (hash * 31 + id.charCodeAt(i)) >>> 0;
    return AVATAR_COLORS[hash % AVATAR_COLORS.length];
  }

  function attach(root, place, onRendered) {
    if (!root || place == null || String(place) === '') return;
    place = String(place);
    if (typeof onRendered !== 'function') onRendered = null;
    const previous = root.querySelector('.jolt-contributions');
    if (previous) previous.remove();
    const section = el('section', 'jolt-contributions');
    root.appendChild(section);
    const current = () => section.isConnected;

    // Header: rating summary + "Rate & review"
    const head = el('div', 'jc-head');
    head.appendChild(el('h3', 'jc-title', 'Reviews'));
    const meta = el('div', 'jc-summary');
    const scoreNum = el('span', 'jc-score-num', '—');
    const scoreMeta = el('div', 'jc-score-meta');
    const scoreStars = el('span', 'jc-score-stars', '');
    const scoreCount = el('span', 'jc-score-count', '');
    scoreMeta.append(scoreStars, scoreCount);
    meta.append(scoreNum, scoreMeta);
    const rateBtn = el('button', 'jc-rate-btn', 'Rate & review');
    rateBtn.type = 'button';
    head.append(meta, rateBtn);
    section.appendChild(head);

    const body = el('div', 'jc-body');
    section.appendChild(body);

    // Photos
    body.appendChild(el('div', 'jc-section-label', 'Photos'));
    const gallery = el('div', 'jc-gallery');
    const photoEmpty = el('p', 'jc-empty', 'No photos yet. Be the first to contribute a photo.');
    body.append(gallery, photoEmpty);

    // Reviews
    body.appendChild(el('div', 'jc-section-label', 'Reviews'));
    const list = el('div', 'jc-reviews');
    const reviewEmpty = el('div', 'jc-empty-review');
    reviewEmpty.appendChild(el('p', 'jc-empty', 'No reviews yet.'));
    const reviewEmptyBtn = el('button', 'jc-empty-btn', 'Be the first to review');
    reviewEmptyBtn.type = 'button';
    reviewEmpty.appendChild(reviewEmptyBtn);
    body.append(list, reviewEmpty);

    function renderSummary(data) {
      const count = Number.isInteger(data.count) && data.count >= 0 ? data.count : 0;
      const avg = Number(data.average);
      const hasAvg = count > 0 && Number.isFinite(avg) && avg >= 1 && avg <= 5;
      scoreNum.textContent = hasAvg ? avg.toFixed(1) : '—';
      scoreStars.textContent = hasAvg ? starText(avg) : '';
      scoreStars.hidden = !hasAvg;
      scoreCount.textContent = count ? '(' + count + ')' : 'No ratings yet';
    }
    function renderPhotos(photos) {
      gallery.replaceChildren();
      photos.forEach(function (photo) {
        const src = imageSource(photo && (photo.url || photo.photo));
        if (!src) return;
        const img = el('img');
        img.src = src; img.alt = 'Photo contributed by a visitor'; img.loading = 'lazy';
        gallery.appendChild(img);
      });
      photoEmpty.hidden = gallery.childElementCount > 0;
    }
    function renderReviews(reviews) {
      list.replaceChildren();
      reviews.forEach(function (review) {
        const starsVal = Number(review.stars);
        const item = el('article', 'jc-review');
        const avatar = el('div', 'jc-avatar', 'A');
        avatar.style.backgroundColor = avatarColor(String(review.id || '0'));
        const bodyEl = el('div', 'jc-review-body');
        const top = el('div', 'jc-review-top');
        top.appendChild(el('span', 'jc-review-name', 'Anonymous'));
        const time = relative(review.created_at);
        if (time) top.appendChild(el('span', 'jc-review-time', time));
        bodyEl.appendChild(top);
        if (Number.isInteger(starsVal) && starsVal >= 1 && starsVal <= 5) {
          bodyEl.appendChild(el('div', 'jc-review-stars', starText(starsVal)));
        }
        if (review.text) bodyEl.appendChild(el('p', 'jc-review-text', String(review.text)));
        item.append(avatar, bodyEl);
        list.appendChild(item);
      });
      reviewEmpty.hidden = reviews.length > 0;
    }
    function render(data) {
      renderSummary({count: data.count, average: data.average});
      renderPhotos(Array.isArray(data.photos) ? data.photos : []);
      renderReviews(Array.isArray(data.reviews) ? data.reviews : []);
      if (onRendered) onRendered();
    }

    fetch(endpoint + '?place=' + encodeURIComponent(place), {cache: 'no-store'})
      .then(function (r) { if (!r.ok) throw Error(); return r.json(); })
      .then(function (data) { if (current()) render(data); })
      .catch(function () {
        if (current()) {
          scoreCount.textContent = 'Could not load reviews';
          photoEmpty.hidden = true;
          reviewEmpty.hidden = true;
          if (onRendered) onRendered();
        }
      });

    // Review form
    const form = el('form', 'jc-form');
    form.hidden = true;
    form.appendChild(el('div', 'jc-form-prompt', 'How was your experience?'));
    const starInput = el('div', 'jc-star-input');
    starInput.setAttribute('role', 'radiogroup');
    starInput.setAttribute('aria-label', 'Rating');
    let rating = 0;
    for (let n = 1; n <= 5; n++) {
      const btn = el('button', 'jc-star-btn', STAR);
      btn.type = 'button';
      btn.dataset.value = String(n);
      btn.setAttribute('aria-label', n + ' star' + (n === 1 ? '' : 's'));
      btn.addEventListener('mouseenter', function () { paint(n); });
      btn.addEventListener('mouseleave', function () { paint(rating); });
      btn.addEventListener('click', function () { rating = n; paint(n); });
      starInput.appendChild(btn);
    }
    function paint(n) {
      Array.from(starInput.children).forEach(function (b, i) { b.classList.toggle('is-on', i < n); });
    }
    const caption = el('span', 'jc-form-caption', 'Tap to rate');
    const textarea = el('textarea', 'jc-textarea');
    textarea.name = 'text'; textarea.maxLength = 2000; textarea.rows = 3;
    textarea.placeholder = 'Share details of your own experience at this place';
    const photoField = el('label', 'jc-photo-field');
    const photoInput = el('input');
    photoInput.type = 'file'; photoInput.accept = 'image/jpeg,image/png,image/webp';
    photoField.append(el('span', 'jc-photo-caption', 'Add photos'), photoInput);
    const hint = el('p', 'jc-hint', 'JPEG, PNG or WebP up to 2 MB. Anonymous, reviewed before publication.');
    const actions = el('div', 'jc-actions');
    const cancelBtn = el('button', 'jc-cancel', 'Cancel');
    cancelBtn.type = 'button';
    const submitBtn = el('button', 'jc-submit', 'Post');
    submitBtn.type = 'submit';
    actions.append(cancelBtn, submitBtn);
    const status = el('p', 'jc-status');
    status.setAttribute('role', 'status');
    status.setAttribute('aria-live', 'polite');
    form.append(prompt, starInput, caption, textarea, photoField, hint, actions, status);
    section.appendChild(form);

    function openForm() { form.hidden = false; form.scrollIntoView({block: 'nearest'}); }
    function closeForm() { form.hidden = true; }
    rateBtn.addEventListener('click', openForm);
    reviewEmptyBtn.addEventListener('click', openForm);
    cancelBtn.addEventListener('click', closeForm);

    form.addEventListener('submit', async function (event) {
      event.preventDefault();
      if (submitBtn.disabled) return;
      const text = textarea.value.trim();
      const file = photoInput.files[0];
      if (text.length > 2000) { status.textContent = 'Review must be 2,000 characters or fewer.'; return; }
      if (text && !rating) { status.textContent = 'Choose a star rating for your review.'; return; }
      if (!rating && !file) { status.textContent = 'Choose a star rating or add a photo.'; return; }
      if (file && (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type) || file.size > 2000000 || file.size === 0)) { status.textContent = 'Choose a JPEG, PNG or WebP photo up to 2 MB.'; return; }
      submitBtn.disabled = true; status.textContent = 'Posting…';
      try {
        const payload = {place: place, stars: rating || null, text: text};
        if (file) payload.photo = await new Promise(function (resolve, reject) {
          const reader = new FileReader();
          reader.onload = function () { resolve(reader.result); };
          reader.onerror = reject;
          reader.readAsDataURL(file);
        });
        if (!current()) return;
        const response = await fetch(endpoint, {method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(payload)});
        const data = await response.json();
        if (!response.ok || data.status !== 'pending') throw Error(typeof data.error === 'string' ? data.error : 'Submission failed. Please try again.');
        if (current()) {
          form.reset(); rating = 0; paint(0); closeForm();
          status.textContent = '';
          rateBtn.textContent = 'Review pending';
          rateBtn.disabled = true;
        }
      } catch (error) {
        if (current()) status.textContent = error.message || 'Submission failed. Please try again.';
      } finally { if (current()) submitBtn.disabled = false; }
    });
  }
  window.JoltContributions = {attach: attach};
})();
