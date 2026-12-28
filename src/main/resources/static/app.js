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
let exported = false;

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
    byId('try').hidden = !demo || config.authRequired;
    if (demo) {
      text.placeholder = '演示格式，每行一件商品\n客户：示例门店\n苹果 2 箱 35\n香蕉 3 斤 4.5';
    }
    mode.className = config.mode;
    mode.textContent = live ? '在线模型' : demo ? '本地演示' : '待配置';
    byId('hint').textContent = live
      ? '文字、图片和表格内容将发送给外部模型。请仅提交已获授权的订单信息。'
      : demo
        ? '本地可试「苹果2箱，香蕉3斤，苹果改成5箱」和标准 Excel。手写单及微信截图需启用在线模型。'
        : '请先在服务器配置识别模式、服务令牌和模型参数，然后刷新页面。';
    submit.disabled = !(live || demo);
  } catch {
    mode.textContent = '服务离线';
    byId('hint').textContent = '无法读取服务状态，请检查连接后刷新。';
  }
}

function error(message = '') {
  byId('error').textContent = message;
  if (message && draft && pending) byId('error').textContent += ' 已保留上一次草稿。';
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
      markStale();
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
  if (pending || !files.length) return;
  const all = attachments.map(a => a.file).concat(Array.from(files));
  const sheets = all.filter(f => /\.xlsx?$/i.test(f.name));
  const mib = 1024 ** 2;
  if (all.some(f => !/\.(xlsx?|png|jpe?g)$/i.test(f.name))) return error('仅支持 JPG、PNG、XLS、XLSX 文件。');
  if (all.length > 4 || (sheets.length && all.length !== 1)) return error('请选择最多 4 张图片或 1 份 Excel，不可混合上传。');
  if (all.some(f => !f.size || f.size > 8 * mib) || all.reduce((s, f) => s + f.size, 0) > 16 * mib) {
    return error('不能上传空文件。单个文件上限 8 MiB，合计上限 16 MiB。');
  }
  for (const file of files) attachments.push({ file, url: sheets.length ? null : URL.createObjectURL(file) });
  markStale();
  renderFiles();
  error();
}

function markStale() {
  if (draft) byId('stale').hidden = false;
}

text.addEventListener('input', () => {
  markStale();
  updateCount();
  error();
});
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
function fillExample() {
  if ((text.value || attachments.length) && !confirm('用示例替换当前文字和附件？')) return false;
  clearFiles();
  text.value = '客户：春山生鲜店\n订单号：LK-0018\n地址：示例路 18 号\n送货时间：明天下午\n苹果 2 箱 35\n香蕉 3 斤 4.5';
  updateCount();
  error();
  markStale();
  text.focus();
  return true;
}

byId('example').addEventListener('click', fillExample);
byId('try').addEventListener('click', () => {
  if (!pending && fillExample()) source.requestSubmit();
});

function phase(current) {
  for (let i = 1; i <= 3; i++) {
    const step = byId('phase' + i);
    if (i === current) step.setAttribute('aria-current', 'step');
    else step.removeAttribute('aria-current');
  }
}

// Server values and filenames are always inserted as text, never HTML.
function currentOrder() {
  return draft.orders[active];
}

function updateOption(i) {
  select.options[i].textContent = (i + 1) + ' / ' + draft.orders.length + ' · '
    + (draft.orders[i].customerName || '客户待确认');
}

function valid() {
  const invalid = review.querySelector(':invalid');
  if (invalid) invalid.reportValidity();
  return !invalid;
}

function edited() {
  dirty = true;
  exported = false;
  phase(2);
  byId('notice').textContent = '';
  byId('status').textContent = '已修订 · 待复核';
}

