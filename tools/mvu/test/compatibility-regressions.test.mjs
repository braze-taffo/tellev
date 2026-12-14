import test from 'node:test';
import assert from 'node:assert/strict';
import { createHost } from './host-fixture.mjs';

const messages = () => [
  { mes: 'greeting', name: 'Alice', is_user: false, swipe_id: 0, variables: [{}] },
  { mes: 'user', name: 'Bob', is_user: true, swipe_id: 0, variables: [{}] },
  { mes: 'reply', name: 'Alice', is_user: false, swipe_id: 0, variables: [{}] },
];
const rule = (findRegex, replaceString, extra = {}) => ({ id: findRegex, scriptName: findRegex,
  findRegex, replaceString, placement: [2], markdownOnly: true, trimStrings: [], ...extra });

test('deprecated regex scope does not silently read or overwrite a character', async () => {
  const host = await createHost({ chat: messages(), card: { regexScripts: [rule('/x/g', 'y')] } });
  try {
    for (const option of [{ scope: 'global' }, { scope: 'all' }, {}, undefined, { type: 'global' }, { type: 'preset' }]) {
      assert.throws(() => host.w.getTavernRegexes(option), /does not support/);
      await assert.rejects(host.w.replaceTavernRegexes([], option), /does not support/);
    }
    assert.equal(host.savedCharacter, null);
    assert.equal((await host.w.getTavernRegexes('fixture'))[0].replaceString, 'y');
  } finally { host.close(); }
});

test('deprecated character scope filters enabled state and marks returned scope', async () => {
  const host = await createHost({ chat: messages(), card: { regexScripts: [rule('/x/g', 'y'), rule('/a/g', 'b', { disabled: true })] } });
  try {
    const enabled = host.w.getTavernRegexes({ scope: 'character', enable_state: 'enabled' });
    assert.ok(Array.isArray(enabled));
    assert.equal(enabled.length, 1); assert.equal(enabled[0].scope, 'character');
    assert.equal((await host.w.getTavernRegexes({ scope: 'character', enable_state: 'disabled' })).length, 1);
    assert.throws(() => host.w.getTavernRegexes({ scope: 'character', enable_state: 'invalid' }), /enable_state/);
    assert.throws(() => host.w.getTavernRegexes('missing'), /Character not found/);
    await assert.rejects(host.w.replaceTavernRegexes([], { scope: 'invalid' }), /Invalid regex scope/);
    await host.w.replaceTavernRegexes(enabled, { scope: 'character' });
    assert.equal(host.savedCharacter.raw.data.extensions.regex_scripts.length, 1);
  } finally { host.close(); }
});

test('display formatting returns synchronous Markdown HTML and validates upstream floor options', async () => {
  const host = await createHost({ chat: messages() });
  try {
    assert.equal(host.w.formatAsDisplayedMessage('**bold**'), '<p><strong>bold</strong></p>');
    assert.equal(typeof host.w.formatAsDisplayedMessage('text'), 'string');
    for (const message_id of ['invalid', 100, -4, 0.5, NaN]) assert.throws(() => host.w.formatAsDisplayedMessage('x', { message_id }), /message_id|Message floor/);
    assert.equal(host.w.formatAsDisplayedMessage('**bold**', { message_id: -1 }), '<p><strong>bold</strong></p>');
  } finally { host.close(); }
});

test('display formatting applies preset before character regex at the selected role and depth', async () => {
  const host = await createHost({ chat: messages(), card: { presetRegexScripts: [rule('/a/g', 'b')], regexScripts: [rule('/b/g', 'c', { maxDepth: 0 })] } });
  try {
    assert.equal(host.w.formatAsDisplayedMessage('a', { message_id: 'last_char' }), '<p>c</p>');
    assert.equal(host.w.formatAsDisplayedMessage('a', { message_id: 'last_user' }), '<p>a</p>');
    assert.equal(host.w.formatAsDisplayedMessage('a', { message_id: 0 }), '<p>b</p>');
  } finally { host.close(); }
});

test('display macros run on first bot floor and replacement fragments after captures', async () => {
  const host = await createHost({ chat: messages(), card: { regexScripts: [rule('/TOKEN/g', '{{getvar::score}}'), rule('/(\\{\\{user\\}\\})/', '$1')] } });
  try {
    host.native.stReplaceVariables = s => s.replaceAll('{{getvar::score}}', '10').replaceAll('{{user}}', 'Bob');
    assert.equal(host.w.formatAsDisplayedMessage('TOKEN'), '<p>10</p>');
    assert.equal(host.w.formatAsDisplayedMessage('{{user}}'), '<p>Bob</p>');
    assert.equal(host.w.formatAsDisplayedMessage('{{getvar::score}}', { message_id: 0 }), '<p>10</p>');
    assert.equal(host.w.formatAsDisplayedMessage('{{getvar::score}}', { message_id: 2 }), '<p>{{getvar::score}}</p>');
  } finally { host.close(); }
});

