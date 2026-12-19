// The Apps & permissions panel. Thin DOM wiring over permissions.js: it is
// built with createElement and textContent only (no innerHTML), applies every
// change immediately, and has no Save button.

import { PRACTICE_APPS, APP_CAPS, CAPS, REAL_CATALOG, DEVICE_SWITCHES, SENSITIVE_NOTE, appName } from './apps.js';
import { reconcile, setApp, setCap, applyRecommended, addRealApp, removeRealApp, setRealApp, setRealCap, setDevice, setAllowUnlisted } from './permissions.js';

const INTRO =
  'Updraft is a web app. Browsers do not let a web app see or control the other apps on your phone, so there is nothing there for it to scan. ' +
  'It can act only on the practice phone below. For your real apps, you choose which ones you want help with, and Updraft explains screenshots you share from them. It never taps them.';

const OUTCOME = { ran: 'Ran', failed: 'Failed', planned: 'Planned', refused: 'Refused', declined: 'You declined', contained: 'Contained', granted: 'Turned on', revoked: 'Turned off' };
const ASK_WORD = { send: 'send', call: 'call', delete: 'delete', pay: 'payment', camera: 'photo', microphone: 'voice recording' };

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
  if (s < 45) return 'just now';
  if (s < 3600) return `${Math.max(1, Math.round(s / 60))} min ago`;
  if (s < 86400) return `${Math.round(s / 3600)} h ago`;
  return `${Math.round(s / 86400)} d ago`;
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
      h('span', { class: 'sw-text', 'aria-hidden': 'true', text: on ? 'On' : 'Off' }),
    );
  }

  function activityList(app, limit, key) {
    const items = ctx.audit.list({ app, limit });
    if (!items.length) return h('p', { class: 'hint small', text: 'Nothing yet.' });
    return h(
      'ul',
      { class: 'activity' },
      items.map((e) => h('li', {}, h('span', { class: 'act-when', text: ago(e.t) }), ' ', h('span', { class: `act-out ${e.outcome}`, text: `${OUTCOME[e.outcome] || e.outcome}:` }), ' ', e.desc || e.verb || '')),
      key ? null : null,
    );
  }

  function capRow(id, c, st) {
    const name = appName(id);
    const cap = CAPS[c];
    return h(
      'div',
      { class: 'cap-row' },
      h(
        'div',
        { class: 'cap-text' },
        h('span', { class: 'cap-label', text: cap.label }),
        cap.confirms ? h('span', { class: 'ask-tag', text: 'asks every time' }) : null,
        h('small', { text: cap.desc }),
        st.enabled ? null : h('small', { class: 'cap-hint', text: `Turn ${name} on first.` }),
      ),
      sw({
        label: `${name}: ${cap.label}`, on: st.caps[c], disabled: !st.enabled, fid: `cap-${id}-${c}`,
        onToggle: (on) => {
          const word = ASK_WORD[c];
          commit(setCap(perms(), id, c, on), {
            announce: `${name}: ${cap.label} turned ${on ? 'on' : 'off'}.${on && word ? ` Updraft will still ask before every ${word}.` : ''}`,
            audit: { app: id, on, desc: `${name}: ${cap.label} turned ${on ? 'on' : 'off'}` },
          });
        },
      }),
    );
  }

  function practiceRow(id) {
    const p = perms();
    const st = p.practice[id];
    const def = PRACTICE_APPS.find((a) => a.id === id);
    const name = def.name;
    const open = expanded.has(id);
    const on = APP_CAPS[id].filter((c) => st.caps[c]).map((c) => CAPS[c].label);
    const summary = st.enabled ? on.join(', ') || 'No actions' : 'Off';
    return h(
      'div',
      { class: `app-block${st.enabled ? ' enabled' : ''}`, id: `app-row-${id}` },
      h(
        'div',
        { class: 'app-row' },
        h('span', { class: `app-ico app-${id}`, 'aria-hidden': 'true', text: def.icon }),
        h('div', { class: 'app-main' }, h('b', { text: name }), st.isNew ? h('span', { class: 'new-badge', text: 'New' }) : null, h('small', { text: summary })),
        sw({
          label: name, on: st.enabled, fid: `app-${id}`,
          onToggle: (next) => commit(setApp(perms(), id, next), {
            announce: `${name} turned ${next ? 'on' : 'off'}.${next ? ' Only its everyday permissions are on.' : ' Its permissions were cleared.'}`,
            audit: { app: id, on: next, desc: `${name} turned ${next ? 'on' : 'off'}` },
          }),
        }),
        h('button', {
          type: 'button', class: 'expander', 'aria-expanded': String(open), 'aria-controls': `caps-${id}`, 'aria-label': `${name} permissions`, 'data-fid': `exp-${id}`,
          onclick: () => { if (expanded.has(id)) expanded.delete(id); else expanded.add(id); render(); },
        }, open ? '▴' : '▾'),
      ),
      h(
        'div',
        { class: 'caps', id: `caps-${id}`, role: 'group', 'aria-label': `${name} permissions`, hidden: !open },
        APP_CAPS[id].map((c) => capRow(id, c, st)),
        h('h4', { text: 'Recent activity' }),
        activityList(id, showAll.has(id) ? 50 : 5),
        h('button', { type: 'button', class: 'link-btn', 'data-fid': `all-${id}`, onclick: () => { if (showAll.has(id)) showAll.delete(id); else showAll.add(id); render(); } }, showAll.has(id) ? 'Show fewer' : 'Show all'),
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
        h('div', { class: 'app-main' }, h('b', { text: r.name }), h('small', { text: r.enabled ? 'Explain screenshots' : 'Off' })),
        sw({
          label: r.name, on: r.enabled, fid: `real-${key}`,
          onToggle: (on) => commit(setRealApp(perms(), key, on), {
            announce: `${r.name} turned ${on ? 'on' : 'off'}. Screenshots from it ${on ? 'can' : 'cannot'} be explained.`,
            audit: { app: key, on, desc: `${r.name} turned ${on ? 'on' : 'off'}` },
          }),
        }),
        h('button', {
          type: 'button', class: 'expander', 'aria-expanded': String(open), 'aria-controls': `caps-real-${key}`, 'aria-label': `${r.name} permissions`, 'data-fid': `exp-real-${key}`,
          onclick: () => { const k = `real-${key}`; if (expanded.has(k)) expanded.delete(k); else expanded.add(k); render(); },
        }, open ? '▴' : '▾'),
      ),
      cat && cat.sensitive && r.enabled ? h('p', { class: 'sens-note', role: 'note', text: SENSITIVE_NOTE }) : null,
      h(
        'div',
        { class: 'caps', id: `caps-real-${key}`, role: 'group', 'aria-label': `${r.name} permissions`, hidden: !open },
        h(
          'div',
          { class: 'cap-row' },
          h('div', { class: 'cap-text' }, h('span', { class: 'cap-label', text: 'Speak answers aloud' }), r.enabled ? null : h('small', { class: 'cap-hint', text: `Turn ${r.name} on first.` })),
          sw({
            label: `${r.name}: Speak answers aloud`, on: r.caps.speak, disabled: !r.enabled, fid: `speak-${key}`,
            onToggle: (on) => commit(setRealCap(perms(), key, 'speak', on), { announce: `${r.name}: speak answers aloud turned ${on ? 'on' : 'off'}.`, audit: { app: key, on, desc: `${r.name}: Speak answers aloud turned ${on ? 'on' : 'off'}` } }),
          }),
        ),
        h('p', { class: 'hint small', text: 'Not available: tap, type, send, pay. A web app cannot control other apps.' }),
        h('button', {
          type: 'button', class: 'pill-btn', 'data-fid': `remove-${key}`,
          onclick: () => commit(removeRealApp(perms(), key), { announce: `${r.name} removed from your list.`, audit: { app: key, on: false, desc: `${r.name} removed` } }),
        }, 'Remove from list'),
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
      const sec = h('div', { class: 'add-group', 'data-group': g }, h('h4', { text: g }));
      for (const c of items) {
        const checked = !!p.real[c.id];
        sec.append(h(
          'label',
          { class: 'add-item', hidden: !!q && !c.name.toLowerCase().includes(q) },
          h('input', {
            type: 'checkbox', checked: checked ? '' : null, 'data-fid': `add-${c.id}`,
            onchange: (e) => {
              if (e.target.checked) commit(addRealApp(perms(), c.name, c.id), { announce: `${c.name} added.`, audit: { app: c.id, on: true, desc: `${c.name} added` } });
              else commit(removeRealApp(perms(), c.id), { announce: `${c.name} removed.`, audit: { app: c.id, on: false, desc: `${c.name} removed` } });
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
      type: 'search', class: 'add-search', placeholder: 'Search apps', 'aria-label': 'Search apps', 'data-fid': 'add-search', maxlength: '40',
      oninput: (e) => {
        addQuery = e.target.value;
        const qq = addQuery.trim().toLowerCase();
        for (const lab of list.querySelectorAll('.add-item')) lab.hidden = !!qq && !lab.textContent.toLowerCase().includes(qq);
      },
    });
    search.value = addQuery;
    const custom = h('input', { type: 'text', maxlength: '40', placeholder: 'Another app, by name', 'aria-label': 'Another app name', 'data-fid': 'add-custom', oninput: (e) => { customName = e.target.value; } });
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
            commit(addRealApp(perms(), name), { announce: `${name} added.`, audit: { app: '', on: true, desc: `${name} added` } });
          },
        }, 'Add'),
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
          if (perms().real[c.id]) commit(removeRealApp(perms(), c.id), { announce: `${c.name} removed.`, audit: { app: c.id, on: false, desc: `${c.name} removed` } });
          else commit(addRealApp(perms(), c.name, c.id), { announce: `${c.name} added.`, audit: { app: c.id, on: true, desc: `${c.name} added` } });
        },
      }, c.name)),
      h('button', { type: 'button', class: 'link-btn', 'data-fid': 'skip-chips', onclick: () => { skipChips = true; render(); } }, 'Skip for now'),
    );
  }

  function render() {
    const p = perms();
    const activeFid = document.activeElement?.dataset?.fid;
    const scrollTop = ctx.dialog.scrollTop;
    ctx.stopBtn.hidden = !ctx.isRunning();

    const device = h(
      'section',
      { class: 'apps-sec', 'aria-label': 'Updraft itself' },
      h('h3', { text: 'Updraft itself' }),
      ['microphone', 'camera'].map((k) => h(
        'div',
        { class: 'cap-row' },
        h('div', { class: 'cap-text' }, h('span', { class: 'cap-label', text: DEVICE_SWITCHES[k].label }), h('small', { text: DEVICE_SWITCHES[k].desc })),
        sw({
          label: DEVICE_SWITCHES[k].label, on: p.device[k], fid: `device-${k}`,
          onToggle: (on) => commit(setDevice(perms(), k, on), { announce: `${DEVICE_SWITCHES[k].label} turned ${on ? 'on' : 'off'}.`, audit: { app: '', on, desc: `${DEVICE_SWITCHES[k].label} turned ${on ? 'on' : 'off'}` } }),
        }),
      )),
    );

    const ids = PRACTICE_APPS.filter((a) => p.practice[a.id]).map((a) => a.id);
    const status = scanning ? 'Scanning the practice phone…' : scanText || (p.scannedAt ? `Scanned ${ago(Date.parse(p.scannedAt) || Date.now())} · ${ids.length} apps` : '');
    const practice = h(
      'section',
      { class: 'apps-sec', 'aria-label': 'Practice phone' },
      h('div', { class: 'sec-head' }, h('h3', { text: 'Practice phone' }), h('button', { type: 'button', class: 'pill-btn', id: 'apps-scan', 'data-fid': 'scan', disabled: scanning, onclick: () => doScan(false) }, 'Scan again')),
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
              onclick: () => commit(applyRecommended(perms()), { announce: 'Recommended permissions turned on. Sending, calling, deleting, paying, camera and voice are still off.', audit: { app: '', on: true, desc: 'Allow recommended' } }),
            }, 'Allow recommended'),
            h('button', { type: 'button', class: 'pill-btn', id: 'apps-choose', 'data-fid': 'choose', onclick: () => { firstRun = false; render(); } }, "I'll choose myself"),
          ),
          h('p', { class: 'hint small', text: 'Recommended turns on all six practice apps for reading, tapping and typing. Sending, calling, deleting, paying, camera and voice stay off until you turn them on.' }),
        )
        : null,
      ids.map(practiceRow),
    );

    const realKeys = Object.keys(p.real);
    const real = h(
      'section',
      { class: 'apps-sec', 'aria-label': "My phone's apps" },
      h('div', { class: 'sec-head' }, h('h3', { text: "My phone's apps" }), firstRun && !skipChips ? null : h('button', { type: 'button', class: 'pill-btn', id: 'apps-add', 'aria-expanded': String(adding), 'data-fid': 'add', onclick: () => { adding = !adding; render(); } }, 'Add app')),
      h('p', { class: 'hint small', text: 'You tell Updraft which app a screenshot is from. It cannot check this.' }),
      firstRun && !skipChips ? chips() : null,
      adding ? addPanel() : null,
      realKeys.map(realRow),
      h(
        'label',
        { class: 'check unlisted' },
        h('input', {
          type: 'checkbox', id: 'apps-unlisted', 'data-fid': 'unlisted',
          onchange: (e) => commit(setAllowUnlisted(perms(), e.target.checked), { announce: `Screenshots from apps not in your list turned ${e.target.checked ? 'on' : 'off'}.`, audit: { app: '', on: e.target.checked, desc: `Unlisted apps ${e.target.checked ? 'allowed' : 'not allowed'}` } }),
        }),
        ' Also allow screenshots from apps not in this list',
      ),
    );
    real.querySelector('#apps-unlisted').checked = !!p.allowUnlisted;

    const activity = h(
      'section',
      { class: 'apps-sec', 'aria-label': 'Activity' },
      h('div', { class: 'sec-head' }, h('h3', { text: 'Activity' }), h('button', { type: 'button', class: 'pill-btn', id: 'apps-clear-activity', 'data-fid': 'clear', onclick: () => { ctx.audit.clear(); render(); } }, 'Clear activity')),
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
        announce('All permissions revoked.');
        render();
      },
    }, revokeArmed ? 'Tap again to revoke everything' : 'Revoke all');

    ctx.body.replaceChildren(...[
      h('p', { class: 'hint', text: INTRO }),
      migrated ? h('p', { class: 'hint note', text: 'New in this version: Updraft now needs your permission per app.' }) : null,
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
      ? `Found ${ids.length} apps.`
      : added.length
        ? `Found ${added.length} new app${added.length === 1 ? '' : 's'}: ${added.map(appName).join(', ')}. ${added.length === 1 ? 'It is' : 'They are'} off until you turn ${added.length === 1 ? 'it' : 'them'} on.`
        : `Found ${ids.length} apps. Nothing new.`;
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
