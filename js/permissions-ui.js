// The Apps & permissions panel. Thin DOM wiring over permissions.js: it is
// built with createElement and textContent only (no innerHTML), applies every
// change immediately, and has no Save button.

import { PRACTICE_APPS, APP_CAPS, REAL_CATALOG, CATEGORY_KEYS } from './apps.js';
import { t as L, has as hasKey, fmtList } from './i18n.js';
import { reconcile, setApp, setCap, applyRecommended, addRealApp, removeRealApp, setRealApp, setRealCap, setDevice, setAllowUnlisted } from './permissions.js';

const appLabel = (id) => L(`apps.${id}`);
const capLabel = (c) => L(`caps.${c}.label`);
const stateWord = (on) => L(on ? 'apps.state.on' : 'apps.state.off');
// A stored log entry may carry { key, params } so it can be shown in the current language. Unknown keys are ignored.
function logText(e) {
  const loc = e.loc;
  if (loc && typeof loc.key === 'string' && hasKey(loc.key) && loc.params && typeof loc.params === 'object') {
    const p = { ...loc.params };
    if (p.appId) p.name = typeof p.appId === 'string' && /^[a-z]+$/.test(p.appId) && hasKey(`apps.${p.appId}`) ? appLabel(p.appId) : p.name;
    if (p.cap && hasKey(`caps.${p.cap}.label`)) p.cap = capLabel(p.cap);
    if (p.state === 'on' || p.state === 'off') p.state = stateWord(p.state === 'on');
    return L(loc.key, p);
  }
  return e.desc || e.verb || '';
}

const ENGLISH_NAME = Object.fromEntries(PRACTICE_APPS.map((a) => [a.id, a.name]));
const CAP_EN = { read: 'Read content', act: 'Tap, type and scroll', settings: 'Change settings', send: 'Send messages and replies', call: 'Place calls', delete: 'Delete things', pay: 'Buy and pay', camera: 'Use the camera', microphone: 'Record voice' };
const DEVICE_EN = { microphone: 'Voice input (microphone)', camera: 'Take a photo of a screen (camera)', liveCamera: 'Live camera', screenCapture: 'Screen capture' };

function h(tag, props = {}, ...kids) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) {
    if (v == null || v === false) continue;
    if (k === 'class') el.className = v;
    else if (k === 'text') el.textContent = v;
    else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else if (v === true) el.setAttribute(k, '');
    else el.setAttribute(k, String(v));
  }
  for (const kid of kids.flat()) if (kid != null && kid !== false) el.append(kid);
  return el;
}

export function ago(t, now = Date.now()) {
  const s = Math.max(0, Math.round((now - t) / 1000));
  if (s < 45) return L('apps.ago.now');
  if (s < 3600) return L('apps.ago.min', { n: Math.max(1, Math.round(s / 60)) });
  if (s < 86400) return L('apps.ago.hour', { n: Math.round(s / 3600) });
  return L('apps.ago.day', { n: Math.round(s / 86400) });
}

/**
 * ctx: {
 *   dialog, title, body, live, doneBtn, stopBtn,
 *   getPerms(), setPerms(next, {announce, audit}), scanIds(), isRunning(), stop(),
 *   revokeAll(), audit: {list, clear}, onClose()
 * }
 */