function field(record, key, title, numeric = false, half = false, onChange = null) {
  const label = node('label', title, half ? 'half' : '');
  const input = node(key === 'notes' ? 'textarea' : 'input');
  input.autocomplete = 'off';
  input.placeholder = '待核对';
  input.value = record[key] ?? '';
  if (numeric) input.inputMode = 'decimal';
  else input.maxLength = 1000;
  input.addEventListener('input', () => {
    edited();
    const value = input.value.trim();
    if (numeric) {
      const invalid = value && (!/^\d{1,12}(\.\d{1,6})?$/.test(value) || value.replace('.', '').length > 15);
      input.setCustomValidity(invalid ? '请输入非负数，整数最多 12 位，小数最多 6 位，合计最多 15 位。' : '');
      if (invalid) return refreshChecks();
    }
    const next = value ? (numeric ? Number(value) : value) : null;
    if (next !== record[key]) {
      record[key] = next;
      if (onChange) onChange();
      if (key === 'customerName') updateOption(active);
    }
    refreshChecks();
  });
  label.append(input);
  return label;
}

// Fixed-point arithmetic keeps calculations consistent with BigDecimal HALF_UP.
// Estimates never populate missing values from the original document.
const SCALE = 1000000n;
function fixed(value) {
  const [whole, fraction = ''] = String(value).replace(/^-/, '').split('.');
  const n = BigInt(whole) * SCALE + BigInt(fraction.padEnd(6, '0'));
  return value < 0 ? -n : n;
}

function subtotal(qty, price) {
  const product = fixed(qty) * fixed(price);
  const cents = ((product < 0n ? -product : product) + 5000000000n) / 10000000000n;
  return cents * (product < 0n ? -10000n : 10000n);
}

function currency(value) {
  const n = value < 0n ? -value : value;
  const fraction = String(n % SCALE).padStart(6, '0').replace(/0+$/, '').padEnd(2, '0');
  return (value < 0n ? '−¥ ' : '¥ ') + (n / SCALE).toLocaleString('zh-CN') + '.' + fraction;
}

function audit(order) {
  const issues = [];
  let sum = 0n, estimated = false, complete = order.items.length > 0;
  if (!order.customerName?.trim()) issues.push('缺少客户名称。');
  if (!order.items.length) issues.push('这张订单没有商品明细。');
  if (order.totalAmount < 0) issues.push('订单总额为负数。');
  order.items.forEach((item, i) => {
    const line = '第 ' + (i + 1) + ' 行';
    if (!item.name?.trim() || !item.unit?.trim() || !(item.quantity > 0)) {
      issues.push(line + '需补充商品、单位或有效数量。');
    }
    if (item.amount < 0 || item.unitPrice < 0) issues.push(line + '有负金额。');
    if (!item.skuId) issues.push(line + '暂未确定 SKU。');
    if (!item.evidence?.trim()) issues.push(line + '缺少原文依据。');
    const calc = item.quantity != null && item.unitPrice != null ? subtotal(item.quantity, item.unitPrice) : null;
    if (item.amount != null) {
      sum += fixed(item.amount);
      if (calc !== null && calc !== fixed(item.amount)) {
        issues.push(line + '数量 × 单价为 ' + currency(calc) + '，与金额不符。');
      }
    } else if (calc !== null) {
      sum += calc;
      estimated = true;
    } else {
      complete = false;
    }
  });
  if (complete && order.totalAmount != null && fixed(order.totalAmount) !== sum) {
    issues.push((estimated ? '估算合计' : '明细合计') + '与订单总额不符，请核对运费和折扣。');
  }
  return { issues, sum, complete, estimated };
}

