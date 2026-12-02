/* Progressive enhancement for the existing category select. */
(function () {
  'use strict';
  function init() {
    var select = document.getElementById('fCat');
    var search = document.querySelector('.search-wrap');
    if (!select || !search || document.querySelector('.category-pills')) return;
    var bar = document.createElement('nav');
    bar.className = 'category-pills';
    bar.setAttribute('aria-label', 'Place categories');
    bar.innerHTML = '<div class="category-pills__row"></div><div class="category-pills__more-wrap"><button type="button" class="category-pills__more" aria-label="More categories" aria-expanded="false" aria-controls="category-pills-menu">&#8943;</button><div id="category-pills-menu" class="category-pills__menu" hidden></div></div>';
    search.insertAdjacentElement('afterend', bar);
    var row = bar.querySelector('.category-pills__row');
    var moreWrap = bar.querySelector('.category-pills__more-wrap');
    var more = bar.querySelector('.category-pills__more');
    var menu = bar.querySelector('.category-pills__menu');
    var scheduled = false;
    var scrollable = location.pathname === '/maps/mobile' || location.pathname.startsWith('/maps/mobile/');
    function close(restore) {
      menu.hidden = true;
      more.setAttribute('aria-expanded', 'false');
      if (restore) more.focus();
    }
    function makeButton(option) {
      var button = document.createElement('button');
      button.type = 'button';
      button.dataset.optionIndex = String(option.index);
      button.className = 'category-pills__choice';
      button.textContent = option.textContent;
      button.disabled = option.disabled || !!(option.parentElement && option.parentElement.disabled);
      button.setAttribute('aria-pressed', String(option.selected));
      button.addEventListener('click', function () {
        var changed = select.value !== option.value;
        select.value = option.value;
        var fromMenu = menu.contains(button);
        close(false);
        if (changed) select.dispatchEvent(new Event('change', { bubbles: true }));
        render();
        var replacement = row.querySelector('[data-option-index="' + option.index + '"]');
        if (fromMenu || !replacement) more.focus();
        else replacement.focus();
      });
      return button;
    }
    function render() {
      scheduled = false;
      var open = !menu.hidden;
      var focused = row.contains(document.activeElement) ? document.activeElement.dataset.optionIndex : null;
      row.replaceChildren();
      menu.replaceChildren();
      var options = Array.from(select.options);
      options.forEach(function (option) { row.appendChild(makeButton(option)); });
      moreWrap.hidden = true;
      // Reserve room for the overflow control only when choices do not fit.
      if (!scrollable && row.scrollWidth > row.clientWidth + 1) {
        moreWrap.hidden = false;
        var limit = Math.max(0, bar.clientWidth - moreWrap.offsetWidth - 8);
        var used = 0;
        Array.from(row.children).forEach(function (button) {
          var width = button.getBoundingClientRect().width + (used ? 8 : 0);
          if (used + width <= limit) used += width;
          else menu.appendChild(button);
        });
        if (!menu.children.length) moreWrap.hidden = true;
      }
      if (moreWrap.hidden) close(false);
      else if (open) { menu.hidden = false; more.setAttribute('aria-expanded', 'true'); }
      more.classList.toggle('category-pills__more--selected', !!menu.querySelector('[aria-pressed="true"]'));
      if (focused != null) {
        var target = row.querySelector('[data-option-index="' + focused + '"]');
        if (target) target.focus();
        else if (!moreWrap.hidden) more.focus();
      }
    }
    function schedule() { if (!scheduled) { scheduled = true; if (scrollable) queueMicrotask(render); else requestAnimationFrame(render); } }
    more.addEventListener('click', function () {
      if (menu.hidden) { menu.hidden = false; more.setAttribute('aria-expanded', 'true'); }
      else close(false);
    });
    document.addEventListener('click', function (event) { if (!bar.contains(event.target)) close(false); });
    bar.addEventListener('keydown', function (event) {
      if (event.key === 'Escape' && !menu.hidden) { event.preventDefault(); close(true); }
    });
    select.addEventListener('change', schedule);
    // Reset code in the host sets .value without dispatching a change event.
    var valueDescriptor = Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value');
    if (valueDescriptor && valueDescriptor.configurable) {
      Object.defineProperty(select, 'value', {
        configurable: true,
        get: function () { return valueDescriptor.get.call(this); },
        set: function (value) { valueDescriptor.set.call(this, value); schedule(); }
      });
    }
    new MutationObserver(schedule).observe(select, { childList: true, subtree: true, attributes: true, characterData: true });
    if (window.ResizeObserver) new ResizeObserver(schedule).observe(bar);
    else window.addEventListener('resize', schedule);
    render();
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
  else init();
}());