export function createAppsPanel(ctx) {
  const expanded = new Set();
  const showAll = new Set();
  let scanText = '';
  let scanning = false;
  let adding = false;
  let addQuery = '';
  let customName = '';
  let revokeArmed = false;
  let revokeTimer = null;
  let firstRun = false;
  let migrated = false;
  let skipChips = false;
  let invoker = null;
  const reduceMotion = () => globalThis.matchMedia?.('(prefers-reduced-motion: reduce)').matches;

  const perms = () => ctx.getPerms();
  const announce = (text) => {
    ctx.live.textContent = '';
    requestAnimationFrame(() => { ctx.live.textContent = text; });
  };
  const commit = (next, info = {}) => ctx.setPerms(next, info);

  function sw({ label, on, disabled = false, fid, onToggle }) {
    return h(
      'button',
      {
        type: 'button', role: 'switch', 'aria-checked': String(!!on), 'aria-label': label, class: `sw${on ? ' on' : ''}`, disabled, 'data-fid': fid,
        onclick: () => { if (!disabled) onToggle(!on); },
      },
      h('span', { class: 'sw-track', 'aria-hidden': 'true' }, h('span', { class: 'sw-knob' })),
      h('span', { class: 'sw-text', 'aria-hidden': 'true', text: L(on ? 'apps.on' : 'apps.off') }),
    );
  }

  function activityList(app, limit, key) {
    const items = ctx.audit.list({ app, limit });
    if (!items.length) return h('p', { class: 'hint small', text: L('apps.activity.empty') });
    return h(
      'ul',
      { class: 'activity' },
      items.map((e) => h('li', {}, h('span', { class: 'act-when', text: ago(e.t) }), ' ', h('span', { class: `act-out ${e.outcome}`, text: `${hasKey(`apps.out.${e.outcome}`) ? L(`apps.out.${e.outcome}`) : e.outcome}:` }), ' ', h('bdi', { text: logText(e) }))),
      key ? null : null,
    );
  }

  function capRow(id, c, st) {
    const name = appLabel(id);
    const label = capLabel(c);
    const confirms = ['send', 'call', 'delete', 'pay', 'camera', 'microphone'].includes(c);
    return h(
      'div',
      { class: 'cap-row' },
      h(
        'div',
        { class: 'cap-text' },
        h('span', { class: 'cap-label', text: label }),
        confirms ? h('span', { class: 'ask-tag', text: L('apps.asks') }) : null,
        h('small', { text: L(`caps.${c}.desc`) }),
        st.enabled ? null : h('small', { class: 'cap-hint', text: L('apps.turnOnFirst', { name }) }),
      ),
      sw({
        label: `${name}: ${label}`, on: st.caps[c], disabled: !st.enabled, fid: `cap-${id}-${c}`,
        onToggle: (on) => {
          const word = confirms ? L(`apps.ask.${c}`) : '';
          commit(setCap(perms(), id, c, on), {
            announce: `${L('apps.announce.cap', { name, cap: label, state: stateWord(on) })}${on && word ? ` ${L('apps.announce.askAfter', { word })}` : ''}`,
            audit: { app: id, on, desc: `${ENGLISH_NAME[id]}: ${CAP_EN[c]} turned ${on ? 'on' : 'off'}`, loc: { key: 'apps.log.capState', params: { appId: id, name: ENGLISH_NAME[id], cap: c, state: on ? 'on' : 'off' } } },
          });
        },
      }),
    );
  }

  function practiceRow(id) {
    const p = perms();
    const st = p.practice[id];
    const def = PRACTICE_APPS.find((a) => a.id === id);
    const name = appLabel(id);
    const open = expanded.has(id);
    const on = APP_CAPS[id].filter((c) => st.caps[c]).map(capLabel);
    const summary = st.enabled ? fmtList(on, 'unit', 'short') || L('apps.noActions') : L('apps.off');
    return h(
      'div',
      { class: `app-block${st.enabled ? ' enabled' : ''}`, id: `app-row-${id}` },
      h(
        'div',
        { class: 'app-row' },
        h('span', { class: `app-ico app-${id}`, 'aria-hidden': 'true', text: def.icon }),
        h('div', { class: 'app-main' }, h('b', { text: name }), st.isNew ? h('span', { class: 'new-badge', text: L('apps.new') }) : null, h('small', { text: st.enabled && !APP_CAPS[id].some((c) => st.caps[c]) ? L('apps.noActions') : summary })),
        sw({
          label: name, on: st.enabled, fid: `app-${id}`,
          onToggle: (next) => commit(setApp(perms(), id, next), {
            announce: L(next ? 'apps.announce.appOn' : 'apps.announce.appOff', { name }),
            audit: { app: id, on: next, desc: `${ENGLISH_NAME[id]} turned ${next ? 'on' : 'off'}`, loc: { key: 'apps.log.appState', params: { appId: id, name: ENGLISH_NAME[id], state: next ? 'on' : 'off' } } },
          }),
        }),
        h('button', {
          type: 'button', class: 'expander', 'aria-expanded': String(open), 'aria-controls': `caps-${id}`, 'aria-label': L('apps.permissions', { name }), 'data-fid': `exp-${id}`,
          onclick: () => { if (expanded.has(id)) expanded.delete(id); else expanded.add(id); render(); },
        }, open ? '▴' : '▾'),
      ),
      h(
        'div',
        { class: 'caps', id: `caps-${id}`, role: 'group', 'aria-label': L('apps.permissions', { name }), hidden: !open },
        APP_CAPS[id].map((c) => capRow(id, c, st)),
        h('h4', { text: L('apps.activity.recent') }),
        activityList(id, showAll.has(id) ? 50 : 5),
        h('button', { type: 'button', class: 'link-btn', 'data-fid': `all-${id}`, onclick: () => { if (showAll.has(id)) showAll.delete(id); else showAll.add(id); render(); } }, L(showAll.has(id) ? 'apps.activity.fewer' : 'apps.activity.all')),
      ),
    );
  }

  function realRow(key) {
    const p = perms();
    const r = p.real[key];
    const cat = REAL_CATALOG.find((c) => c.id === r.catalogId);
    const open = expanded.has(`real-${key}`);
    return h(
      'div',
      { class: `app-block${r.enabled ? ' enabled' : ''}`, id: `real-row-${key}` },
      h(
        'div',
        { class: 'app-row' },
        h('span', { class: 'app-ico real', 'aria-hidden': 'true', text: '📱' }),
        h('div', { class: 'app-main' }, h('b', { text: r.name }), h('small', { text: r.enabled ? L('apps.real.explain') : L('apps.off') })),
        sw({
          label: r.name, on: r.enabled, fid: `real-${key}`,
          onToggle: (on) => commit(setRealApp(perms(), key, on), {
            announce: L('apps.announce.real', { name: r.name, state: stateWord(on), can: L(on ? 'apps.announce.realCan' : 'apps.announce.realCannot') }),
            audit: { app: key, on, desc: `${r.name} turned ${on ? 'on' : 'off'}`, loc: { key: 'apps.log.appState', params: { name: r.name, state: on ? 'on' : 'off' } } },
          }),
        }),
        h('button', {
          type: 'button', class: 'expander', 'aria-expanded': String(open), 'aria-controls': `caps-real-${key}`, 'aria-label': L('apps.permissions', { name: r.name }), 'data-fid': `exp-real-${key}`,
          onclick: () => { const k = `real-${key}`; if (expanded.has(k)) expanded.delete(k); else expanded.add(k); render(); },
        }, open ? '▴' : '▾'),
      ),
      cat && cat.sensitive && r.enabled ? h('p', { class: 'sens-note', role: 'note', text: L('apps.real.sensitive') }) : null,
      h(
        'div',
        { class: 'caps', id: `caps-real-${key}`, role: 'group', 'aria-label': L('apps.permissions', { name: r.name }), hidden: !open },
        h(
          'div',
          { class: 'cap-row' },
          h('div', { class: 'cap-text' }, h('span', { class: 'cap-label', text: L('apps.real.speak') }), r.enabled ? null : h('small', { class: 'cap-hint', text: L('apps.turnOnFirst', { name: r.name }) })),
          sw({
            label: `${r.name}: ${L('apps.real.speak')}`, on: r.caps.speak, disabled: !r.enabled, fid: `speak-${key}`,
            onToggle: (on) => commit(setRealCap(perms(), key, 'speak', on), { announce: L('apps.announce.speak', { name: r.name, state: stateWord(on) }), audit: { app: key, on, desc: `${r.name}: Speak answers aloud turned ${on ? 'on' : 'off'}`, loc: { key: 'apps.log.capState', params: { name: r.name, cap: 'speak', state: on ? 'on' : 'off' } } } }),
          }),
        ),
        h('p', { class: 'hint small', text: L('apps.real.notAvailable') }),
        h('button', {
          type: 'button', class: 'pill-btn', 'data-fid': `remove-${key}`,
          onclick: () => commit(removeRealApp(perms(), key), { announce: L('apps.announce.removedList', { name: r.name }), audit: { app: key, on: false, desc: `${r.name} removed`, loc: { key: 'apps.log.removed', params: { name: r.name } } } }),
        }, L('apps.real.remove')),
      ),
    );
  }

  function addPanel() {
    const p = perms();
    const groups = [...new Set(REAL_CATALOG.map((c) => c.category))];
    const q = addQuery.trim().toLowerCase();
    const list = h('div', { class: 'add-list' });
    for (const g of groups) {
      const items = REAL_CATALOG.filter((c) => c.category === g);
      const sec = h('div', { class: 'add-group', 'data-group': g }, h('h4', { text: L(CATEGORY_KEYS[g] || 'cat.system') }));
      for (const c of items) {
        const checked = !!p.real[c.id];
        sec.append(h(
          'label',
          { class: 'add-item', hidden: !!q && !c.name.toLowerCase().includes(q) },
          h('input', {
            type: 'checkbox', checked: checked ? '' : null, 'data-fid': `add-${c.id}`,
            onchange: (e) => {
              if (e.target.checked) commit(addRealApp(perms(), c.name, c.id), { announce: L('apps.announce.added', { name: c.name }), audit: { app: c.id, on: true, desc: `${c.name} added`, loc: { key: 'apps.log.added', params: { name: c.name } } } });
              else commit(removeRealApp(perms(), c.id), { announce: L('apps.announce.removed', { name: c.name }), audit: { app: c.id, on: false, desc: `${c.name} removed`, loc: { key: 'apps.log.removed', params: { name: c.name } } } });
            },
          }),
          h('span', { text: c.name }),
        ));
      }
      list.append(sec);
    }
    // a property, not an attribute, keeps the checkbox state exact
    for (const cb of list.querySelectorAll('input[type=checkbox]')) cb.checked = !!p.real[cb.dataset.fid.slice(4)];
    const search = h('input', {
      type: 'search', class: 'add-search', placeholder: L('apps.real.search'), 'aria-label': L('apps.real.search'), 'data-fid': 'add-search', maxlength: '40',
      oninput: (e) => {
        addQuery = e.target.value;
        const qq = addQuery.trim().toLowerCase();
        for (const lab of list.querySelectorAll('.add-item')) lab.hidden = !!qq && !lab.textContent.toLowerCase().includes(qq);
      },
    });
    search.value = addQuery;
    const custom = h('input', { type: 'text', maxlength: '40', placeholder: L('apps.real.custom'), 'aria-label': L('apps.real.customAria'), 'data-fid': 'add-custom', oninput: (e) => { customName = e.target.value; } });
    custom.value = customName;
    return h(
      'div',
      { class: 'add-apps' },
      search,
      list,
      h(
        'div',
        { class: 'add-custom' },
        custom,
        h('button', {
          type: 'button', class: 'pill-btn', 'data-fid': 'add-custom-btn',
          onclick: () => {
            const name = customName.trim();
            if (!name) return;
            customName = '';
            commit(addRealApp(perms(), name), { announce: L('apps.announce.added', { name }), audit: { app: '', on: true, desc: `${name} added`, loc: { key: 'apps.log.added', params: { name } } } });
          },
        }, L('apps.real.addBtn')),
      ),
    );
  }

  function chips() {
    const p = perms();
    const common = REAL_CATALOG.filter((c) => !c.sensitive).slice(0, 12);
    return h(
      'div',
      { class: 'chip-row' },
      common.map((c) => h('button', {
        type: 'button', class: 'chip', 'aria-pressed': String(!!p.real[c.id]), 'data-fid': `chip-${c.id}`,
        onclick: () => {
          if (perms().real[c.id]) commit(removeRealApp(perms(), c.id), { announce: L('apps.announce.removed', { name: c.name }), audit: { app: c.id, on: false, desc: `${c.name} removed`, loc: { key: 'apps.log.removed', params: { name: c.name } } } });
          else commit(addRealApp(perms(), c.name, c.id), { announce: L('apps.announce.added', { name: c.name }), audit: { app: c.id, on: true, desc: `${c.name} added`, loc: { key: 'apps.log.added', params: { name: c.name } } } });
        },
      }, c.name)),
      h('button', { type: 'button', class: 'link-btn', 'data-fid': 'skip-chips', onclick: () => { skipChips = true; render(); } }, L('apps.real.skip')),
    );
  }

  function render() {
    const p = perms();
    const activeFid = document.activeElement?.dataset?.fid;
    const scrollTop = ctx.dialog.scrollTop;
    ctx.stopBtn.hidden = !ctx.isRunning();

    const device = h(
      'section',
      { class: 'apps-sec', 'aria-label': L('apps.device.title') },
      h('h3', { text: L('apps.device.title') }),
      ['microphone', 'camera', 'liveCamera', ...(ctx.screenCapture?.() ? ['screenCapture'] : [])].map((k) => h(
        'div',
        { class: 'cap-row' },
        h('div', { class: 'cap-text' }, h('span', { class: 'cap-label', text: L(`device.${k}.label`) }), h('small', { text: L(`device.${k}.desc`) })),
        sw({
          label: L(`device.${k}.label`), on: p.device[k], fid: `device-${k}`,
          onToggle: (on) => commit(setDevice(perms(), k, on), { announce: L('apps.announce.app', { name: L(`device.${k}.label`), state: stateWord(on) }), audit: { app: '', on, desc: `${DEVICE_EN[k]} turned ${on ? 'on' : 'off'}`, loc: { key: 'apps.log.appState', params: { name: DEVICE_EN[k], state: on ? 'on' : 'off' } } } }),
        }),
      )),
    );

    const ids = PRACTICE_APPS.filter((a) => p.practice[a.id]).map((a) => a.id);
    const status = scanning ? L('apps.scanning') : scanText || (p.scannedAt ? L('apps.scanned', { when: ago(Date.parse(p.scannedAt) || Date.now()), count: ids.length }) : '');
    const practice = h(
      'section',
      { class: 'apps-sec', 'aria-label': L('apps.practice.title') },
      h('div', { class: 'sec-head' }, h('h3', { text: L('apps.practice.title') }), h('button', { type: 'button', class: 'pill-btn', id: 'apps-scan', 'data-fid': 'scan', disabled: scanning, onclick: () => doScan(false) }, L('apps.scan'))),
      h('p', { class: 'hint small', id: 'apps-scan-status', role: 'status', text: status }),
      firstRun
        ? h(
          'div',
          { class: 'first-run' },
          h(
            'div',
            { class: 'row' },
            h('button', {
              type: 'button', class: 'pill-btn primary', id: 'apps-recommended', 'data-fid': 'recommended', disabled: scanning || !ids.length,
              onclick: () => commit(applyRecommended(perms()), { announce: L('apps.recommendedDone'), audit: { app: '', on: true, desc: 'Allow recommended', loc: { key: 'apps.log.recommended', params: {} } } }),
            }, L('apps.recommended')),
            h('button', { type: 'button', class: 'pill-btn', id: 'apps-choose', 'data-fid': 'choose', onclick: () => { firstRun = false; render(); } }, L('apps.choose')),
          ),
          h('p', { class: 'hint small', text: L('apps.recommendedHint') }),
        )
        : null,
      ids.map(practiceRow),
    );

    const realKeys = Object.keys(p.real);
    const real = h(
      'section',
      { class: 'apps-sec', 'aria-label': L('apps.real.title') },
      h('div', { class: 'sec-head' }, h('h3', { text: L('apps.real.title') }), firstRun && !skipChips ? null : h('button', { type: 'button', class: 'pill-btn', id: 'apps-add', 'aria-expanded': String(adding), 'data-fid': 'add', onclick: () => { adding = !adding; render(); } }, L('apps.real.add'))),
      h('p', { class: 'hint small', text: L('apps.real.hint') }),
      firstRun && !skipChips ? chips() : null,
      adding ? addPanel() : null,
      realKeys.map(realRow),
      h(
        'label',
        { class: 'check unlisted' },
        h('input', {
          type: 'checkbox', id: 'apps-unlisted', 'data-fid': 'unlisted',
          onchange: (e) => commit(setAllowUnlisted(perms(), e.target.checked), { announce: L('apps.announce.unlisted', { state: stateWord(e.target.checked) }), audit: { app: '', on: e.target.checked, desc: `Unlisted apps ${e.target.checked ? 'allowed' : 'not allowed'}`, loc: { key: e.target.checked ? 'apps.log.unlistedOn' : 'apps.log.unlistedOff', params: {} } } }),
        }),
        h('span', { text: ` ${L('apps.real.unlisted')}` }),
      ),
    );
    real.querySelector('#apps-unlisted').checked = !!p.allowUnlisted;

    const activity = h(
      'section',
      { class: 'apps-sec', 'aria-label': L('apps.activity.title') },
      h('div', { class: 'sec-head' }, h('h3', { text: L('apps.activity.title') }), h('button', { type: 'button', class: 'pill-btn', id: 'apps-clear-activity', 'data-fid': 'clear', onclick: () => { ctx.audit.clear(); render(); } }, L('apps.activity.clear'))),
      activityList('', 50),
    );

    const revoke = h('button', {
      type: 'button', class: `pill-btn danger${revokeArmed ? ' armed' : ''}`, id: 'apps-revoke', 'data-fid': 'revoke',
      onclick: () => {
        if (!revokeArmed) {
          revokeArmed = true;
          clearTimeout(revokeTimer);
          revokeTimer = setTimeout(() => { revokeArmed = false; render(); }, 4000);
          render();
          return;
        }
        clearTimeout(revokeTimer);
        revokeArmed = false;
        ctx.revokeAll();
        announce(L('apps.revoked'));
        render();
      },
    }, L(revokeArmed ? 'apps.revoke.confirm' : 'apps.revoke'));

    ctx.body.replaceChildren(...[
      h('p', { class: 'hint', text: L('apps.intro') }),
      migrated ? h('p', { class: 'hint note', text: L('apps.migrated') }) : null,
      device,
      practice,
      real,
      activity,
      h('div', { class: 'apps-foot' }, revoke),
    ].filter(Boolean));
    ctx.dialog.scrollTop = scrollTop;
    if (activeFid) ctx.body.querySelector(`[data-fid="${CSS.escape(activeFid)}"]`)?.focus({ preventScroll: true });
  }

  async function doScan(initial) {
    if (scanning) return;
    scanning = true;
    scanText = '';
    render();
    await new Promise((r) => setTimeout(r, reduceMotion() ? 0 : 600));
    const before = Object.keys(perms().practice);
    const ids = ctx.scanIds();
    const next = reconcile(perms(), ids);
    const added = ids.filter((id) => !before.includes(id));
    scanText = initial || !before.length
      ? L('apps.found.all', { count: ids.length })
      : added.length
        ? L('apps.found.new', { count: added.length, names: fmtList(added.map(appLabel), 'unit', 'short') })
        : L('apps.found.none', { count: ids.length });
    scanning = false;
    commit(next, { silent: true });
    render();
  }

  ctx.doneBtn.addEventListener('click', () => ctx.dialog.close());
  ctx.stopBtn.addEventListener('click', () => { ctx.stop(); render(); });
  ctx.dialog.addEventListener('close', () => {
    clearTimeout(revokeTimer);
    revokeArmed = false;
    // The "New" badge goes away once the panel has been seen.
    const p = perms();
    if (Object.values(p.practice).some((a) => a.isNew)) {
      const q = { ...p, practice: Object.fromEntries(Object.entries(p.practice).map(([k, v]) => [k, { ...v, isNew: false }])) };
      commit(q, { silent: true });
    }
    ctx.onClose({ firstRun });
    firstRun = false;
    invoker?.focus?.({ preventScroll: true });
  });

  return {
    /** Opens the panel. opts: {app, firstRun, migrated, invoker}. */
    open(opts = {}) {
      firstRun = !!opts.firstRun;
      migrated = !!opts.migrated;
      skipChips = false;
      adding = false;
      invoker = opts.invoker || document.activeElement;
      if (opts.app) expanded.add(opts.app);
      render();
      if (!ctx.dialog.open) ctx.dialog.showModal();
      ctx.title.focus({ preventScroll: true });
      if (!perms().scannedAt) doScan(true);
      if (opts.app) (document.getElementById(`app-row-${opts.app}`) || document.getElementById(`real-row-${String(opts.app).slice(5)}`))?.scrollIntoView?.({ block: 'nearest' });
    },
    render() { if (ctx.dialog.open) render(); },
    isOpen: () => ctx.dialog.open,
  };
}