function refreshChecks() {
  const order = currentOrder();
  const { issues, sum, complete, estimated } = audit(order);
  const selected = order.items.filter(item => item.skuId).length;
  byId('match-count').textContent = '已有 SKU ' + selected + ' / ' + order.items.length;
  const invalid = review.querySelector(':invalid');
  if (invalid) issues.unshift('请先修正标红的数字。');
  byId('sum-label').textContent = !complete || invalid ? '明细合计' : estimated ? '估算合计 · 缺失行按数量 × 单价' : '明细合计';
  byId('sum').textContent = !complete || invalid ? '暂无法计算' : currency(sum);
  const check = byId('check');
  check.className = issues.length ? 'warn' : 'ok';
  if (!issues.length) {
    check.textContent = '当前未发现字段或金额冲突，仍需核对原单与 SKU。';
    return;
  }
  const list = node('ul');
  for (const msg of issues) list.append(node('li', msg));
  check.replaceChildren(node('strong', '本单实时核对 · ' + issues.length + ' 项待确认'), list);
}

function renderSku(box, item, index) {
  const match = draft.matches[active][index];
  const candidates = match.candidates ?? [];
  const status = item.skuId ? item.skuSource === 'MANUAL' ? '人工选择' : '目录匹配'
    : ({AMBIGUOUS:'待选 SKU',UNMATCHED:'未匹配',NO_CATALOG:'无目录',EDITED:'待重新匹配'})[match.status] || '未选择';
  box.replaceChildren(node('span', status, 'chip ' + (item.skuId ? 'ok' : 'warn')));
  if (candidates.length) {
    const choice = node('select');
    choice.setAttribute('aria-label', '第 ' + (index + 1) + ' 行 SKU');
    choice.append(new Option('选择 SKU · ' + candidates.length + ' 个候选', ''));
    for (const c of candidates) {
      const title = [c.skuId, c.name, c.specification, c.unit].filter(Boolean).join(' · ');
      const option = new Option(title, c.skuId);
      // No silent changes of packaging or units.
      if (item.unit && c.unit && item.unit.trim().toLowerCase() !== c.unit.trim().toLowerCase()) {
        option.disabled = true;
        option.textContent += '（单位不同）';
      }
      choice.add(option);
    }
    choice.value = item.skuId ?? '';
    choice.title = choice.selectedOptions[0]?.textContent || '';
    const change = id => {
      const candidate = candidates.find(c => c.skuId === id);
      if (candidate && item.specification && item.specification !== candidate.specification
          && !confirm('候选规格与明细文字不同。保留原始规格并选择编码 ' + id + '？')) {
        choice.value = item.skuId ?? '';
        return;
      }
      item.skuId = id || null;
      item.skuSource = id ? 'MANUAL' : null;
      edited();
      renderSku(box, item, index);
      refreshChecks();
      box.querySelector('select')?.focus();
    };
    choice.addEventListener('change', () => change(choice.value));
    box.append(choice);
    if (item.skuId) box.append(button('清除编码', () => change(null)));
  } else if (item.skuId) {
    box.append(node('span', item.skuId), button('清除编码', () => {
      item.skuId = item.skuSource = null;
      edited();
      renderSku(box, item, index);
      refreshChecks();
    }));
  }
  let reason = match.reason;
  if (item.skuSource === 'MANUAL') reason = '保留原始品名和规格，导出时另附所选编码。';
  else if (item.skuId) reason = '';
  else if (match.status === 'MATCHED') reason = '已清除目录推荐，请重新选择或保持空白。';
  if (reason) box.append(node('small', reason));
}

function renderItems() {
  const list = byId('items');
  const items = currentOrder().items;
  byId('item-title').textContent = '商品明细（' + items.length + '）';
  list.replaceChildren();
  items.forEach((item, i) => {
    const row = node('div', null, 'item');
    const sku = node('div', null, 'wide sku');
    const invalidate = () => {
      item.skuId = item.skuSource = null;
      draft.matches[active][i] = {status:'EDITED',skuId:null,candidates:[],reason:'商品信息有变，原候选已清除。修正录入资料后可重新识别。'};
      renderSku(sku, item, i);
    };
    const info = node('div', null, 'wide between');
    info.append(node('small', '依据 · ' + (item.evidence || '手动补录或无原文依据')), button('删除此行', () => {
      if (!confirm('确定删除第 ' + (i + 1) + ' 行商品？')) return;
      const invalidElsewhere = [...review.querySelectorAll(':invalid')].find(input => !row.contains(input));
      if (invalidElsewhere) return invalidElsewhere.reportValidity();
      items.splice(i, 1);
      draft.matches[active].splice(i, 1);
      edited();
      renderItems();
    }, 'remove'));
    renderSku(sku, item, i);
    row.append(field(item, 'name', (i + 1) + '. 商品', false, false, invalidate),
      field(item, 'specification', '规格', false, false, invalidate), field(item, 'quantity', '数量', true),
      field(item, 'unit', '单位', false, false, invalidate), field(item, 'unitPrice', '单价 / 元', true),
      field(item, 'amount', '金额 / 元', true), sku, info);
    list.append(row);
  });
  refreshChecks();
}

