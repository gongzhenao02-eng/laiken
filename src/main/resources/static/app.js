'use strict';

const byId = id => document.getElementById(id);
const source = byId('source');
const review = byId('review');
const text = byId('text');
const picker = byId('picker');
const drop = byId('drop');
const preview = byId('preview');
const select = byId('order');
const submit = byId('submit');
const attachments = [];
let config;
let pending;
let draft;
let dirty = false;
let active = 0;

function node(tag, content, className) {
  const el = document.createElement(tag);
  if (content != null) el.textContent = content;
  if (className) el.className = className;
  return el;
}

function button(label, onClick, className) {
  const el = node('button', label, className);
  el.type = 'button';
  el.addEventListener('click', onClick);
  return el;
}

async function init() {
  const mode = byId('mode');
  try {
    const res = await fetch('/health', { cache: 'no-store' });
    if (!res.ok) throw new Error();
    config = await res.json();
    const live = config.mode === 'live';
    const demo = config.mode === 'demo';
    byId('auth').hidden = !config.authRequired;
    byId('template').hidden = !demo;
    mode.className = config.mode;
    mode.textContent = live ? '在线模型' : demo ? '本地演示' : '待配置';
    byId('hint').textContent = live
      ? '文字、图片和表格内容将发送给外部模型。请仅提交已获授权的订单信息。'
      : demo
        ? '本地演示支持示例格式的文字和标准 Excel（商品、数量、单位、单价）。手写单和微信截图需启用在线模型。'
        : '请先在服务器配置识别模式、服务令牌和模型参数，然后刷新页面。';
    submit.disabled = !(live || demo);
  } catch {
    mode.textContent = '服务离线';
    byId('hint').textContent = '无法读取服务状态，请检查连接后刷新。';
  }
}

function error(message = '') {
  byId('error').textContent = message;
}

function updateCount() {
  byId('count').textContent = text.value.length.toLocaleString('en-US') + ' / 10,000 字';
}

function renderFiles() {
  const list = byId('files');
  list.replaceChildren();
  attachments.forEach(({ file, url }, i) => {
    const row = node('div', null, 'file');
    let label = node('div', null, 'file-source');
    if (url) {
      label = button(null, () => {
        preview.querySelector('img').src = url;
        preview.showModal();
      }, 'file-source');
      const image = node('img');
      image.alt = '预览';
      image.src = url;
      label.append(image);
    }
    label.append(node('span', file.name));
    row.append(label, button('移除', () => {
      if (url) URL.revokeObjectURL(url);
      attachments.splice(i, 1);
      renderFiles();
      error();
    }, 'remove'));
    list.append(row);
  });
}

function clearFiles() {
  preview.close();
  preview.querySelector('img').removeAttribute('src');
  for (const { url } of attachments) if (url) URL.revokeObjectURL(url);
  attachments.length = 0;
  renderFiles();
}

function addFiles(files) {
  const all = attachments.map(a => a.file).concat(Array.from(files));
  const sheets = all.filter(f => /\.xlsx?$/i.test(f.name));
  const mib = 1024 ** 2;
  if (all.some(f => !/\.(xlsx?|png|jpe?g)$/i.test(f.name))) return error('仅支持 JPG、PNG、XLS、XLSX 文件。');
  if (all.length > 4 || (sheets.length && all.length !== 1)) return error('请选择最多 4 张图片或 1 份 Excel，不可混合上传。');
  if (all.some(f => !f.size || f.size > 8 * mib) || all.reduce((s, f) => s + f.size, 0) > 16 * mib) {
    return error('不能上传空文件。单个文件上限 8 MiB，合计上限 16 MiB。');
  }
  for (const file of files) attachments.push({ file, url: sheets.length ? null : URL.createObjectURL(file) });
  renderFiles();
  error();
}

