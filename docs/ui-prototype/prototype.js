const icons = {
  logs: '<rect x="5" y="3" width="14" height="18" rx="2"/><path d="M9 8h6m-6 4h6m-6 4h4"/>',
  rules: '<path d="M7 7h13M7 17h13M4 5v4m0 6v4m9-15v6m3 4v6"/><path d="M11 7h4m-1 10h4"/>',
  channels: '<path d="m22 2-7 20-4-9-9-4 20-7Zm0 0L11 13"/>',
  tasks: '<path d="m13 2-9 12h7l-1 8 10-12h-7l1-8Z"/>',
  settings: '<path d="m10 3-.6 2.5-2 .9L5.2 5l-2 3.5 1.9 1.7v3.5l-1.9 1.8 2 3.5 2.2-1.3 2 .8.6 2.5h4l.6-2.5 2-.8 2.2 1.3 2-3.5-1.9-1.8v-3.5l1.9-1.7-2-3.5-2.2 1.4-2-.9L14 3z"/><circle cx="12" cy="12" r="3"/>',
  sms: '<path d="M4 4h16a1 1 0 0 1 1 1v12H9l-5 4V4Z"/><path d="M8 8h9m-9 4h6"/>',
  call: '<path d="M8 3H4a1 1 0 0 0-1 1c0 9 8 17 17 17a1 1 0 0 0 1-1v-4l-5-2-2 2a13 13 0 0 1-6-6l2-2-2-5Z"/>',
  bell: '<path d="M18 8a6 6 0 0 0-12 0c0 7-2 8-2 8h16s-2-1-2-8m-8 12h4"/>',
  mail: '<rect x="3" y="5" width="18" height="14" rx="2"/><path d="m4 7 8 6 8-6"/>',
  hook: '<path d="M10 13a4 4 0 0 0 6 0l3-3a4 4 0 0 0-6-6l-1 1m2 6a4 4 0 0 0-6 0l-3 3a4 4 0 0 0 6 6l1-1"/>',
  clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
  battery: '<rect x="3" y="6" width="16" height="12" rx="2"/><path d="M22 10v4M7 10v4"/>',
  server: '<rect x="3" y="4" width="18" height="7" rx="2"/><rect x="3" y="13" width="18" height="7" rx="2"/><path d="M7 8h.01M7 17h.01"/>',
  client: '<rect x="3" y="4" width="18" height="13" rx="2"/><path d="M8 21h8m-4-4v4"/>',
  apps: '<rect x="4" y="4" width="6" height="6" rx="1"/><rect x="14" y="4" width="6" height="6" rx="1"/><rect x="4" y="14" width="6" height="6" rx="1"/><rect x="14" y="14" width="6" height="6" rx="1"/>',
  info: '<circle cx="12" cy="12" r="9"/><path d="M12 11v5m0-8h.01"/>',
  help: '<circle cx="12" cy="12" r="9"/><path d="M9 9a3 3 0 1 1 4 3c-1 .5-1 1-1 2m0 3h.01"/>',
  next: '<path d="m9 6 6 6-6 6"/>',
  back: '<path d="M19 12H5m7 7-7-7 7-7"/>',
  plus: '<path d="M12 5v14M5 12h14"/>',
  close: '<path d="m6 6 12 12M18 6 6 18"/>',
  search: '<circle cx="10.5" cy="10.5" r="6"/><path d="m15 15 5 5"/>'
};