function renderOrder() {
  const order = currentOrder();
  select.replaceChildren();
  draft.orders.forEach((_, i) => {
    select.append(node('option'));
    updateOption(i);
  });
  select.selectedIndex = active;
  byId('fields').replaceChildren(
    field(order, 'customerName', '客户'), field(order, 'phone', '联系电话'),
    field(order, 'orderNumber', '订单号'), field(order, 'deliveryTime', '配送时间'),
    field(order, 'address', '配送地址', false, true), field(order, 'notes', '备注', false, true));
  byId('total').replaceChildren(field(order, 'totalAmount', '订单总额 / 元', true));
  renderItems();
}

select.addEventListener('change', () => {
  if (!valid()) {
    select.selectedIndex = active;
    return;
  }
  active = select.selectedIndex;
  renderOrder();
});

function totalRows() {
  return draft.orders.reduce((n, order) => n + order.items.length, 0);
}

function emptyLine() {
  return {name:null,specification:null,quantity:null,unit:null,unitPrice:null,amount:null,evidence:null,skuId:null,skuSource:null};
}

function emptyMatch() {
  return {status:'UNMATCHED',skuId:null,candidates:[],reason:'手工新增的商品未绑定目录。'};
}

byId('add').addEventListener('click', () => {
  if (!valid()) return;
  if (totalRows() >= 500) return error('最多 500 行商品，请分批处理。');
  currentOrder().items.push(emptyLine());
  draft.matches[active].push(emptyMatch());
  edited();
  renderItems();
  byId('items').lastElementChild.querySelector('input').focus();
});

byId('add-order').addEventListener('click', () => {
  if (!valid()) return;
  if (draft.orders.length >= 50 || totalRows() >= 500) return error('最多 50 单、合计 500 行商品。');
  draft.orders.push({customerName:null,phone:null,orderNumber:null,deliveryTime:null,address:null,notes:null,
    items:[emptyLine()],totalAmount:null});
  draft.matches.push([emptyMatch()]);
  active = draft.orders.length - 1;
  edited();
  renderOrder();
  byId('fields').querySelector('input').focus();
});

byId('remove-order').addEventListener('click', () => {
  if (!confirm('确定删除第 ' + (active + 1) + ' 张订单和全部明细？')) return;
  draft.orders.splice(active, 1);
  draft.matches.splice(active, 1);
  if (!draft.orders.length) return showDraft(null);
  active = Math.min(active, draft.orders.length - 1);
  edited();
  renderOrder();
});

