(function () {
  const snapshot = fields => JSON.parse(Array.isArray(fields) && typeof TellevMessage.getContextFields === 'function'
    ? TellevMessage.getContextFields(JSON.stringify(fields)) : TellevMessage.getContext());
  const th = window.TavernHelper;
  // Keep these names aligned with ExtensionScriptTemplate.
  window.event_types ??= window.tavern_events ?? th.tavern_events ?? {
    APP_INITIALIZED: 'app_initialized',
    APP_READY: 'app_ready',
    EXTRAS_CONNECTED: 'extras_connected',
    MESSAGE_SWIPED: 'message_swiped',
    MESSAGE_SENT: 'message_sent',
    MESSAGE_RECEIVED: 'message_received',
    MESSAGE_EDITED: 'message_edited',
    MESSAGE_DELETED: 'message_deleted',
    MESSAGE_UPDATED: 'message_updated',
    MESSAGE_FILE_EMBEDDED: 'message_file_embedded',
    MESSAGE_REASONING_EDITED: 'message_reasoning_edited',
    MESSAGE_REASONING_DELETED: 'message_reasoning_deleted',
    MESSAGE_SWIPE_DELETED: 'message_swipe_deleted',
    MORE_MESSAGES_LOADED: 'more_messages_loaded',
    IMPERSONATE_READY: 'impersonate_ready',
    CHAT_CHANGED: 'chat_id_changed',
    CHAT_LOADED: 'chatLoaded',
    GENERATION_AFTER_COMMANDS: 'GENERATION_AFTER_COMMANDS',
    GENERATION_STARTED: 'generation_started',
    GENERATION_STOPPED: 'generation_stopped',
    GENERATION_ENDED: 'generation_ended',
    SD_PROMPT_PROCESSING: 'sd_prompt_processing',
    EXTENSIONS_FIRST_LOAD: 'extensions_first_load',
    EXTENSION_SETTINGS_LOADED: 'extension_settings_loaded',
    SETTINGS_LOADED: 'settings_loaded',
    SETTINGS_UPDATED: 'settings_updated',
    GROUP_UPDATED: 'group_updated',
    MOVABLE_PANELS_RESET: 'movable_panels_reset',
    SETTINGS_LOADED_BEFORE: 'settings_loaded_before',
    SETTINGS_LOADED_AFTER: 'settings_loaded_after',
    CHATCOMPLETION_SOURCE_CHANGED: 'chatcompletion_source_changed',
    CHATCOMPLETION_MODEL_CHANGED: 'chatcompletion_model_changed',
    OAI_PRESET_CHANGED_BEFORE: 'oai_preset_changed_before',
    OAI_PRESET_CHANGED_AFTER: 'oai_preset_changed_after',
    OAI_PRESET_EXPORT_READY: 'oai_preset_export_ready',
    OAI_PRESET_IMPORT_READY: 'oai_preset_import_ready',
    WORLDINFO_SETTINGS_UPDATED: 'worldinfo_settings_updated',
    WORLDINFO_UPDATED: 'worldinfo_updated',
    CHARACTER_EDITOR_OPENED: 'character_editor_opened',
    CHARACTER_EDITED: 'character_edited',
    CHARACTER_PAGE_LOADED: 'character_page_loaded',
    CHARACTER_GROUP_OVERLAY_STATE_CHANGE_BEFORE: 'character_group_overlay_state_change_before',
    CHARACTER_GROUP_OVERLAY_STATE_CHANGE_AFTER: 'character_group_overlay_state_change_after',
    USER_MESSAGE_RENDERED: 'user_message_rendered',
    CHARACTER_MESSAGE_RENDERED: 'character_message_rendered',
    FORCE_SET_BACKGROUND: 'force_set_background',
    CHAT_DELETED: 'chat_deleted',
    CHAT_CREATED: 'chat_created',
    CHAT_RENAMED: 'chat_renamed',
    GROUP_CHAT_DELETED: 'group_chat_deleted',
    GROUP_CHAT_CREATED: 'group_chat_created',
    GENERATE_BEFORE_COMBINE_PROMPTS: 'generate_before_combine_prompts',
    GENERATE_AFTER_COMBINE_PROMPTS: 'generate_after_combine_prompts',
    GENERATE_AFTER_DATA: 'generate_after_data',
    GROUP_MEMBER_DRAFTED: 'group_member_drafted',
    GROUP_WRAPPER_STARTED: 'group_wrapper_started',
    GROUP_WRAPPER_FINISHED: 'group_wrapper_finished',
    WORLD_INFO_ACTIVATED: 'world_info_activated',
    TEXT_COMPLETION_SETTINGS_READY: 'text_completion_settings_ready',
    CHAT_COMPLETION_SETTINGS_READY: 'chat_completion_settings_ready',
    CHAT_COMPLETION_PROMPT_READY: 'chat_completion_prompt_ready',
    CHARACTER_FIRST_MESSAGE_SELECTED: 'character_first_message_selected',
    CHARACTER_DELETED: 'characterDeleted',
    CHARACTER_DUPLICATED: 'character_duplicated',
    CHARACTER_RENAMED: 'character_renamed',
    CHARACTER_RENAMED_IN_PAST_CHAT: 'character_renamed_in_past_chat',
    SMOOTH_STREAM_TOKEN_RECEIVED: 'stream_token_received',
    STREAM_TOKEN_RECEIVED: 'stream_token_received',
    STREAM_REASONING_DONE: 'stream_reasoning_done',
    FILE_ATTACHMENT_DELETED: 'file_attachment_deleted',
    WORLDINFO_FORCE_ACTIVATE: 'worldinfo_force_activate',
    OPEN_CHARACTER_LIBRARY: 'open_character_library',
    ONLINE_STATUS_CHANGED: 'online_status_changed',
    IMAGE_SWIPED: 'image_swiped',
    CONNECTION_PROFILE_LOADED: 'connection_profile_loaded',
    CONNECTION_PROFILE_CREATED: 'connection_profile_created',
    CONNECTION_PROFILE_DELETED: 'connection_profile_deleted',
    CONNECTION_PROFILE_UPDATED: 'connection_profile_updated',
    TOOL_CALLS_PERFORMED: 'tool_calls_performed',
    TOOL_CALLS_RENDERED: 'tool_calls_rendered',
    CHARACTER_MANAGEMENT_DROPDOWN: 'charManagementDropdown',
    SECRET_WRITTEN: 'secret_written',
    SECRET_DELETED: 'secret_deleted',
    SECRET_ROTATED: 'secret_rotated',
    SECRET_EDITED: 'secret_edited',
    PRESET_CHANGED: 'preset_changed',
    PRESET_DELETED: 'preset_deleted',
    PRESET_RENAMED: 'preset_renamed',
    PRESET_RENAMED_BEFORE: 'preset_renamed_before',
    MAIN_API_CHANGED: 'main_api_changed',
    WORLDINFO_ENTRIES_LOADED: 'worldinfo_entries_loaded',
    WORLDINFO_SCAN_DONE: 'worldinfo_scan_done',
    MEDIA_ATTACHMENT_DELETED: 'media_attachment_deleted',
    PERSONA_CHANGED: 'persona_changed',
    PERSONA_CREATED: 'persona_created',
    PERSONA_UPDATED: 'persona_updated',
    PERSONA_RENAMED: 'persona_renamed',
    PERSONA_DELETED: 'persona_deleted',
    TTS_JOB_STARTED: 'tts_job_started',
    TTS_AUDIO_READY: 'tts_audio_ready',
    TTS_JOB_COMPLETE: 'tts_job_complete',
    ITEMIZED_PROMPTS_LOADED: 'itemized_prompts_loaded',
    ITEMIZED_PROMPTS_SAVED: 'itemized_prompts_saved',
    ITEMIZED_PROMPTS_DELETED: 'itemized_prompts_deleted',
    CHARACTER_SELECTED: 'character_selected',
    CHARACTER_CREATED: 'character_created',
    CHARACTER_IMPORTED: 'character_imported',
    CHARACTER_EXPORTED: 'character_exported',
    CHAT_IMPORTED: 'chat_imported',
    CHAT_EXPORTED: 'chat_exported',
    EXTENSION_SETTINGS_OPENED: 'extension_settings_opened',
    EXTENSION_SETTINGS_CLOSED: 'extension_settings_closed',
    GROUP_SELECTED: 'group_selected',
    GROUP_CHAT_STARTED: 'group_chat_started',
    SETTINGS_CHANGED: 'settings_updated'
  };
  window.tavern_events ??= window.event_types;
  th.tavern_events ??= window.tavern_events;
  window.iframe_events ??= th.iframe_events ?? {
    MESSAGE_IFRAME_RENDER_STARTED: 'message_iframe_render_started',
    MESSAGE_IFRAME_RENDER_ENDED: 'message_iframe_render_ended',
    GENERATION_STARTED: 'js_generation_started',
    STREAM_TOKEN_RECEIVED_FULLY: 'js_stream_token_received_fully',
    STREAM_TOKEN_RECEIVED_INCREMENTALLY: 'js_stream_token_received_incrementally',
    GENERATION_ENDED: 'js_generation_ended'
  };
  th.iframe_events ??= window.iframe_events;
  const expose = (name, fn) => { th[name] = window[name] = fn; };
  const request = window.__tellevRequest;
  const compact = payload => {
    if (typeof TellevMessage.readVariables !== 'function') return null;
    const result = JSON.parse(TellevMessage.readVariables(JSON.stringify(payload)));
    if (result === null) return null;
    if (!result.ok) throw new Error(result.error);
    return result;
  };
  expose('getVariables', (option = {type:'chat'}) => {
    const result = compact({kind:'scope',options:option});
    if (result) return result.value;
    const c = snapshot(['variableScopes','chat']), type = option.type || 'chat';
    if (type !== 'message') return c.variableScopes?.[type] || {};
    let id = option.message_id;
    if (id === undefined || id === 'latest') id = c.chat.findLastIndex(m => !m.is_system);
    else if (id < 0) id += c.chat.length;
    const m = c.chat[id];
    if (!m) throw new Error(`Invalid message_id: ${id}`);
    return m.variables?.[m.swipe_id || 0] || {};
  });
  expose('getAllVariables', () => {
    const cached = compact({kind:'all'});
    if (cached) return cached.value;
    const c = snapshot(['variableScopes','chat']), result = Object.assign({}, c.variableScopes?.global,
      c.variableScopes?.character, c.variableScopes?.chat);
    for (const m of c.chat.slice(0, getCurrentMessageId()+1)) Object.assign(result,m.variables?.[m.swipe_id || 0]);
    return result;
  });
  expose('getLastMessageId', () => {
    const cached = compact({kind:'last'});
    return cached ? cached.value : snapshot(['chat']).chat.length-1;
  });
  expose('getChatMessages', (range,options) => window.__tellevGetChatMessages(snapshot(['chat']).chat,range,options));
  expose('replaceVariables', (variables, options) => request('replaceVariables',{variables,options}));
  expose('updateVariablesWith', async (updater,options) => {
    const variables=await updater(getVariables(options)); await replaceVariables(variables,options); return variables;
  });
  expose('setChatMessages',(messages,options)=>request('setChatMessages',{messages,options}));
  const storage = (operation,payload) => request('compatibilityStorage',{operation,payload});
  const current = name => { if (name !== 'current') throw new Error('Only current context is supported'); };
  expose('getCharWorldbookNames',(name='current')=> {
    current(name); const c=snapshot(['characterWorldbookBindings']); return c.characterWorldbookBindings || {primary:null,additional:[]};
  });
  expose('rebindCharWorldbooks',(name,binding)=>storage('rebindCharWorldbooks',{name,binding}));
  expose('getChatWorldbookName',(chat='current')=> { current(chat); return snapshot(['chat_metadata']).chat_metadata?.world_info || null; });
  expose('rebindChatWorldbook',(chat,name)=>storage('rebindChatWorldbook',{chat,name}));
  expose('getOrCreateChatWorldbook',async(chat,name)=>(await storage('getOrCreateChatWorldbook',{chat,name})).name);
  const listeners=new Map();
  expose('eventOn',(event,callback)=> {
    if(!listeners.has(event))listeners.set(event,new Set()); listeners.get(event).add(callback);
    return {stop:()=>listeners.get(event)?.delete(callback)};
  });
  expose('eventRemoveListener',(event,callback)=>listeners.get(event)?.delete(callback));
  expose('eventOnce',(event,callback)=> { const sub=eventOn(event,(...args)=>{sub.stop();return callback(...args)}); return sub; });
  expose('eventEmit',async(event,...args)=>{for(const callback of listeners.get(event)||[])await callback(...args)});
  let lastVariables;
  window.__tellevStateChanged=async()=>{
    const next=getVariables({type:'message',message_id:getCurrentMessageId()});
    if(JSON.stringify(next)===JSON.stringify(lastVariables))return;
    const before=lastVariables; lastVariables=next;
    if(window.Mvu?.events?.VARIABLE_UPDATE_ENDED)
      await eventEmit(window.Mvu.events.VARIABLE_UPDATE_ENDED,next,before);
  };
  window.SillyTavern.getContext=snapshot;
  // Read calls stay synchronous. Computation is delegated to the actual loaded MVU runtime.
  const call=(method,args)=>request('mvuCall',{method,args});
  window.Mvu={events:{},getMvuData:getVariables,replaceMvuData:replaceVariables,
    parseMessage:(...args)=>call('parseMessage',args),parseMessages:(...args)=>call('parseMessages',args)};
  expose('waitGlobalInitialized',async name=>{
    if(name==='Mvu')window.Mvu.events=await request('mvuReady',{});
    if(window[name]===undefined)throw new Error(`Global not initialized: ${name}`);
    return window[name];
  });
})();
