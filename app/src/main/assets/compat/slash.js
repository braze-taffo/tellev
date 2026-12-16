// SillyTavern command descriptors stay in JS. Only metadata and invocation
// arguments cross the native boundary. Each iframe owns its registrations.
(() => {
  const ARGUMENT_TYPE = Object.freeze({
    STRING: 'string', NUMBER: 'number', RANGE: 'range', BOOLEAN: 'bool', VARIABLE_NAME: 'varname',
    CLOSURE: 'closure', SUBCOMMAND: 'subcommand', LIST: 'list', DICTIONARY: 'dictionary',
  });
  class SlashCommandEnumValue {
    constructor(value, description = null, type = 'enum', typeIcon = '◊',
      matchProvider = null, valueProvider = null, makeSelectable = false) {
      Object.assign(this, { value, description, type, typeIcon, matchProvider, valueProvider, makeSelectable });
    }
  }
  class SlashCommandArgument {
    constructor(description = '', types = ARGUMENT_TYPE.STRING, isRequired = false, acceptsMultiple = false,
      defaultValue = null, enums = [], enumProvider = null, forceEnum = false) {
      const typeList = Array.isArray(types) ? types : [types];
      const enumList = enums.map(item => typeof item === 'string' ? new SlashCommandEnumValue(item) : item);
      Object.assign(this, { description, typeList, isRequired, acceptsMultiple, defaultValue, enumList,
        enumProvider, forceEnum });
    }
    static fromProps(p) {
      return new this(p.description, p.typeList, p.isRequired, p.acceptsMultiple, p.defaultValue,
        p.enumList, p.enumProvider, p.forceEnum);
    }
  }
  class SlashCommandNamedArgument extends SlashCommandArgument {
    constructor(name, description, types, isRequired, acceptsMultiple, defaultValue, enums, aliases = [],
      enumProvider, forceEnum) {
      super(description, types, isRequired, acceptsMultiple, defaultValue, enums, enumProvider, forceEnum);
      Object.assign(this, { name, aliases });
    }
    static fromProps(p) {
      return new this(p.name, p.description, p.typeList, p.isRequired, p.acceptsMultiple, p.defaultValue,
        p.enumList, p.aliases, p.enumProvider, p.forceEnum);
    }
  }
  class SlashCommand {
    static fromProps(props) {
      return Object.assign(new this(), { aliases: [], namedArgumentList: [], unnamedArgumentList: [],
        splitUnnamedArgument: false, helpString: '' }, props);
    }
  }

  const commands = Object.create(null);
  function schema(command) {
    return { args: command.namedArgumentList.map(arg => ({
      name: String(arg.name), description: String(arg.description || ''), required: !!arg.isRequired,
      enum: (arg.enumList || []).map(item => String(item.value ?? item)),
    })) };
  }
  function argumentsFor(command, input) {
    const named = Object.assign(Object.create(null), input.named);
    const parts = input.unnamed || [];
    const has = key => Object.prototype.hasOwnProperty.call(named, key);
    for (const arg of command.namedArgumentList) {
      const key = [arg.name, ...(arg.aliases || [])].find(has);
      if (key != null) named[arg.name] = named[key];
      else if (arg.defaultValue != null) named[arg.name] = arg.defaultValue;
      else if (arg.isRequired) throw Error('Missing named argument: ' + arg.name);
    }
    named._hasUnnamedArgument = parts.length > 0;
    named._scope = { pipe: input.pipe ?? '' };
    let value = parts.join(' ');
    if (command.splitUnnamedArgument) {
      const count = command.splitUnnamedArgumentCount;
      value = count > 0 && parts.length > count
        ? [...parts.slice(0, count - 1), parts.slice(count - 1).join(' ')] : parts;
    }
    for (const [index, arg] of command.unnamedArgumentList.entries()) {
      if (index < parts.length) continue;
      if (arg.defaultValue != null) {
        if (Array.isArray(value)) value[index] = arg.defaultValue;
        else if (!index) value = arg.defaultValue;
      } else if (arg.isRequired) throw Error('Missing argument ' + (index + 1) + ' for /' + command.name);
    }
    return [named, value];
  }

  window.__tellevCreateSlashApi = (cleanup) => {
    class SlashCommandParser {
      static get commands() { return commands; }
      get commands() { return commands; }
      static addCommand(name, callback, aliases = [], helpString = '') {
        SlashCommandParser.addCommandObject(SlashCommand.fromProps({ name, callback, aliases, helpString }));
      }
      static addCommandObject(descriptor) {
        const command = descriptor instanceof SlashCommand ? descriptor : SlashCommand.fromProps(descriptor);
        if (typeof command.callback !== 'function') throw TypeError('Missing command callback');
        const names = [...new Set([command.name, ...(command.aliases || [])])];
        for (const name of names) {
          if (typeof name !== 'string' || !name || /^(?:[\/#:]|parser-flag|breakpoint)|[\s|]/i.test(name))
            throw Error('Invalid command name: ' + name);
          if (commands[name]) throw Error('Duplicate command: ' + name);
        }
        const handler = async (request, raw, input) => {
          try {
            const result = await command.callback(...argumentsFor(command, input));
            Tellev.finishCommand(request, { handled: true, output: result == null ? '' : String(result) });
          } catch (error) {
            Tellev.finishCommand(request, { handled: false, output: '', metadata: { error: String(error) } });
          }
        };
        const registered = [];
        const remove = () => {
          for (const name of registered) {
            if (commands[name] !== command) continue;
            delete commands[name];
            Tellev.unregisterCommand(name, handler);
          }
        };
        try {
          const hints = schema(command);
          for (const name of names) {
            Tellev.registerCommand(name, command.helpString || '', hints, handler);
            commands[name] = command;
            registered.push(name);
          }
          cleanup(remove);
        } catch (error) {
          remove();
          throw error;
        }
      }
    }
    return { SlashCommandParser, SlashCommand, SlashCommandArgument, SlashCommandNamedArgument,
      SlashCommandEnumValue, ARGUMENT_TYPE, registerSlashCommand: SlashCommandParser.addCommand,
      executeSlashCommandsWithOptions: window.executeSlashCommandsWithOptions,
      executeSlashCommands: window.executeSlashCommands };
  };
  // The parent lives for the entire WebView lifetime.
  window.__tellevSlashApi = window.__tellevCreateSlashApi(() => {});
  window.registerSlashCommand = window.__tellevSlashApi.registerSlashCommand;
})();