function showDraft(result) {
  draft = result;
  dirty = false;
  exported = false;
  active = 0;
  phase(draft ? 2 : 1);
  byId('notice').textContent = '';
  byId('stale').hidden = true;
  byId('empty').hidden = !!draft;
  byId('actions').hidden = byId('results').hidden = byId('status').hidden = !draft;
  byId('request').textContent = draft ? '请求 ID · ' + draft.requestId : '';
  byId('warnings').replaceChildren();
  if (draft) {
    draft.requiresReview = true;
    const warnings = draft.warnings ?? [];
    byId('initial').hidden = !warnings.length;
    byId('initial').open = true;
    byId('warning-count').textContent = '初次识别提示 · ' + warnings.length + ' 条（修改后保留）';
    byId('warnings').append(...warnings.map(w => node('li', w)));
    byId('status').textContent = '待复核';
    draft.matches = draft.orders.map((order, n) => order.items.map((item, i) => {
      const match = draft.matches?.[n]?.[i] ?? {status:'NO_CATALOG',skuId:null,candidates:[],reason:'未提供目录匹配结果。'};
      item.skuId = match.status === 'MATCHED' ? match.skuId ?? null : null;
      item.skuSource = item.skuId ? 'CATALOG' : null;
      return match;
    }));
    renderOrder();
  } else {
    for (const id of ['fields', 'items', 'total', 'order', 'check']) byId(id).replaceChildren();
  }
}

function setBusy(busy) {
  source.inert = busy;
  byId('try').disabled = busy;
  byId('results').inert = busy;
  byId('actions').inert = busy;
  submit.textContent = busy ? '正在识别…' : '开始识别';
  byId('state').textContent = busy ? '正在提取订单信息…' : '等待识别';
}

function mayDiscard() {
  return !dirty || exported || confirm('当前修订还没有导出，确定放弃修改？');
}

source.addEventListener('submit', async event => {
  event.preventDefault();
  if (pending || submit.disabled) return;
  const token = byId('token').value.trim();
  if (!text.value.trim() && !attachments.length) return error('请输入文字或选择附件。');
  if (text.value.length > 10000) return error('原文超过 10,000 字，请分批识别。');
  if (config.mode === 'demo' && attachments.some(a => a.url)) return error('本地模式无法识别图片，请移除图片或启用在线模型。');
  if (config.mode === 'demo' && attachments.length && text.value.trim()) return error('本地模式需单独提交 Excel，请先清空文字。');
  if (config.authRequired && !token) return error('请输入本服务的访问令牌。');
  if (!mayDiscard()) return;
  const data = new FormData();
  if (text.value.trim()) data.append('text', text.value.trim());
  attachments.forEach(a => data.append('files', a.file));
  const controller = new AbortController();
  pending = controller;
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

function snapshot() {
  if (pending || !draft || !valid()) return null;
  if (!byId('stale').hidden && !confirm('录入资料已变化。仍然导出上一次识别的草稿？')) return null;
  const checks = draft.orders.map((order, i) => ({orderIndex:i + 1, issues:audit(order).issues}));
  // matches retains catalog suggestions. Only items[].skuId reflects the operator's final choice.
  const reviewInfo = {state:'PENDING_REVIEW', edited:dirty, checks};
  return JSON.stringify({...draft, requiresReview:true, review:reviewInfo}, null, 2);
}

byId('copy').addEventListener('click', async () => {
  const content = snapshot();
  if (!content) return;
  const current = draft;
  try {
    await navigator.clipboard.writeText(content);
    if (current === draft) byId('notice').textContent = '已复制全部订单草稿，请注意剪贴板隐私。';
  } catch {
    if (current === draft) byId('notice').textContent = '浏览器未允许复制，请使用导出功能。';
  }
});

byId('download').addEventListener('click', () => {
  const content = snapshot();
  if (!content) return;
  const link = node('a');
  link.download = 'orders-' + Date.now() + '.json';
  link.href = URL.createObjectURL(new Blob([content], {type:'application/json'}));
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 1000);
  exported = true;
  phase(3);
  byId('notice').textContent = '已发起 ' + draft.orders.length + ' 单草稿下载，请核对文件。尚未发送到 ERP。';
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

byId('clear').addEventListener('click', () => {
  if (pending && !confirm('停止等待并清空页面？后台处理可能仍在继续。')) return;
  if (mayDiscard()) clearAll();
});
window.addEventListener('beforeunload', event => {
  if (dirty && !exported) {
    event.preventDefault();
    event.returnValue = '';
  }
});
window.addEventListener('pagehide', clearAll);
init();