const tabs = { logs: '日志', rules: '规则', channels: '通道', tasks: '任务', settings: '设置' };
const titles = { logs: '转发日志', rules: '转发规则', channels: '发送通道', tasks: '自动任务', settings: '设置' };
const types = { sms: '短信', call: '通话', bell: '应用通知' };
const records = [
  { type: 'bell', title: '企业办公', message: '有一条审批待处理', channel: '办公 Webhook', time: '09:38', ok: true },
  { type: 'sms', title: '1069 •••• 8021', message: '账单提醒：本月账单已出', channel: '备用邮箱', time: '09:31', ok: true },
  { type: 'bell', title: '快递通知', message: '包裹已到达自提点', channel: '办公 Webhook', time: '09:21', ok: false },
  { type: 'call', title: '138 •••• 0246', message: '未接来电', channel: '备用邮箱', time: '08:56', ok: true },
  { type: 'sms', title: '10086', message: '流量使用提醒', channel: '备用邮箱', time: '08:42', ok: true }
];
const lists = {
  rules: [
    { name: '企业办公通知', type: 'bell', value: '办公 Webhook', enabled: true },
    { name: '账单提醒', type: 'sms', value: '备用邮箱', enabled: true },
    { name: '未接来电提醒', type: 'call', value: '备用邮箱', enabled: false }
  ],
  channels: [
    { name: '办公 Webhook', type: 'hook', value: '', enabled: true },
    { name: '备用邮箱', type: 'mail', value: '', enabled: true },
    { name: '钉钉群机器人', type: 'channels', value: '', enabled: false }
  ],
  tasks: [
    { name: '电量过低提醒', type: 'battery', value: '推送通知', enabled: true },
    { name: '定时发送保卡短信', type: 'clock', value: '发送短信', enabled: true },
    { name: '连接 Wi-Fi 时提醒', type: 'hook', value: '推送通知', enabled: false }
  ]
};
const editor = {
  rules: { title: '规则', typeLabel: '消息类型', options: types, valueLabel: '发送通道' },
  channels: { title: '通道', typeLabel: '通道类型', options: { hook: 'Webhook', mail: '电子邮箱', channels: '钉钉群机器人' } },
  tasks: { title: '任务', typeLabel: '触发条件', options: { battery: '电量低于 20%', clock: '每天 10:00', hook: '连接 Wi-Fi' }, valueLabel: '执行动作' }
};
const toolGroups = [
  ['设备与连接', [
    ['server', '主动控制 · 服务端', '配置本机远程访问'],
    ['client', '主动控制 · 客户端', '连接另一台设备'],
    ['hook', '内网穿透 · Frpc', '配置内网穿透'],
    ['apps', '应用列表', '查看并复制包名']
  ]],
  ['支持', [['help', '使用帮助', '查看配置顺序'], ['info', '关于软件', '版本信息']]]
];
const sources = { sms: true, call: false, bell: true };
const sourceNames = { sms: '转发短信', call: '转发通话记录', bell: '转发应用通知' };
const sourceHelp = { sms: '接收短信后按规则转发', call: '按规则转发来电或通话记录', bell: '按规则转发应用通知' };
const logFilter = { type: 'all', result: 'all', query: '', searchOpen: false };
const pageScroll = {};
const screen = document.querySelector('#screen');
const navigation = document.querySelector('#navigation');
const dialog = document.querySelector('#dialog');
let activeTab = '';
let feedbackTimer;

function icon(name) {
  return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' + icons[name] + '</svg>';
}

