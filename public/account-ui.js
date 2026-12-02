/* Account control. The authentication adapter is supplied separately as JoltAccount. */
(function () {
  'use strict';
  function init() {
    var header = document.querySelector('header');
    if (!header || document.querySelector('.jolt-account')) return;
    var root = document.createElement('div'); root.className = 'jolt-account';
    var toggle = document.createElement('button'); toggle.type = 'button'; toggle.className = 'ja-toggle';
    toggle.dataset.accountToggle = ''; toggle.setAttribute('aria-expanded', 'false'); toggle.setAttribute('aria-controls', 'jolt-account-panel');
    var panel = document.createElement('section'); panel.id = 'jolt-account-panel'; panel.className = 'ja-panel'; panel.hidden = true;
    panel.setAttribute('aria-label', 'Account');
    var title = document.createElement('h2'); title.textContent = 'Your account';
    var description = document.createElement('p'); description.className = 'ja-description';
    var address = document.createElement('p'); address.className = 'ja-address';
    var connect = document.createElement('button'); connect.type = 'button'; connect.className = 'ja-primary';
    var form = document.createElement('form'); form.className = 'ja-profile';
    var label = document.createElement('label'); label.textContent = 'Display name';
    var name = document.createElement('input'); name.type = 'text'; name.maxLength = 100; name.autocomplete = 'nickname'; label.appendChild(name);
    var save = document.createElement('button'); save.type = 'submit'; save.className = 'ja-secondary'; save.textContent = 'Save name'; form.append(label, save);
    var status = document.createElement('p'); status.className = 'ja-status'; status.setAttribute('role', 'status');
    panel.append(title, description, address, form, connect, status); root.append(toggle, panel); header.appendChild(root);
    if (window.JoltWallet && typeof window.JoltWallet.init === 'function') window.JoltWallet.init(panel);
    var profile = document.querySelector('.guide-account');
    var view = 'menu', actions, settings, back, exit, manageWallet;
    if (profile) {
      panel.classList.add('ja-mobile');
      profile.setAttribute('aria-controls', panel.id);
      profile.setAttribute('aria-expanded', 'false');
      profile.removeAttribute('aria-haspopup');
      function button(text, handler) {
        var b = document.createElement('button'); b.type = 'button'; b.textContent = text;
        b.addEventListener('click', handler); return b;
      }
      exit = button('×', function () { close(true); }); exit.className = 'ja-exit'; exit.setAttribute('aria-label', 'Close profile menu');
      back = button('‹ Back', function () { show('menu'); }); back.className = 'ja-back';
      actions = document.createElement('div'); actions.className = 'ja-actions';
      ['Your Profile', 'Wallet', 'Manage account', 'Settings', 'Logout'].forEach(function (item) {
        actions.append(button(item, function () { show(item); }));
      });
      settings = document.createElement('div');
      var licenses = document.getElementById('showLicenses');
      if (licenses) {
        var setting = document.createElement('label'), checkbox = document.createElement('input');
        checkbox.type = 'checkbox'; setting.append(checkbox, ' Show business licenses'); settings.append(setting);
        checkbox.checked = licenses.checked;
        checkbox.addEventListener('change', function () { licenses.checked = checkbox.checked; licenses.dispatchEvent(new Event('change', {bubbles:true})); });
        licenses.addEventListener('change', function () { checkbox.checked = licenses.checked; });
      }
      manageWallet = button('View connected wallet', function () { show('Wallet'); }); manageWallet.className = 'ja-secondary';
      panel.prepend(exit, back); panel.append(actions, settings, manageWallet);
    }
    var session = null, busy = false;
    function show(next) {
      view = next; status.textContent = ''; render();
      (next === 'menu' ? exit : back).focus();
    }
    function adapter() { return window.JoltAccount; }
    function render() {
      var signedIn = !!(session && typeof session.address === 'string' && session.address);
      toggle.textContent = signedIn ? session.address.slice(0, 5) + '…' + session.address.slice(-4) : 'Sign in';
      toggle.setAttribute('aria-label', signedIn ? 'Open account menu' : 'Sign in to your account');
      description.textContent = signedIn ? 'Connected with Pera Wallet' : 'Sign in securely with your Pera Wallet.';
      address.textContent = signedIn ? session.address : ''; address.hidden = !signedIn;
      connect.textContent = busy ? 'Please wait…' : signedIn ? 'Sign out' : 'Sign in with Pera Wallet'; connect.disabled = busy;
      form.hidden = !signedIn; save.disabled = busy; name.disabled = busy;
      if (profile) {
        title.textContent = view === 'menu' ? 'Account' : view;
        actions.hidden = view !== 'menu'; back.hidden = view === 'menu'; settings.hidden = view !== 'Settings';
        description.hidden = view === 'Settings' || (view === 'Your Profile' && signedIn);
        if (view === 'Logout') description.textContent = signedIn ? 'Sign out of datom.maps and disconnect your wallet?' : 'You’re already signed out.';
        manageWallet.hidden = !signedIn || view !== 'Manage account';
        address.hidden = !signedIn || view !== 'Wallet';
        form.hidden = !signedIn || view !== 'Your Profile';
        connect.hidden = signedIn ? view !== 'Logout' : !['menu', 'Your Profile', 'Wallet', 'Manage account'].includes(view);
        if (signedIn && !busy) connect.textContent = 'Logout';
      }
      if (window.JoltWallet) {
        if (view === 'Wallet' && signedIn) window.JoltWallet.show(session.address);
        else window.JoltWallet.hide();
      }
    }
    function close(restore) {
      panel.hidden = true; toggle.setAttribute('aria-expanded', 'false');
      if (profile) profile.setAttribute('aria-expanded', 'false');
      if (restore) (profile || toggle).focus();
    }
    toggle.addEventListener('click', function () {
      if (!panel.hidden) { close(!!profile); return; }
      panel.hidden = false; toggle.setAttribute('aria-expanded', 'true');
      if (profile) { profile.setAttribute('aria-expanded', 'true'); show('menu'); }
    });
    document.addEventListener('click', function (e) { if (!root.contains(e.target) && !(profile && profile.contains(e.target))) close(false); });
    document.addEventListener('keydown', function (e) { if (e.key === 'Escape' && !panel.hidden) close(true); });
    connect.addEventListener('click', async function () {
      if (busy) return;
      var api = adapter(), method = session ? 'disconnect' : 'connect';
      if (!api || typeof api[method] !== 'function') { status.textContent = 'Pera sign-in is not available right now.'; return; }
      busy = true; status.textContent = ''; render();
      try {
        var result = await api[method]();
        if (method === 'connect') {
          if (!result || typeof result.address !== 'string' || !result.address) throw new Error('No wallet account was returned.');
          session = result; name.value = session.name || '';
        } else session = null;
      } catch (error) { status.textContent = error && error.message ? error.message : 'Could not complete the request. Please try again.'; }
      finally { busy = false; render(); }
    });
    form.addEventListener('submit', async function (event) {
      event.preventDefault();
      if (busy || !session || !adapter() || typeof adapter().updateProfile !== 'function') return;
      busy = true; status.textContent = ''; render();
      try { session = await adapter().updateProfile(name.value); name.value = session.name || ''; status.textContent = 'Name saved.'; }
      catch (error) { status.textContent = error && error.message ? error.message : 'Could not save your name.'; }
      finally { busy = false; render(); }
    });
    render();
    if (adapter() && typeof adapter().getSession === 'function') {
      Promise.resolve().then(function () { return adapter().getSession(); }).then(function (value) { if (!busy) { session = value; name.value = session && session.name || ''; render(); } }).catch(function () { status.textContent = 'Could not restore your account.'; });
    }
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init); else init();
})();
