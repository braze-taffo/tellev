import test from 'node:test';
import assert from 'node:assert/strict';
import { createHost } from './host-fixture.mjs';

test('ST command registration, typed metadata, aliases and async results use the real host bridge', async t => {
  const { w, native, close } = await createHost({ chat: [] });
  t.after(close);
  const registered = new Map();
  native.registerCommand = (name, help, schema) => registered.set(name, JSON.parse(schema));
  const ctx = w.SillyTavern.getContext();
  const { SlashCommandParser, SlashCommand, SlashCommandNamedArgument, SlashCommandArgument,
    SlashCommandEnumValue, ARGUMENT_TYPE } = ctx;
  assert.equal(typeof SlashCommandParser?.addCommandObject, 'function');
  assert.equal(w.SillyTavern.SlashCommandParser, SlashCommandParser);
  assert.equal(w.getContext().SlashCommand, SlashCommand);
  const invoke = (name, named, unnamed) => new Promise(resolve => {
    native.commandResult = (id, result) => resolve(JSON.parse(result));
    w.Tellev.onCommandExecute('request', name, '/' + name, JSON.stringify({ named, unnamed }));
  });
  SlashCommandParser.addCommandObject(SlashCommand.fromProps({
    name: 'decorate', aliases: ['dec'], helpString: 'Decorate text',
    namedArgumentList: [SlashCommandNamedArgument.fromProps({ name: 'mode', aliases: ['m'],
      typeList: [ARGUMENT_TYPE.STRING], defaultValue: 'default', enumList: [new SlashCommandEnumValue('prefix')] })],
    unnamedArgumentList: [SlashCommandArgument.fromProps({ isRequired: true })],
    callback: async (args, value) => args.mode + ':' + value
  }));
  assert.deepEqual(registered.get('dec').args[0].enum, ['prefix']);
  assert.equal(SlashCommandParser.commands.dec, SlashCommandParser.commands.decorate);
  assert.equal((await invoke('dec', { m: 'prefix' }, ['a b', 'c'])).output, 'prefix:a b c');
  assert.equal((await invoke('decorate', {}, ['xyz'])).output, 'default:xyz');
  assert.equal((await invoke('decorate', {}, [])).handled, false);
  ctx.registerSlashCommand('legacy', async () => { throw Error('callback failed'); }, ['old']);
  assert.match((await invoke('old', {}, [])).metadata.error, /callback failed/);
  assert.throws(() => SlashCommandParser.addCommandObject({ name: 'bad', aliases: ['/bad'], callback() {} }));
  assert.equal(registered.has('bad'), false);
  assert.equal(await ctx.executeSlashCommandsWithOptions('/echo a').then(r => r.pipe), '/echo a');
});