function escapeText(value) {
  const encoded = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
  return String(value).replace(/[&<>"']/g, character => encoded[character]);
}

function button(name, label, attributes) {
  return `<button type="button" class="icon-button" aria-label="${label}" ${attributes}>${icon(name)}</button>`;
}

function rowIcon(name) {
  const color = name === 'bell' ? 'lavender' : ['call', 'battery'].includes(name) ? 'green' : '';
  return `<span class="row-icon ${color}">${icon(name)}</span>`;
}

function rowCopy(name, description) {
  return `<span class="row-copy"><b>${escapeText(name)}</b><small>${escapeText(description)}</small></span>`;
}

function uiSwitch(key, name, enabled) {
  return `<button type="button" class="switch" role="switch" aria-label="${escapeText(name)}" aria-checked="${enabled}" data-toggle="${key}"><span class="switch-track" aria-hidden="true"></span></button>`;
}

function header(title, parent) {
  const back = parent ? button('back', '返回' + tabs[parent], `data-route="${parent}"`) : '';
  const brand = parent ? '' : '<div class="brand"><img src="../../app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt=""><span>讯转</span></div>';
  return `<header class="page-header"><div>${brand}<div class="subhead">${back}<h1>${title}</h1></div></div></header>`;
}

function dashboard() {
  const succeeded = records.filter(record => record.ok).length;
  const stats = [['all', records.length, '转发总量'], ['ok', succeeded, '成功'], ['failed', records.length - succeeded, '失败']];
  return `<section class="summary"><h2>今日转发</h2><div class="stats">${stats.map(([result, count, name]) =>
    `<button data-result="${result}" aria-label="${name} ${count} 条，筛选日志" aria-pressed="${logFilter.result === result}"><strong>${count}</strong><small>${name}</small></button>`).join('')}</div></section>`;
}

function visibleRecords() {
  return records.map((record, id) => ({ ...record, id })).filter(record => {
    const matchesType = logFilter.type === 'all' || record.type === logFilter.type;
    const matchesResult = logFilter.result === 'all' || record.ok === (logFilter.result === 'ok');
    const matchesQuery = [record.title, record.message, record.channel].some(text => text.toLowerCase().includes(logFilter.query.toLowerCase()));
    return matchesType && matchesResult && matchesQuery;
  });
}

function activityRows() {
  const visible = visibleRecords();
  const result = { all: '今天', ok: '成功记录', failed: '失败记录' }[logFilter.result];
  const list = visible.map(record => `<div class="row"><button class="row-action" data-route="logs/${record.id}">${rowIcon(record.type)}
    ${rowCopy(record.title, `${record.message} · ${record.channel}`)}
    <span class="row-end"><small>${record.time}</small><span class="badge ${record.ok ? '' : 'error'}">${record.ok ? '成功' : '失败'}</span></span></button></div>`).join('');
  const empty = `<div class="empty">${icon('logs')}<b>没有匹配的日志</b><small>可以切换筛选条件或清空搜索。</small><button class="chip" data-reset>查看全部</button></div>`;
  return `<div class="section-title"><h2>${result}</h2><small aria-live="polite">${visible.length} 条记录</small></div><div class="group">${list || empty}</div>`;
}

function logsPage() {
  const chips = [['all', '全部'], ...Object.entries(types)].map(([value, label]) =>
    `<button class="chip" data-type="${value}" aria-pressed="${logFilter.type === value}">${label}</button>`).join('');
  const search = logFilter.searchOpen ? `<div class="search"><input type="search" id="query" aria-label="搜索日志" placeholder="搜索来源、内容或通道" value="${escapeText(logFilter.query)}">${button('close', '关闭搜索', 'data-search')}</div>` : '';
  return `${header(titles.logs)}<div class="content">${dashboard()}
    <div class="filters" aria-label="按消息类型筛选">${chips}${logFilter.searchOpen ? '' : button('search', '搜索日志', 'data-search')}</div>
    ${search}<section class="section-content" id="records">${activityRows()}</section></div>`;
}

function details(entries) {
  return `<div class="group"><dl>${entries.map(([label, value]) =>
    `<div><dt>${label}</dt><dd>${escapeText(value)}</dd></div>`).join('')}</dl></div>`;
}

function logDetails(record) {
  const failure = record.ok ? '' : '<p class="notice">通道请求超时。可检查发送通道的配置和网络连接。</p><button class="primary" data-route="channels">查看发送通道</button>';
  return `${header('日志详情', 'logs')}<div class="content">${details([
    ['来源', record.title], ['消息类型', types[record.type]], ['消息内容', record.message],
    ['发送通道', record.channel], ['时间', record.time], ['转发状态', record.ok ? '成功' : '失败']
  ])}${failure}</div>`;
}

function listPage(key) {
  const entries = lists[key];
  const enabled = entries.filter(item => item.enabled).length;
  const counts = `${enabled} 项已启用 · 共 ${entries.length} 项`;
  const summaries = { rules: '匹配消息后，发送到指定通道', channels: '管理接收转发消息的目的地', tasks: '满足条件时，自动执行动作' };
  const rows = entries.map((item, index) => {
    const description = [editor[key].options[item.type], item.value].filter(Boolean).join(key === 'channels' ? ' · ' : ' → ');
    return `<div class="row"><button class="row-action" data-edit="${key}/${index}">${rowIcon(item.type)}${rowCopy(item.name, description)}</button>
      ${uiSwitch(key + '/' + index, item.name, item.enabled)}</div>`;
  }).join('');
  return `${header(titles[key])}<div class="content list-content">
    <section class="mini-summary">${icon(key)}<div><b>${counts}</b><small>${summaries[key]}</small></div></section>
    <div class="group">${rows}</div><div class="page-action"><button class="primary" data-edit="${key}">${icon('plus')}新建${editor[key].title}</button></div></div>`;
}

function settingsPage() {
  const rows = Object.keys(sources).map(type => `<div class="row">${rowIcon(type)}
    <span class="static-copy">${rowCopy(sourceNames[type], sourceHelp[type])}</span>
    ${uiSwitch('source/' + type, sourceNames[type], sources[type])}</div>`).join('');
  const tools = toolGroups.map(([title, items]) => `<section class="section-content"><h2>${title}</h2><div class="group">${items.map(([id, name, subtitle]) =>
    `<div class="row"><button class="row-action" data-route="settings/${id}">${rowIcon(id)}${rowCopy(name, subtitle)}${icon('next')}</button></div>`).join('')}</div></section>`).join('');
  return `${header(titles.settings)}<div class="content"><section class="section-content"><h2>转发设置</h2><div class="group">${rows}</div></section>${tools}</div>`;
}

function toolPage(tool) {
  const item = toolGroups.flatMap(([, entries]) => entries).find(([key]) => key === tool);
  if (!item) return settingsPage();
  const previews = {
    server: [['服务状态', '未启动'], ['监听端口', '5000'], ['开机启动', '关闭']],
    client: [['连接状态', '未连接'], ['服务地址', '未配置'], ['安全措施', '未配置']],
    hook: [['服务状态', '未启动'], ['配置文件', '未选择']],
    apps: [['企业办公', 'com.example.work'], ['快递通知', 'com.example.delivery']],
    help: [['开启转发', '设置 → 转发设置'], ['配置发送目标', '通道 → 新建通道'], ['设置匹配条件', '规则 → 新建规则'], ['查看结果', '日志 → 转发日志']],
    info: [['应用名称', '讯转'], ['原型内容', '安卓主导航与主要页面']]
  };
  return `${header(item[1], 'settings')}<div class="content">${details(previews[tool])}<p class="secondary">离线演示 · ${item[2]}</p></div>`;
}

function route() {
  const [key, child] = location.hash.slice(1).split('/');
  const tab = Object.hasOwn(tabs, key) ? key : 'logs';
  const recordId = child && /^\d+$/.test(child) ? Number(child) : -1;
  if (tab === 'logs' && records[recordId]) return [tab, child, logDetails(records[recordId])];
  if (tab === 'settings' && toolGroups.some(([, entries]) => entries.some(([id]) => id === child))) return [tab, child, toolPage(child)];
  const renderPage = { logs: logsPage, settings: settingsPage }[tab];
  return [tab, '', renderPage ? renderPage() : listPage(tab)];
}

function render(resetScroll = false) {
  const [tab, child, content] = route();
  screen.innerHTML = content;
  navigation.innerHTML = Object.entries(tabs).map(([id, label]) => `<button data-route="${id}" ${id === tab ? 'aria-current="page"' : ''}><span>${icon(id)}</span>${label}</button>`).join('');
  navigation.hidden = Boolean(child);
  if (resetScroll) screen.scrollTop = child ? 0 : pageScroll[tab] || 0;
  activeTab = child ? '' : tab;
  if (tab === 'logs' && !child) {
    screen.querySelector('#query')?.addEventListener('input', event => {
      logFilter.query = event.target.value.trim();
      screen.querySelector('#records').innerHTML = activityRows();
    });
  }
}

function navigate(path) {
  if (activeTab) pageScroll[activeTab] = screen.scrollTop;
  if (location.hash !== '#' + path) location.hash = path;
}

function notify(message) {
  const feedback = document.querySelector('#feedback');
  feedback.textContent = message;
  clearTimeout(feedbackTimer);
  feedbackTimer = setTimeout(() => { feedback.textContent = ''; }, 2200);
}

function openEditor(target) {
  const [key, index] = target.split('/');
  const spec = editor[key];
  const item = lists[key][index];
  const options = Object.entries(spec.options).map(([value, label]) =>
    `<option value="${value}" ${value === item?.type ? 'selected' : ''}>${label}</option>`).join('');
  const values = key === 'rules' ? lists.channels.map(channel => channel.name) : ['推送通知', '发送短信', '清理日志'];
  if (item?.value && !values.includes(item.value)) values.unshift(item.value);
  const valueOptions = values.map(value => `<option ${value === item?.value ? 'selected' : ''}>${escapeText(value)}</option>`).join('');
  dialog.innerHTML = `<div class="dialog-header"><h2 id="dialog-title">${item ? '编辑' : '新建'}${spec.title}</h2>${button('close', '关闭编辑', 'data-close')}</div>
    <form><div class="field-list"><label>名称<input name="name" required maxlength="32" value="${escapeText(item?.name ?? '')}" placeholder="输入名称"></label>
    <label>${spec.typeLabel}<select name="type">${options}</select></label>
    ${spec.valueLabel ? `<label>${spec.valueLabel}<select name="value">${valueOptions}</select></label>` : '<small>离线原型只保存通道名称和类型。</small>'}</div>
    <div class="dialog-actions"><button class="primary" type="submit">保存${spec.title}</button></div></form>`;
  dialog.querySelector('form').addEventListener('submit', event => {
    event.preventDefault();
    const data = new FormData(event.target);
    const name = data.get('name').trim();
    if (!name) { event.target.elements.name.focus(); return; }
    const updated = { name, type: data.get('type'), value: data.get('value') ?? '', enabled: item?.enabled ?? true };
    if (item) {
      lists[key][index] = updated;
      if (key === 'channels') lists.rules.filter(rule => rule.value === item.name).forEach(rule => { rule.value = name; });
    } else {
      lists[key].push(updated);
    }
    dialog.close();
    render();
    screen.querySelector(`[data-edit="${key}/${item ? index : lists[key].length - 1}"]`)?.focus();
    notify(spec.title + '已保存');
  });
  dialog.showModal();
}

document.addEventListener('click', event => {
  const control = event.target.closest('button');
  if (!control) return;
  const action = control.dataset;
  if (action.route) navigate(action.route);
  if (action.edit) openEditor(action.edit);
  if ('close' in action) dialog.close();
  if (action.type || action.result) {
    if (action.type) logFilter.type = action.type;
    if (action.result) logFilter.result = logFilter.result === action.result ? 'all' : action.result;
    render();
    screen.querySelector(action.type ? `[data-type="${action.type}"]` : `[data-result="${action.result}"]`)?.focus({ preventScroll: true });
  }
  if ('search' in action) {
    logFilter.searchOpen = !logFilter.searchOpen;
    if (!logFilter.searchOpen) logFilter.query = '';
    render();
    screen.querySelector(logFilter.searchOpen ? '#query' : '[data-search]')?.focus();
  }
  if ('reset' in action) {
    Object.assign(logFilter, { type: 'all', result: 'all', query: '', searchOpen: false });
    render();
    screen.querySelector('[data-type="all"]')?.focus();
  }
  if (action.toggle) {
    const [key, index] = action.toggle.split('/');
    const enabled = control.getAttribute('aria-checked') !== 'true';
    if (key === 'source') sources[index] = enabled;
    else lists[key][index].enabled = enabled;
    render();
    screen.querySelector(`[data-toggle="${action.toggle}"]`)?.focus({ preventScroll: true });
    notify(enabled ? '已启用' : '已停用');
  }
});
window.addEventListener('hashchange', () => {
  if (activeTab) pageScroll[activeTab] = screen.scrollTop;
  render(true);
  screen.focus({ preventScroll: true });
});
render(true);