text.addEventListener('input', updateCount);
drop.addEventListener('click', () => picker.click());
picker.addEventListener('change', () => {
  addFiles(picker.files);
  picker.value = '';
});
document.addEventListener('paste', event => {
  if (pending || !event.clipboardData?.files.length) return;
  event.preventDefault();
  addFiles(event.clipboardData.files);
});
document.addEventListener('dragover', event => {
  if (!event.dataTransfer.types.includes('Files')) return;
  event.preventDefault();
  drop.classList.toggle('drag', !pending);
});
document.addEventListener('dragleave', event => {
  if (!event.relatedTarget) drop.classList.remove('drag');
});
document.addEventListener('drop', event => {
  drop.classList.remove('drag');
  if (!event.dataTransfer.files.length) return;
  event.preventDefault();
  if (!pending) addFiles(event.dataTransfer.files);
});
byId('example').addEventListener('click', () => {
  if ((text.value || attachments.length) && !confirm('用示例替换原文和附件？')) return;
  clearFiles();
  text.value = '客户：示例门店\n地址：示例路1号\n苹果 2 箱 35\n香蕉 3 斤 4.5';
  updateCount();
  error();
  text.focus();
});

// Edit the draft in memory. Never insert model output or filenames as HTML.
function field(record, key, title, numeric = false, wide = false) {
  const label = node('label', title, wide ? 'wide' : '');
  const input = node(wide && key === 'notes' ? 'textarea' : 'input');
  input.autocomplete = 'off';
  input.placeholder = '待核对';
  input.value = record[key] ?? '';
  if (numeric) input.inputMode = 'decimal';
  else input.maxLength = 1000;
  input.addEventListener('input', () => {
    dirty = true;
    byId('notice').textContent = '';
    const value = input.value.trim();
    if (numeric) {
      const invalid = value && (!/^\d{1,12}(\.\d{1,6})?$/.test(value) || value.replace('.', '').length > 15);
      input.setCustomValidity(invalid ? '请填写非负数，整数最多 12 位，小数最多 6 位，共不超过 15 位。' : '');
      if (invalid) return;
    }
    record[key] = value ? (numeric ? Number(value) : value) : null;
    if (key === 'customerName') updateOption(active);
  });
  label.append(input);
  return label;
}

function updateOption(i) {
  const name = draft.orders[i].customerName || '客户待确认';
  select.options[i].textContent = (i + 1) + ' / ' + draft.orders.length + ' · ' + name;
}

function valid() {
  const invalid = review.querySelector(':invalid');
  if (invalid) invalid.reportValidity();
  return !invalid;
}

function renderItems() {
  const list = byId('items');
  const items = draft.orders[active].items;
  byId('item-title').textContent = '商品明细（' + items.length + '）';
  list.replaceChildren();
  items.forEach((item, i) => {
    const row = node('div', null, 'item');
    const info = node('div', null, 'wide between');
    info.append(node('small', '依据 · ' + (item.evidence || '待人工核对')), button('删除此行', () => {
      if (!valid() || !confirm('确定删除第 ' + (i + 1) + ' 行商品？')) return;
      items.splice(i, 1);
      dirty = true;
      renderItems();
    }, 'remove'));
    row.append(field(item, 'name', (i + 1) + '. 商品'), field(item, 'specification', '规格'),
      field(item, 'quantity', '数量', true), field(item, 'unit', '单位'),
      field(item, 'unitPrice', '单价', true), field(item, 'amount', '金额', true), info);
    list.append(row);
  });
}

function renderOrder() {
  const order = draft.orders[active];
  byId('fields').replaceChildren(
    field(order, 'customerName', '客户'), field(order, 'phone', '联系电话'),
    field(order, 'orderNumber', '订单号'), field(order, 'deliveryTime', '配送时间'),
    field(order, 'address', '配送地址', false, true), field(order, 'notes', '备注', false, true));
  renderItems();
  byId('total').replaceChildren(field(order, 'totalAmount', '订单总额', true));
}

