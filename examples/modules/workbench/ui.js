'use strict';
const api = window.tellev;
const el = id => document.getElementById(id);
const say = message => { el('notice').textContent = message; };
const creation = (action, fields = {}) => api.call('host.creation', {action, ...fields});
const settings = (action, fields = {}) => api.call('host.settings', {action, ...fields});
let draft, dirty = false, publishing;
function run(fn) {
  return async function () {
    this.disabled = true;
    try { await fn(); }
    catch (err) {
      if (draft && err.code === 'CONFLICT') {
        publishing = null;
        el('confirm').hidden = true;
        el('conflict').hidden = false;
        say('保存冲突，原件没有被覆盖。');
        el('conflict').scrollIntoView({block:'nearest'});
      } else if (err.code === 'CANCELLED' || err.code === 'USER_DENIED') say('已取消，内容未变。');
      else say('操作未完成。请检查权限，或刷新后重试。' + err.message);
    }
    finally { this.disabled = false; }
  };
}
function bind(id, handler) { el(id).onclick = run(handler); }
function changed() { dirty = true; el('confirm').hidden = true; }
el('name').oninput = el('detail').oninput = changed;
function loadDraft(data, revision) {
  el('conflict').hidden = true;
  draft = data ? {id: data.id, revision, artifact: data.savedArtifactId} : null;
  el('mode').textContent = data ? '编辑角色' : '新建角色';
  el('name').value = data ? data.card.name : '';
  el('detail').value = data ? data.card.description : '';
  el('confirm').hidden = true;
  dirty = false;
}
async function refresh() {
  const {items} = await creation('list', {limit:200});
  const list = el('list');
  list.replaceChildren();
  for (const item of items.filter(d => d.kind === 'character')) {
    const row = document.createElement('button');
    row.className = 'pick';
    row.textContent = item.title || '未命名角色';
    row.onclick = run(async () => {
      if (dirty) return say('请先保存当前修改。');
      const result = await creation('read', {id:item.id});
      loadDraft(result.data, result.revision);
      say('已读取共享草稿。');
      window.scrollTo(0,0);
    });
    list.append(row);
  }
  if (!list.childElementCount) list.textContent = '暂时没有角色草稿。';
}
async function save(asCopy = false) {
  const card = {name:el('name').value.trim(), description:el('detail').value};
  if (!card.name) throw Error('请填写角色名。');
  const saved = draft && !asCopy
    ? await creation('update', {id:draft.id, revision:draft.revision, patch:{card}})
    : await creation('create', {kind:'character', data:{card}});
  draft = {...saved, artifact:!asCopy && draft && draft.artifact};
  el('conflict').hidden = true;
  el('confirm').hidden = true;
  dirty = false;
  el('mode').textContent = '编辑角色';
  say('已保存，可在完整创作编辑器中打开。');
  await refresh();
}
bind('new', () => {
  if (dirty) return say('请先保存当前修改。');
  loadDraft(null);
  say('正在创建一份新草稿。');
});
bind('refresh', refresh);
bind('save', save);
bind('reload', async () => {
  const result = await creation('read', {id:draft.id});
  loadDraft(result.data, result.revision);
  say('已载入最新草稿。');
});
bind('copy', async () => {
  await save(true);
  say('已将角色名和描述另存为新草稿，原件未变。');
});
bind('publish', async () => {
  if (dirty || !draft) await save();
  publishing = {id:draft.id, revision:draft.revision, kind:'character'};
  if (draft.artifact) {
    const target = await api.call('host.library', {action:'character.read', id:draft.artifact});
    publishing.artifactRevision = target.revision;
    el('question').textContent = '将更新角色库中的「' + target.data.name + '」。确认继续？';
  } else el('question').textContent = '在角色库中新建「' + el('name').value + '」？';
  el('confirm').hidden = false;
});
bind('cancel', () => { el('confirm').hidden = true; });
bind('commit', async () => {
  if (!publishing || dirty || draft.revision !== publishing.revision) throw Error('草稿已变化。');
  const result = await creation('publish', publishing);
  draft = {id:result.id, revision:result.revision, artifact:result.artifactId};
  el('confirm').hidden = true;
  say('已发布到角色库。');
});
bind('export', async () => {
  await api.call('host.files', {action:'save', name:'角色草稿.txt', text:el('name').value + '\n' + el('detail').value});
  say('已保存到所选位置。');
});
for (const [id, service, action] of [['paste','host.clipboard','read'],['voice','host.audio','recognize']]) {
  bind(id, async () => {
    const {text} = await api.call(service, {action});
    if (text) { el('detail').value += text; changed(); say('已加入描述，保存后生效。'); }
  });
}
bind('manage', () => api.ui.openHostRoute('plugins'));
for (const button of document.querySelectorAll('[data-route]')) {
  button.onclick = run(async () => { await api.call('host.panel', {route:button.dataset.route}); });
}
for (const button of document.querySelectorAll('[data-size]')) {
  button.onclick = run(async () => {
    const {value} = await settings('appearance.write', {key:'chatFontSizeSp', value:Number(button.dataset.size)});
    el('size').textContent = '已设置为 ' + value;
    say('阅读偏好已更新。');
  });
}
for (const [id, key] of [['models','provider'],['presets','preset'],['personas','persona']]) {
  bind(id, async () => {
    const result = await settings(key + '.list');
    const names = result[key+'s'].map(item => item.name || item.id);
    el('summary').textContent = names.length ? names.join(' · ') : '暂无配置。';
  });
}
async function tab(settingsOpen) {
  el('settings').hidden = !settingsOpen;
  el('draft').hidden = settingsOpen;
  el('title').textContent = settingsOpen ? '阅读与偏好' : '角色草稿';
  el('settingsTab').setAttribute('aria-selected', settingsOpen);
  el('draftTab').setAttribute('aria-selected', !settingsOpen);
  say('可在权限管理中逐项授权。');
  const rights = await api.permissions.list();
  if (!settingsOpen && rights.includes('creation.read')) await refresh();
  if (settingsOpen && rights.includes('settings.read')) {
    const data = await settings('appearance.read');
    el('size').textContent = '当前字号 ' + data.chatFontSizeSp;
  }
}
bind('draftTab', () => tab(false));
bind('settingsTab', () => tab(true));
tab((api.plugin.params.route || '').startsWith('settings')).catch(err => say(err.message));
