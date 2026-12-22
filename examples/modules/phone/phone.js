'use strict';
const api = window.tellev;
const el = id => document.getElementById(id);
const statusLine = text => { el('status').textContent = text; };
const phone = (action, params = {}) => api.call('host.wechat', {action, ...params});
const resource = (action, params) => api.call('host.resources', {action, ...params});
const id = prefix => prefix + '-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2,9);
let doc, selected = '', operation;
const chat = () => doc.data.chats.find(c => c.type === 'single' && c.contactId === selected);
const person = () => doc.data.contacts.find(c => c.id === selected);
function handleError(error) {
  if (error.code === 'NO_SESSION' || error.code === 'STALE_SESSION') {
    selected = '';
    doc = null;
    el('home').hidden = el('detail').hidden = el('charge').hidden = true;
    el('text').value = el('nickname').value = '';
    el('begin').hidden = false;
    statusLine(error.code === 'NO_SESSION' ? '请先在聊天页打开一个对话，再回来刷新。' : '会话已切换，请刷新后继续。');
  } else if (error.code === 'CONFLICT') statusLine('微信记录已在其他页面更新。请刷新后重试，原记录未被覆盖。');
  else statusLine('未完成。请检查权限和微信开关，或刷新后重试。' + error.message);
}
function on(button, fn) {
  button.onclick = async () => {
    button.disabled = true;
    try { await fn(); }
    catch (error) {
      handleError(error);
    } finally { button.disabled = false; }
  };
}
async function edit(patch) {
  doc = await phone('update', {sessionId:doc.sessionId, revision:doc.revision, patch});
  render();
}
async function avatar(box, user) {
  box.textContent = Array.from(user.nickname || '友')[0];
  if (!user.id || !doc || !box.isConnected) return;
  let ref;
  const key = user.id;
  box.dataset.user = key;
  try {
    ref = await phone('media.read', {kind:'avatar', contactId:key, sessionId:doc.sessionId});
    if (ref.size > 1024 * 1024) return;
    const file = await resource('read', {handle:ref.handle, limit:1024 * 1024});
    if (box.isConnected && box.dataset.user === key) {
      const img = document.createElement('img');
      img.src = 'data:' + file.mime + ';base64,' + file.base64;
      img.alt = '头像';
      box.replaceChildren(img);
    }
  } catch (_) { /* A missing or unshared avatar falls back to a letter. */ }
  finally { if (ref) await resource('release',{handle:ref.handle}).catch(()=>{}); }
}
function render() {
  if (!doc) return;
  el('charge').hidden = true;
  const user = person();
  el('detail').hidden = !user;
  el('home').hidden = !!user;
  if (user) {
    el('who').textContent = user.remark || user.nickname;
    avatar(el('icon'), user);
    const pane = el('messages');
    const messages = (chat() || {}).messages || [];
    pane.replaceChildren();
    for (const message of messages.slice(-100)) {
      const bubble = document.createElement('div');
      bubble.className = 'bubble' + (message.senderId === 'me' ? ' me' : '');
      bubble.textContent = message.text || message.declare || '[' + message.type + ']';
      pane.append(bubble);
    }
    if (!messages.length) pane.textContent = '还没有消息。';
    pane.scrollTop = pane.scrollHeight;
    statusLine('当前聊天 · 最近 ' + Math.min(100,messages.length) + ' 条');
  } else {
    const list = el('people');
    list.replaceChildren();
    for (const u of doc.data.contacts) {
      const item = document.createElement('button');
      item.className = 'contact';
      const icon = document.createElement('div');
      icon.className = 'avatar';
      const body = document.createElement('div');
      body.className = 'body';
      const name = document.createElement('b');
      const preview = document.createElement('span');
      name.textContent = u.remark || u.nickname;
      const c = doc.data.chats.find(c => c.type === 'single' && c.contactId === u.id);
      preview.textContent = c && c.messages.length ? c.messages[c.messages.length-1].text : '开始聊天';
      body.append(name,preview);
      item.append(icon,body);
      list.append(item);
      if (list.children.length <= 20) avatar(icon,u); else icon.textContent = (u.nickname || '友').slice(0,1);
      on(item, () => { selected = u.id; render(); });
    }
    if (!list.childElementCount) {
      const empty = document.createElement('div');
      empty.id = 'empty';
      empty.textContent = '本次会话还没有联系人。可以先添加一位。';
      list.append(empty);
    }
    statusLine(doc.data.contacts.length + ' 位联系人 · ' + doc.data.chats.length + ' 个聊天 · ' + doc.data.moments.length + ' 条动态');
  }
}
async function refresh() {
  const next = await phone('read');
  if (doc && doc.sessionId !== next.sessionId) {
    selected = '';
    el('text').value = el('nickname').value = '';
  }
  el('begin').hidden = true;
  doc = next;
  render();
}
on(el('reload'), refresh);
on(el('sync'), async () => {
  doc = await phone('sync', {sessionId:doc.sessionId});
  render();
  statusLine('已同步当前故事中的微信记录。');
});
on(el('begin'), () => api.ui.openHostRoute('chat'));
on(el('manage'), () => api.ui.openHostRoute('plugins'));
on(el('full'), () => api.call('host.panel', {route:'wechat'}));
on(el('back'), () => { selected = ''; el('text').value = ''; render(); });
on(el('toggle'), () => { el('addForm').hidden = !el('addForm').hidden; });
on(el('add'), async () => {
  const nickname = el('nickname').value.trim();
  if (!nickname || !doc) return statusLine('先读取会话并填写昵称。');
  await edit({contacts:[...doc.data.contacts,{id:id('friend'), nickname}]});
  el('nickname').value = '';
  el('addForm').hidden = true;
});
on(el('send'), async () => {
  const text = el('text').value.trim();
  if (!text) return;
  const c = chat() || {id:id('chat'), type:'single', contactId:selected, messages:[]};
  const message = {id:id('msg'), senderId:'me', type:'text', text, createdAtMillis:doc.data.nowMillis || Date.now()};
  const next = {...c, messages:[...c.messages, message]};
  const chats = chat() ? doc.data.chats.map(row => row.id === c.id ? next : row) : [...doc.data.chats,next];
  await edit({chats});
  el('text').value = '';
});
for (const kind of ['reply','portrait']) on(el(kind), () => {
  if (kind === 'reply' && !chat()) return statusLine('请先写入一条消息。');
  operation = kind;
  el('charge').hidden = false;
  el('hint').textContent = (kind === 'reply' ? '将发送聊天上下文给所选模型。' : '将发送联系人昵称给所选图片服务。') + '在线服务可能收费。';
});
on(el('cancel'), () => { el('charge').hidden = true; });
on(el('accept'), async () => {
  const base = {sessionId:doc.sessionId, revision:doc.revision};
  const contactId = selected;
  el('charge').hidden = true;
  if (operation === 'reply') doc = await phone('reply', {...base, chatId:chat().id});
  else {
    const image = await api.call('image.generate', {prompt:person().nickname, mediaType:'image'});
    doc = await phone('avatar.set', {...base, contactId, handle:image.resourceHandle});
  }
  render();
});
refresh().catch(handleError);