select.addEventListener('change', () => {
  if (!valid()) {
    select.selectedIndex = active;
    return;
  }
  active = select.selectedIndex;
  renderOrder();
});
byId('add').addEventListener('click', () => {
  if (!valid()) return;
  draft.orders[active].items.push({
    name: null, specification: null, quantity: null, unit: null, unitPrice: null, amount: null, evidence: null
  });
  dirty = true;
  renderItems();
  byId('items').lastElementChild.querySelector('input').focus();
});

function showDraft(result) {
  draft = result;
  dirty = false;
  active = 0;
  byId('notice').textContent = '';
  byId('empty').hidden = !!draft;
  byId('actions').hidden = byId('results').hidden = !draft;
  byId('request').textContent = draft ? '请求 ID · ' + draft.requestId : '';
  byId('warnings').replaceChildren(...(draft?.warnings ?? []).map(warning => node('li', warning)));
  select.replaceChildren();
  if (draft) {
    draft.orders.forEach((_, i) => {
      select.append(node('option'));
      updateOption(i);
    });
    renderOrder();
  } else {
    for (const id of ['fields', 'items', 'total']) byId(id).replaceChildren();
  }
}

function setBusy(busy) {
  source.inert = busy;
  submit.textContent = busy ? '正在识别…' : '开始识别';
  byId('state').textContent = busy ? '正在提取订单信息…' : '等待识别';
}

source.addEventListener('submit', async event => {
  event.preventDefault();
  if (pending || submit.disabled) return;
  const token = byId('token').value.trim();
  if (!text.value.trim() && !attachments.length) return error('请输入文字或选择附件。');
  if (text.value.length > 10000) return error('原文超过 10,000 字，请分批识别。');
  if (config.mode === 'demo' && attachments.some(a => a.url)) return error('本地演示不支持图片，请移除图片或启用在线模型。');
  if (config.authRequired && !token) return error('请输入本服务的访问令牌。');
  if (dirty && !confirm('重新识别将清除对草稿的修改，是否继续？')) return;
  const data = new FormData();
  if (text.value.trim()) data.append('text', text.value.trim());
  attachments.forEach(a => data.append('files', a.file));
  const controller = new AbortController();
  pending = controller;
  showDraft(null);
  setBusy(true);
  error();
  try {
    const res = await fetch('/api/v1/orders/recognize', {
      method: 'POST', body: data, signal: controller.signal, redirect: 'error',
      headers: config.authRequired ? { Authorization: 'Bearer ' + token } : {}
    });
    const result = await res.json();
    if (pending !== controller) return;
    if (!res.ok) return error((result.message || '识别失败') + (result.requestId ? ' · ' + result.requestId : ''));
    if (!result.orders?.length) return error(result.warnings?.join(' ') || '未识别到订单，请补充原文。');
    showDraft(result);
    if (matchMedia('(max-width: 860px)').matches) review.scrollIntoView();
  } catch {
    if (pending === controller) error('无法获取识别结果，请检查连接和服务配置。');
  } finally {
    if (pending === controller) {
      pending = null;
      setBusy(false);
    }
  }
});

byId('copy').addEventListener('click', async () => {
  if (!valid()) return;
  const current = draft;
  try {
    await navigator.clipboard.writeText(JSON.stringify(current, null, 2));
    if (current === draft) byId('notice').textContent = '已复制全部订单草稿，请注意剪贴板隐私。';
  } catch {
    if (current === draft) byId('notice').textContent = '浏览器未允许复制，请使用导出功能。';
  }
});
byId('download').addEventListener('click', () => {
  if (!valid()) return;
  const link = node('a');
  link.download = 'orders-' + Date.now() + '.json';
  link.href = URL.createObjectURL(new Blob([JSON.stringify(draft, null, 2)], { type: 'application/json' }));
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 1000);
});

function clearAll() {
  pending?.abort();
  pending = null;
  setBusy(false);
  source.reset();
  clearFiles();
  updateCount();
  showDraft(null);
  error();
}

byId('clear').addEventListener('click', clearAll);
window.addEventListener('pagehide', clearAll);
init();
