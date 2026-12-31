'use strict';
const $ = id => document.getElementById(id);
function h(tag, attrs, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (k === 'class') e.className = v; else if (k.startsWith('on')) e[k] = v; else if (v === true) e.setAttribute(k, ''); else if (v !== false && v != null) e.setAttribute(k, v);
  }
  for (const c of kids.flat()) e.append(c instanceof Node ? c : document.createTextNode(String(c ?? '')));
  return e;
}
let S = null, delays = {}, toastTimer;
function toast(m) { const t = $('toast'); t.textContent = m; t.style.display = 'block'; clearTimeout(toastTimer); toastTimer = setTimeout(() => t.style.display = 'none', 4500); }
async function api(method, path, body) {
  const r = await fetch(path, { method, headers: { 'X-FF': '1', 'Content-Type': 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await r.text(); let j = null; try { j = JSON.parse(text); } catch {}
  if (!r.ok) throw new Error((j && j.error) || text || ('错误 ' + r.status));
  return j;
}
async function act(f) { try { await f(); } catch (e) { toast(e.message); } }
const fmtBytes = n => { for (const u of ['B', 'KB', 'MB', 'GB']) { if (n < 1024) return n.toFixed(1) + u; n /= 1024; } return n.toFixed(1) + 'TB'; };
const delayText = ms => ms === -2 ? '被拒绝' : ms < 0 ? '不通' : ms + 'ms';

async function load() { S = await api('GET', '/api/state'); S.subs = S.subs || []; S.nodes = S.nodes || []; render(); }
function render() {
  const st = S.status, sel = S.nodes.find(n => n.id === (st.running ? st.nodeId : S.settings.selected));
  $('dot').className = 'dot' + (st.running ? ' on' : '');
  $('stat').textContent = st.running ? '已连接' : '未连接';
  $('detail').textContent = st.running ? `${sel ? sel.name : ''} · 127.0.0.1:${st.port} · 系统代理：${{ on: '已设置', off: '未设置', unsupported: '本机不支持' }[st.systemProxy]} · ↓${fmtBytes(st.down)} ↑${fmtBytes(st.up)}` : (sel ? '已选：' + sel.name : '先选一个节点');
  $('msg').textContent = st.error || '';
  $('go').disabled = !sel; $('off').disabled = !st.running;
  $('count').textContent = `（${S.nodes.length}）`;
  $('ver').textContent = S.version;
  const nb = $('nodes'); nb.replaceChildren();
  for (const n of S.nodes) {
    nb.append(h('tr', {},
      h('td', {}, h('input', { type: 'radio', name: 'sel', style: 'width:auto', checked: n.id === S.settings.selected, onchange: () => act(async () => { await api('PUT', '/api/settings', { selected: n.id }); await load(); }) })),
      h('td', {}, n.name, n.edited ? h('span', { class: 'tag' }, ' 已改') : ''),
      h('td', {}, h('span', { class: 'tag' }, n.protocol)),
      h('td', { class: 'mut' }, n.server ? `${n.server}:${n.port}` : ''),
      h('td', {}, n.id in delays ? delayText(delays[n.id]) : ''),
      h('td', {}, h('button', { onclick: () => act(async () => { await api('POST', '/api/start', { node: n.id }); await load(); }) }, '连接'), ' ', h('button', { onclick: () => testNodes([n.id]) }, '测'), ' ', h('button', { onclick: () => editNode(n.id) }, '编辑'), ' ', h('button', { class: 'bad', onclick: () => act(async () => { if (confirm('删除节点 ' + n.name + '？')) { await api('DELETE', '/api/nodes/' + n.id); await load(); } }) }, '删'))));
  }
  const sb = $('subs'); sb.replaceChildren();
  for (const s of S.subs) {
    const quota = s.total > 0 ? ` · 已用 ${fmtBytes(Math.max(s.used, 0))}/${fmtBytes(s.total)}` : '';
    sb.append(h('tr', {}, h('td', {}, s.name), h('td', { class: 'mut' }, s.url + (s.updated ? ' · 更新于 ' + new Date(s.updated * 1000).toLocaleString() : '') + quota),
      h('td', {}, h('button', { class: 'bad', onclick: () => act(async () => { if (confirm('删除订阅 ' + s.name + '？改过的节点会保留。')) { await api('DELETE', '/api/subs/' + s.id); await load(); } }) }, '删'))));
  }
  renderSettings();
}
const SET = [['port', '本地代理端口', 'number'], ['web', '网页监听地址', 'text'], ['bypassChina', '中国大陆网站直连', 'bool'], ['systemProxy', '连接时设置 GNOME 系统代理', 'bool'],
  ['remoteDNS', 'DNS：境外域名（经节点）', 'text', 'remote'], ['directDNS', 'DNS：大陆域名（直连）', 'text', 'direct'], ['bootstrapDNS', 'DNS：解析节点域名', 'text', 'bootstrap'],
  ['probeURLs', '测速地址（逗号分隔，https）', 'list'], ['userAgent', '拉订阅的 User-Agent', 'text']];
function renderSettings() {
  const g = $('settings'); g.replaceChildren();
  for (const [k, label, type, dk] of SET) {
    const v = S.settings[k]; let el;
    if (type === 'bool') el = h('input', { type: 'checkbox', id: 's_' + k, style: 'width:auto', checked: !!v });
    else el = h('input', { id: 's_' + k, type: type === 'number' ? 'number' : 'text', value: type === 'list' ? v.join(',') : v ?? '', placeholder: dk ? S.defaults.dns[dk] : '' });
    g.append(h('label', { for: 's_' + k }, label), el);
  }
}
$('saveSet').onclick = () => act(async () => {
  const out = {};
  for (const [k, , type] of SET) { const el = $('s_' + k); out[k] = type === 'bool' ? el.checked : type === 'number' ? Number(el.value) : type === 'list' ? el.value.split(',').map(x => x.trim()).filter(Boolean) : el.value.trim(); }
  await api('PUT', '/api/settings', out); toast('已保存'); await load();
});
$('go').onclick = () => act(async () => { await api('POST', '/api/start', {}); await load(); });
$('off').onclick = () => act(async () => { await api('POST', '/api/stop'); await load(); });
async function testNodes(ids) { toast('测速中，请稍等…'); await act(async () => { Object.assign(delays, await api('POST', '/api/delays', { nodes: ids })); render(); toast('测速完成'); }); }
$('testAll').onclick = () => testNodes([]);
$('addSub').onclick = () => act(async () => { const r = await api('POST', '/api/subs', { url: $('subUrl').value, name: $('subName').value }); $('subUrl').value = ''; toast(`导入 ${r.added} 个节点，跳过 ${r.skipped} 个`); await load(); });
$('refSub').onclick = () => act(async () => { const r = await api('POST', '/api/subs/refresh'); toast(`新增 ${r.added}，保留改过的 ${r.kept}，跳过 ${r.skipped}` + (r.failed.length ? '；失败：' + r.failed.join('；') : '')); await load(); });

// ---- 弹窗：节点逐项编辑、手动添加、粘贴导入 ----
const dlg = $('dlg');
function openDialog(...kids) { dlg.replaceChildren(...kids); if (!dlg.open) dlg.showModal(); }
const closeBtn = () => h('button', { onclick: () => dlg.close() }, '取消');

// 一格一格的表单：rows 里每项 {key, value, type, orig}，改过的才会提交。
function fieldRow(f, grid, state) {
  const readonly = f.key === 'type';
  let el;
  if (f.type === 'bool') el = h('select', { disabled: readonly }, h('option', { value: '' }, ''), h('option', { value: 'true' }, 'true'), h('option', { value: 'false' }, 'false'));
  else el = h('input', { value: f.value, placeholder: f.hint || '', disabled: readonly, type: 'text', autocomplete: 'off' });
  if (f.type === 'bool') el.value = f.value;
  state.push({ key: f.key, el, orig: f.value, readonly });
  grid.append(h('label', {}, f.key, f.type === 'list' ? '（逗号分隔）' : ''), el);
}
function collect(state) {
  const set = {};
  for (const r of state) if (!r.readonly && r.el.value.trim() !== r.orig) set[r.key] = r.el.value.trim();
  return set;
}
function addExtra(grid, state) {
  const k = h('input', { placeholder: '字段名，例如 ws-opts.path', style: 'grid-column:1' }), v = h('input', { placeholder: '值' });
  grid.append(k, v);
  state.push({ get key() { return k.value.trim(); }, el: v, orig: '', readonly: false, extra: k });
}
const EXTRA_HINTS = ['ws-opts.path', 'ws-opts.headers.Host', 'grpc-opts.grpc-service-name', 'reality-opts.public-key', 'reality-opts.short-id', 'xhttp-opts.path', 'xhttp-opts.host', 'h2-opts.host', 'h2-opts.path'];

function editNode(id) {
  act(async () => {
    const n = await api('GET', '/api/nodes/' + id);
    const state = [], grid = h('div', { class: 'grid' });
    const name = h('input', { value: n.name });
    grid.append(h('label', {}, '名称'), name);
    for (const f of n.fields) fieldRow(f, grid, state);
    if (n.known.length) grid.append(h('div', { class: 'mut', style: 'grid-column:1/3;margin-top:6px' }, '下面是这种协议还可以填的字段，空着就是没设置：'));
    for (const k of n.known) fieldRow({ key: k, value: '', type: 'string' }, grid, state);
    grid.append(h('div', { class: 'mut', style: 'grid-column:1/3;margin-top:6px' }, '需要别的字段，在下面新增一行（层级用点号，例如 ' + EXTRA_HINTS.slice(0, 3).join('、') + '）：'));
    addExtra(grid, state);
    const more = h('button', { onclick: () => addExtra(grid, state) }, '再加一行');
    const save = h('button', { class: 'pri', onclick: () => act(async () => {
      const set = {};
      for (const r of state) { const key = r.key; if (!key || r.readonly) continue; const val = r.el.value.trim(); if (val !== r.orig) set[key] = val; }
      await api('PUT', '/api/nodes/' + id, { name: name.value, fields: set }); dlg.close(); toast('已保存'); await load();
    }) }, '保存');
    const reset = n.sub ? h('button', { onclick: () => act(async () => { await api('POST', '/api/nodes/' + id + '/reset'); dlg.close(); toast('已还原为订阅里的样子'); await load(); }) }, '还原为订阅原样') : '';
    openDialog(h('h2', {}, '编辑节点：' + n.protocol), h('div', { class: 'mut' }, '改动保存前会让内核检查一遍，通不过不会保存。留空保存 = 删除这个字段。'), grid, h('div', { class: 'row', style: 'margin-top:12px' }, save, more, reset, closeBtn()));
  });
}

async function newNode() {
  const list = await api('GET', '/api/protocols');
  const sel = h('select', {}, list.map(p => h('option', { value: p.type }, p.name)));
  const body = h('div', {});
  let state = [], name;
  const draw = () => {
    const p = list.find(x => x.type === sel.value); state = [];
    const grid = h('div', { class: 'grid' }); name = h('input', { placeholder: '名称' });
    grid.append(h('label', {}, '名称'), name);
    for (const k of p.keys) fieldRow({ key: k, value: '', type: 'string' }, grid, state);
    addExtra(grid, state); body.replaceChildren(grid);
  };
  sel.onchange = draw; draw();
  const ok = h('button', { class: 'pri', onclick: () => act(async () => {
    const set = {}; for (const r of state) { if (r.key && r.el.value.trim()) set[r.key] = r.el.value.trim(); }
    await api('POST', '/api/nodes', { protocol: sel.value, name: name.value, fields: set }); dlg.close(); toast('已添加'); await load();
  }) }, '添加');
  openDialog(h('h2', {}, '手动添加节点'), h('div', { class: 'row' }, h('span', {}, '协议'), sel), body, h('div', { class: 'row', style: 'margin-top:12px' }, ok, closeBtn()));
}
$('newNode').onclick = () => act(newNode);
$('pasteBtn').onclick = () => {
  const t = h('textarea', { rows: 10, placeholder: '粘贴订阅内容、节点链接（vless://、ss:// 等，每行一个）或 Clash / sing-box 配置' });
  openDialog(h('h2', {}, '粘贴导入'), t, h('div', { class: 'row', style: 'margin-top:12px' }, h('button', { class: 'pri', onclick: () => act(async () => { const r = await api('POST', '/api/import', { body: t.value }); dlg.close(); toast(`导入 ${r.added} 个节点，跳过 ${r.skipped} 个`); await load(); }) }, '导入'), closeBtn()));
};
act(load); setInterval(() => { if (!dlg.open) act(load); }, 5000);