test('display fails when a selected role is missing rather than using the wrong floor', async () => {
  const host = await createHost({ chat: [messages()[0]] });
  try { assert.throws(() => host.w.formatAsDisplayedMessage('x', { message_id: 'last_user' }), /floor not found/); }
  finally { host.close(); }
  const empty = await createHost({ chat: [] });
  try { assert.throws(() => empty.w.formatAsDisplayedMessage('x'), /No chat messages/); }
  finally { empty.close(); }
});

test('display sanitizes HTML and formats speech with the locked ST Markdown options', async () => {
  const host = await createHost({ chat: messages() });
  try {
    const html = host.w.formatAsDisplayedMessage('<img src="x" onerror="bad()"><script>bad()</script>');
    assert.equal(html.includes('onerror'), false); assert.equal(html.includes('<script'), false);
    assert.equal(host.w.formatAsDisplayedMessage('「你好」'), '<p><q>「你好」</q></p>');
    assert.equal(host.w.formatAsDisplayedMessage('`"code"`'), '<p><code>"code"</code></p>');
    const highlighted = host.w.formatAsDisplayedMessage('```js\nconst x = 1;\n```');
    assert.match(highlighted, /hljs-keyword/);
    const frontend = host.w.formatAsDisplayedMessage('```html\n<html><body>frontend</body></html>\n```');
    assert.equal(frontend.includes('hljs-keyword'), false);
  } finally { host.close(); }
});

test('schema registration warns once without reading or retaining the schema', async () => {
  const host = await createHost({ chat: messages() });
  try {
    const { w, native } = host, logs = [];
    native.log = (level, message) => logs.push([level, message]);
    const schema = w.z.object({ secret: w.z.string() });
    assert.equal(w.registerVariableSchema.length, 2);
    assert.equal(w.registerVariableSchema(schema, { type: 'chat' }), undefined);
    assert.equal(w.TavernHelper.registerVariableSchema(schema, { type: 'message' }), undefined);
    assert.equal(logs.length, 1);
    assert.equal(logs[0][0], 'warn');
    assert.match(logs[0][1], /unsupported/);
    assert.doesNotMatch(logs[0][1], /secret/);
    w.replaceVariables({ x: 2 }, { type: 'chat' });
    assert.equal(w.getVariables({ type: 'chat' }).x, 2);
  } finally { host.close(); }
});

test('both character book APIs forward current and explicit names with their own return types', async () => {
  const host = await createHost({ chat: messages() });
  try {
    const { w, native } = host;
    native.stCompatStorage = (op, payload) => {
      assert.equal(op, 'getCharWorldbookNames');
      return JSON.stringify({ primary: JSON.parse(payload).name, additional: ['more'] });
    };
    for (const api of [w, w.TavernHelper]) {
      assert.equal(api.getCharWorldbookNames().primary, 'current');
      assert.equal(api.getCharWorldbookNames('other').primary, 'other');
      const result = api.getCharLorebooks();
      assert.equal(typeof result.then, 'function');
      assert.equal((await result).primary, 'current');
      assert.equal((await api.getCharLorebooks({ name: 'other' })).primary, 'other');
    }
  } finally { host.close(); }
});

test('script variables remain isolated and chat wins conflicts', async () => {
  const host = await createHost({ chat: messages(), card: { variables: { key: 'character' } } });
  try {
    const { w } = host;
    w.replaceVariables({ key: 'global' }, { type: 'global' });
    for (const id of ['A', 'B', '']) {
      const api = w.__tellevScriptApi({ id });
      api.replaceVariables({ key: id, owner: id }, { type: 'script' });
    }
    for (const id of ['A', 'B', '']) {
      assert.equal(w.__tellevScriptApi({ id }).getAllVariables().key, id);
    }
    w.replaceVariables({ key: 'chat' }, { type: 'chat' });
    for (const id of ['A', 'B', '']) {
      const vars = w.__tellevScriptApi({ id }).getAllVariables();
      assert.equal(vars.owner, id);
      assert.equal(vars.key, 'chat');
    }
  } finally { host.close(); }
});
