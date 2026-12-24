# 插件宿主接口速查

在插件中心的「连接」页决定由哪个插件提供页面或服务，在「权限」页决定它能做哪些操作。两项选择分别保存。授权 `service.replace` 不会顺带授予读取聊天、修改草稿或联网的能力。

## 从一个页面开始

WebView 内用 `window.tellev.call(name, params)`，QuickJS 内用 `ctx.call(name, params)`。两者都需要 `service.call`。当前授权可用 `await window.tellev.permissions.list()` 或 `ctx.permissions.list()` 查询。用 `ctx.permissions.check(name)` 检查单项。查询仅供调整界面，调用时中枢还会重新检查。

下面的页面只读共享草稿。保存成同目录的两个文件，打成插件包，安装后启用并允许「读取创作草稿」。从插件列表打开，无需修改主程序。

`manifest.json`

```json
{
  "id": "community.draft-list",
  "name": "草稿列表",
  "version": "1.0.0",
  "minHostVersion": "1.7.2",
  "ui": "index.html",
  "permissions": ["ui.register", "service.call", "creation.read"],
  "optional": ["host.creation"]
}
```

`index.html`

```html
<!doctype html>
<html lang="zh-CN">
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>草稿列表</title>
<button id="load">读取前 20 份草稿</button>
<ol id="list"></ol><p id="notice"></p>
<script>
document.getElementById('load').onclick = async () => {
  const list = document.getElementById('list');
  const notice = document.getElementById('notice');
  list.replaceChildren();
  try {
    const page = await window.tellev.call('host.creation', {action:'list', limit:20});
    notice.textContent = '共 ' + page.total + ' 份草稿';
    for (const item of page.items) {
      const row = document.createElement('li');
      row.textContent = item.title || '未命名';
      list.append(row);
    }
  } catch (error) {
    notice.textContent = error.code === 'PERMISSION_DENIED'
      ? '请在插件中心允许读取创作草稿。' : '暂时无法读取，请稍后重试。';
  }
};
</script>
</html>
```

用 `node plugin-sdk/tools/validate-plugin.mjs <目录>` 校验，用 `node plugin-sdk/tools/package-plugin.mjs <目录> <输出.tvplugin>` 打包。第八轮沿用原应用版本，`minHostVersion` 不能区分同版本的旧包。开发时使用本分支 APK，兼容旧包时还需处理服务缺失。

## 两类接口

- 在 `provides` 里声明要提供的业务服务。接管 `app.home`、`chat.ui`、`settings.ui`、`creation.ui`、`social.wechat.ui` 需要入口 `ui`、`ui.register`、`service.replace`，由用户选择连接。页面通过 `window.tellev.plugin.params.route` 获取具体入口。插件也可独立提供逻辑服务，用 `ctx.provide` 或 `ctx.provideStream` 注册。
- `host.*` 是宿主共用接口，放在 `optional` 或 `requires`。它们可以被调用，不能由插件注册或重定向。间接调用时中枢核对调用方和上游每个插件的授权。原生界面所需的额外权限取决于该界面实际执行的操作。
- `host.panel`、`host.files`、`host.clipboard`、语音识别和控制播放需要当前前台页面参与调用。文件、剪贴板和语音识别操作会询问用户。请求被取消、页面关闭或授权变化时保留用户未保存的输入。
- 业务服务的消费者单独连接优先于全局连接，再由中枢自动选择。明确指定的模型、兼容运行时等失效时，停止该调用。设置、创作和微信可退回仍有授权的内置页。用户可从插件中心改连接。

## 启动与版本

`host.app` 复用应用内的启动偏好、四语指引与本渠道更新检查。常规检查走用户指定的 `app.update.check`。正在实现这项服务的插件可调用下表中的宿主操作获取真实版本。

| 操作 | 权限和结果 |
| --- | --- |
| `startup` | `storage, settings.read`。返回 `currentVersion, items`。只提供待展示的路由，不读取或返回用户对话内容 |
| `guide.read` | `settings.read`。传 `route`，支持 `guide/onboarding`、`guide/update`、`notice/preset`、`notice/community` 和 `welcome`。返回 `version, languageTag, route, pages`。每页有 `title, summary, where[], steps[]` |
| `update.check` | `network`。只查当前发行渠道。返回 `{available:false}`，或 `{available:true,offerId,version,tagName,releaseNotes,apkSize,publishedAt}`。不要保存或跨进程复用编号 |
| `update.present` | 前台页面，`network, settings.manage, ui.register`。传 `offerId`，请求原生确认框。`requested:true` 仅表示排队成功。地址、安装文件和签名校验由宿主控制。无效编号返回 `UNKNOWN_RELEASE` |

## 共享数据

下表列出 `service.call` 之外的权限。调用时以 `action` 选择操作。分页接口使用 `offset` 和 `limit`，默认 50，最多 200，返回 `items`、`total`、`hasMore`。`revision` 是不透明的版本号，必须从读取结果原样带回。遇到 `CONFLICT`，保留本地编辑，让用户重新载入或另存。禁止循环重试覆盖。涉及 `confirm:true` 的删除先向用户确认。

| 接口与操作 | 所需权限和关键字段 |
| --- | --- |
| `host.library` | 操作形如 `character.read`、`worldbook.import`、`preset.update`。`list/read/export` 需要对应 `.read`。`create/import` 需要 `.write` 和 `data`。`update/delete` 同时需要读写权限、`id`、`revision`，更新带 `patch`，删除带 `confirm:true`。预设可带 `category`，新增时带 `name`。`import/export` 使用外部 JSON，`read/update` 使用内部数据模型。 |
| `host.creation` | 总是需要 `creation.read`。`list/read/source.read/cover.read` 读取草稿、原文或封面。写操作另需 `creation.write`。`create` 带 `kind`，取 `character` 或 `worldbook`，可带 `data`。`update/delete/source.write/cover.write` 带 `id` 和 `revision`，分别附 `patch`、`confirm:true`、`text` 或 `base64`。 |
| `host.creation` 关联与发布 | `fromCharacter/fromWorldBook` 带来源 `id` 和对应库的读取权限。`publish` 带 `id`、`revision`、`kind`，另需目标库的读写权限。已有发布目标还需先读目标，传入 `artifactRevision`。返回 `artifactId` 和新草稿版本。 |
| `host.conversation` | `chat.read` 可调用 `list/current/history/variable.get`，`list` 可按 `characterId` 过滤。`history` 返回 `sessionId` 和 `revision`。修改另需 `chat.write`，传入会话与版本。`rename` 用 `title`，`message.append` 用 `role/name/content`，`message.swipe` 见[新增候选回复](#新增候选回复)，`message.edit/delete` 用 `messageId` 和 `content` 或 `confirm:true`。`variable.get/set/delete` 用 `key`，设置带 `value`，全局变量用 `scope:"global"` 和字符串值，不传会话版本。内置引擎生成期间拒绝并发改写。外部引擎的临时预览不锁定存档，写入时必须核对版本。 |

草稿局部更新示例

```js
async function changeDescription(api, id, description) {
  const {revision} = await api.call('host.creation', {action:'read', id});
  return api.call('host.creation', {
    action:'update', id, revision, patch:{card:{description}}
  });
}
```

实际编辑器应在开始编辑时保留 `revision`，提交时使用同一版本。不要在用户按下保存时才读最新版本并直接覆盖。修改对象时只提交要改的字段，数组按完整列表提交。共享数据会过滤凭据字段。未展示的原始扩展字段由宿主保存。

## 共享聊天附件

- 历史查询在每条有图的消息中返回 `attachments:[{id,name,mimeType}]`。调用时使用服务 `host.conversation` 和 `action:"history"`。要打开图片，使用 `action:"attachment.read"` 和 `sessionId,messageId,attachmentId`，需要 `chat.read, media`。返回值为 `handle,mime,size`。
- `message.append` 与 `message.edit` 传 `attachments:[{handle,name?}]` 时增需 `media`。编辑时省略该字段会保留原图，空数组会移除附件。每次最多 12 张，总计最多 32 MiB。附加新图会写入副本。消息追加成功会返回 `messageId` 和新 `revision`。
- 从 `chat.engine`、`prompt.build` 或 `llm.generate` 收到的临时图片编号只在该次调用中有效。上游与提供者均须有 `media`。用 `host.resources` 的 `read` 取数据，禁止传入本机路径。构建提示词返回原图时沿用 `id`。直接向原生提示词或模型服务提交自有图片，使用 `attachments:[{handle,name?}]`。结束、失败或取消均会回收请求临时资源。

## 新增候选回复

调用 `host.conversation` 的 `message.swipe` 需要 `service.call, chat.read, chat.write`。传入 `sessionId,revision,messageId,swipeIndex,content`，版本和当前候选编号取自同次 `history`。可传 `reasoning,finishReason`。仅允许给末条角色或助手回复追加非空正文。现有附件沿用，不接受新的 `attachments`。保留原来的消息编号和旧候选，返回 `sessionId,revision,messageId,swipeIndex`，选中新候选。版本、末条消息或当前候选变化时返回 `CONFLICT`，先刷新历史再由用户决定是否重试。若最后一条是用户消息，使用 `message.append` 追加回复。

## 源自聊天引擎的编辑

`host.conversation` 的 `apply` 只对正在处理 `chat.engine` 命令的提供者开放，需要 `chat.read, chat.write`。传入 `command` 对象，沿用原命令的回执。支持选择或取消角色、选择预设和人设、新建、切换、重命名、删除会话、切换候选、编辑和删除消息。用 `replaceText` 原样替换当前会话的一条消息时，传 `messageId, previousContent, swipeIndex, content`。原文或候选编号变化、生成中或会话已切换时不会覆盖。`selectPreset` 还需 `preset.read, preset.write`，`selectPersona` 加 `persona.manage`。当前上下文由中枢确定。仅凭传入 `callCtx` 不能取得这项委托。

## 共享长期记忆

使用 `host.conversation`，指定 `sessionId`。读取需 `chat.read, storage`，修改另需 `chat.write`。数据保存在原会话的记忆文件中。用户停用默认记忆插件后仍可访问。

| 操作 | 参数与结果 |
| --- | --- |
| `memory.read` | `offset?,limit?,includeVectors?`。返回 `sessionId,mode,revision,chatRevision,needsRebuild,records,total,hasMore,processedIds,baselineIds`。默认 50 条，每次最多 200 条，向量默认省略。原文变动需要重建时只列出手工记录 |
| `memory.select` | 用户首次选择 `NONE, EPISODIC, ARCHIVE` 模式时带 `mode,confirm:true`。`revision` 使用 `chatRevision`，选定后锁定。重新读取以取得后续写入版本 |
| `memory.commit` | 传 `revision,records?`，按记录 ID 增加或更新。新增项至少传 `id,text`。删除传 `deleteIds,confirm:true`，完整重建或清空传 `replace:true,confirm:true`。返回 `sessionId,count,revision`。存档或原文版本变动返回 `CONFLICT`，重新读取、合并再提交。后台整理期间返回 `BUSY` |

`sourceIds` 只允许同一会话的现有消息。手工修正传 `manual:true,sourceIds:[]`。重要度 `importance` 取 1 至 5。文本改变后旧向量失效。可提交有限数值数组 `vector`。切换 `memory.embed` 后重建索引，避免混用不同服务的向量。需要空白记录的独立记忆插件还可以用自己的会话存储。

## 模拟微信

`host.wechat` 需要 `wechat.read`。除全局设置外，每份记录对应当前故事的 `sessionId`。先 `read`，再带回读取到的 `sessionId`。未选会话会返回 `NO_SESSION`，旧会话会返回 `STALE_SESSION`。页面可以用 `window.tellev.ui.openHostRoute('chat')` 引导用户选对话。用户关闭「使用微信」后停止写入和生成。

| 操作 | 额外权限和参数 |
| --- | --- |
| `read / update` | 读取返回 `sessionId, revision, data`。更新需 `wechat.write`，传 `revision` 和 `patch`，可修改联系人、聊天、动态、用户信息、时间、会话设置，以及 `wallet, relationships, relLogs, videoCalls, pendingVideoCall, storyImports, personaSourceId`。业务操作优先交由用户选择的服务处理，如 `social.wechat.wallet` 负责金额校验和余额计算。用对象 ID 保留关联，媒体路径由宿主管理。 |
| `settings.read / settings.update` | 需要 `settings.manage`，更新另需 `wechat.write` 和 `revision, patch`。只共享非凭据字段。 |
| `api.test / api.models` | `settings.manage, provider.manage`。传已保存的 `id, revision?`，不能覆盖端点或传密钥。微信独立配置的连接检查返回 `{available}`，查目录返回 `{models:string[]}`。先查调用者绑定的 `llm.models`，选择内置联网目录时还需 `network` |
| `api.list / api.upsert / api.select / api.remove` | `settings.manage, provider.manage`。改动还需 `wechat.write, secrets.manage, network` 和 `revision`。创建或修改用 `id, name, endpoint, model, modelsPath?, chatPath?, extraBody?`。附加请求体传 JSON 对象，传 `null` 清空。遇到 `protectedBody:true` 请使用受控面板。选择用 `id` 或 `mode:"main"`。从宿主面板输入密钥 |
| `preset.read / preset.select / preset.toggle` | `settings.manage, preset.read`。修改另需 `wechat.write` 和 `revision`。选择用 `id` 复制预设，切换条目用 `identifier, enabled`。用 `settings.update` 开启 `presetMode` 也需要 `preset.read` |
| `archive / reconcile` | `wechat.write, chat.read, storage`。归档指定的已删除 `sessionId`，或检查存档并把无对应会话的记录移入可恢复的回收区 |
| `sync` | `wechat.write, chat.read`，将当前正文的微信内容同步到手机。反向联动使用所选 `social.wechat.ui` 插件的 `wechat.read, chat.read, prompt.modify, service.call`，并受用户微信总开关控制。允许后微信信息可能随正文发给所选模型。 |
| `call.apply` | 仅允许正在处理 `social.wechat.call` 的提供者使用调用上下文中的单次 `callToken`。调用方必须指明会话。中枢复核原操作、参与者及授权，按原请求更新通话，或在 `read` 时返回实时状态。接通时默认不替插件请求开场白，需自动回复可加 `autoReply:true`。不能覆盖原请求中的 `autoReply:false` |
| `media.read` 扩展 | `media`。`kind:"savedAvatar"` 带 `index, original?`，`"call"` 带 `callId, index?, alternate?`，`"background"` 带 `contactId`。`read` 返回的 `callFrames` 以通话 ID 索引 |
| `avatar.save / background.set / call.frame` | `wechat.write, media`。传图片 `handle, revision`。前两项传 `contactId`，保存头像可带 `prompt, originalHandle`。帧追加到指定 `callId` 的记录，可同时带 `alternateHandle` |
| `background.clear` | `wechat.write, media`。带 `contactId, revision` 恢复默认通话背景。原版选择的通话背景也能用 `media.read` 按联系人读取 |
| `media.attach` | `wechat.write, media`。给已有的图片或视频位置写入 `handle, revision, posterHandle?`。消息传 `kind:"message", chatId, messageId`，动态传 `kind:"moment", postId, imageId`。文件类型需匹配。`media.read` 传 `poster:true` 可读取封面 |
| `reply / moments.refresh / contacts.generate` | `wechat.write, chat.read, character.read, worldbook.read, llm.invoke`。使用联网内置模型还需 `network`。回复需 `chatId`。生成的联系人供用户选用。调用前说明可能产生费用。 |
| `contacts.merge` | `wechat.write`。在生成前读取 `revision`，传回该版本和非空候选数组 `contacts`。每项至少含 `id, nickname`，不能带文件路径。`mode:"APPEND_NEW"` 保留同名和同 ID 的已有联系人。`mode:"REPLACE_ALL"` 另需 `media` 和 `confirmed:true`，会移除现有联系人的单聊、朋友圈和攻略记录，提交前向用户说明。版本变动返回 `CONFLICT` |
| `contacts.previous / contacts.inherit` | `chat.read`。前者在同一角色的其他会话中按时间找最近一份有 AI 联系人的通讯录，返回 `{count, token?}`。用户同意后，后者带 `token, confirmed:true`，另需 `wechat.write, media`。两边通讯录都未变化时，复制联系人和头像。相同 ID 采用来源资料，保留其他联系人，聊天记录和攻略不跨会话复制。继承与合并都返回 `{ok:true,count,applied,revision}`，`count` 为保存后的联系人总数，`applied` 为本次采用的条数 |
| `media.read / avatar.set` | `media`。读取指定 `kind`，取 `self`、`avatar`（`contactId`）、`message`（`chatId, messageId`）或 `moment`（`postId, imageId`）。设置头像另需 `wechat.write`，带 `revision, handle`，省略 `contactId` 表示自己。设置联系人头像时可带 `originalHandle, prompt`，历史头像和原图留在媒体库。 |
| `message.media / moment.media` | `wechat.write, media`，传对应消息或动态图片标识。实际生成由选中的媒体服务处理。 |

启用预设模式时，角色回复和 AI 代发还需 `preset.read, prompt.modify`。按页面或全局明确连接到 JS 流式 `llm.generate` 后，离线模型无需在微信页配置 API 密钥或申请 `network`。如果插件通过 `host.network` 联网，中枢仍会检查调用链的联网权限。打开受控设置或微信子面板另按下表授权。

## 设置与受控面板

`host.settings` 都需要 `storage`。所有配置操作使用有限字段，不返回现有 API 密钥。配置有凭据的供应商时，插件不可把密钥改送到另一个地址。

| `action` | 附加授权与参数 |
| --- | --- |
| `appearance.read / appearance.write` | 分别需 `settings.read` 和 `settings.write`。用 `key, value` 修改 `themeMode`、`themeAccent`、`interfaceStyle`、`chatBubbleAlpha`、`chatFontSizeSp` 或 `chatImmersive`。 |
| `app.read / app.update` | `settings.manage`。可改 `languageTag`、`wechatEnabled` 和 `autoUpdateCheckEnabled`，更改自动更新开关另需 `network`。 |
| `provider.list / create / update / delete / select / test / models` | `provider.manage`。已有项传 `id`。自定义项支持 `name, baseUrl, model, options`。传 `baseUrl` 或使用内置联网查询另需 `network`。查询跟随当前调用者的 `llm.models` 连接，不向替代插件发送端点和密钥。内置供应商只能通过此接口改模型。 |
| `preset.list / select / update` | `preset.read`，选择或更新加 `preset.write`。传 `id, category`，更新另传 `key, value`，可调 `temperature, topP, topK, maxTokens, maxContextTokens`。 |
| `persona.list / create / update / delete` | `persona.manage`，使用 `name, description` 和已有项的 `id`。 |
| `media.read / media.update` | `media.manage`。更新传 `key, value`，可能恢复生成任务，另需 `media, network`。用 `activePresetName` 选择配置档。开关、媒体类型、美化包和超时等选项只改当前档。 |
| `picker.read / picker.update` | `character.read` 和 `settings.read` 或 `settings.write`。列数 `columns` 为 1–5，`sort` 为 `IMPORT_NEWEST, IMPORT_OLDEST, NAME_ASC, NAME_DESC`。传 `pinned` ID 数组或 `toggle` 单个 ID |
| `logs.read / logs.clear` | `settings.manage`。用 `offset, limit` 翻页查看响应码、耗时、输入输出和缓存命中统计。清理传 `confirmed:true`。原始详情由用户在面板中查看 |
| `media.profile.read` | `media.manage`。传 `name` 或读取当前档。`includeEndpoint:true` 另需 `provider.manage`。返回 `revision, presets, activePresetName` 和选中档的 `options, workflow, lists` 等可用字段，受保护的工作流会被标识 |
| `media.profile.create / update / duplicate / rename / select / delete / connect` | `media.manage, media, network` 和 `revision`。传 `name`，复制或改名用 `newName`，删除确认用 `confirmed:true`。创建和更新可带 `options` 以及工作流对象 `workflow`。指定 `endpoint` 或测试连接 `connect` 还需 `provider.manage`。复制不会带走认证信息 |

`options` 可用读取结果中的字段更新，例如 `styles:[{name:"夜景",count:2,suffix:"night"}], styleCycle:true, activeStyleIndex:0`。美化包和标签使用 `beautyPacks, activeBeautyPack, characterTags`。收到 `CONFLICT` 时重新读档，确认用户仍要应用哪些修改。

`host.panel` 接受 `{route}`，需前台页面、`ui.register, storage`，返回 `{opened:true}`。宿主显示来源插件，用户直接与 Android 控件交互。打开面板不附送权限。

| `route` | 额外权限 |
| --- | --- |
| `settings` | 依授权显示各分区。管理凭据需 `secrets.manage`，备份和恢复需 `backup.manage, files`。 |
| `settings/providers` | `provider.manage, secrets.manage` |
| `settings/imagegen` | `media.manage, media, secrets.manage, network` |
| `settings/tts` | `settings.manage, provider.manage, secrets.manage, media, network`。使用宿主语音设置页，凭据留在宿主。 |
| `settings/logs` | `settings.manage` |
| `wechat/media` | 在 `wechat` 四项基础权限上加 `media, chat.write` |
| `wechat/wallet`、`wechat/video` | 在 `wechat` 四项基础权限上加 `worldbook.read, prompt.modify, llm.invoke, network, media`。视频入口可以指定 `chatId` |
| `creation/home` | `creation.read`。编辑、导入、发布和生成分别检查所需授权。 |
| `wechat` | `wechat.read, wechat.write, chat.read, character.read`。向正文写回时间或删除正文媒体另需 `chat.write`，从预设库复制配置需 `preset.read`，旧版微信预设迁入主库需 `preset.write, settings.manage`，合成语音需 `media, network`。 |

## 媒体库和语音

业务页面通过 `media.library` 使用选定的提供者。编写媒体库提供者时用 `host.gallery` 访问共用存档。两者使用同一套请求，限定活动 `sessionId`。传 `source:"story"|"phone"|"avatars"|"all"`，默认 `all`。读取需要 `media, chat.read`，涉及手机另加 `wechat.read`。

- `list` 用 `offset, limit` 翻页，单页 1–200 条，返回 `items, total, hasMore`。每项包含 `id, source, kind, sessionId` 等可用信息。
- `read` 传 `id` 和 `variant:"media"|"original"|"poster"`，返回 `handle, mime, size`，通过 `host.resources` 分块读。已授权的资源使用后及时释放。
- `delete` 传 `ids, confirmed:true`，每批最多 500 项。另需 `chat.write`，涉及手机再加 `wechat.write`，由宿主按引用关系更新存档并清理文件。

`host.audio` 的语音合成与播放需要 `media`。使用内置联网语音引擎时，查询音色、连接、合成、预生成和播放另需 `network`。安装自定义引擎使用 `audio.tts` 服务。

| 操作 | 参数和回执 |
| --- | --- |
| `state, voices, connect` | 分别读 `enabled, phase, provider` 或 `voices`。`connect` 还需 `settings.manage` |
| `synthesize, prefetch, cached, play` | 传 `voice,text` 和可选 `cfgValue,inferenceTimesteps,emotion`。分别返回 WAV `handle,mime,size`、`cached` 或 `accepted` |
| `settings.read, settings.update` | 需 `media, settings.manage, settings.read, provider.manage`。更新增需 `settings.write` 及 `revision, patch`。支持 `enabled, provider, emotion, cfgValue, inferenceTimesteps, favoriteVoices, previewText, previewVoice`。改 `endpoint` 另需 `network, secrets.manage`。切换地址会断开原连接并清除旧密钥。不能直接修改连接标志 |
| `stop, cache.clear` | 停止自己发起的播放。播放和停止都需前台页面及 `ui.register`，清空缓存还需 `media.manage` |

## 扩展和正则

`extensions.manage` 处理业务，`host.extensions` 提供共用存储和兼容运行时入口。调用链均需 `storage, settings.manage`。不得向服务传入扩展路径、源码、权限决定或能力令牌。

| 操作 | 参数和权限 |
| --- | --- |
| `list, load, unload` | 列表返回 `items`。启停指定 `id`，需要 `compat.invoke, chat.read, chat.write, character.read, prompt.modify`。旧版扩展的敏感权限仍由用户决定 |
| `settings.read, settings.update` | 需 `settings.read`。更新追加 `settings.write, compat.invoke, prompt.modify`，用 `revision, patch` 编辑 `EjsTemplate` 和 `tavern_helper` |
| `regex.list, regex.import, regex.toggle, regex.delete` | `scope` 为 `global`、`character` 或 `preset`。后两者传 `id`，预设可传 `category`。分别检查 `settings`、`character`、`preset` 的 `.read` 权限。改动再加对应 `.write` 和 `prompt.modify`，传 `revision`。导入用 `scripts`，切换和删除用返回的 `scriptId`（脚本的 `id` 或无 ID 时的 `idx:序号`）。删除另加 `confirmed:true` |
| `diagnostics.read, logs.clear, diagnostics.clear` | 需要 `compat.invoke, chat.read, character.read, preset.read, worldbook.read, prompt.modify`。只提供统计和日志级别。清理用 `confirmed:true`，日志可指定 `id` |

## 网络、文件和兼容引擎

| 服务 | 调用约定 |
| --- | --- |
| `host.network` | `network`。`url` 使用 HTTPS，HTTP 限本机和 Android 模拟器宿主地址。可传 `method, headers, mime` 和 `text` 或 `base64`。请求不继承宿主身份，不自动跟随重定向。`call` 返回 `status, ok, mime` 和 `text` 或 `base64`，`stream` 顺序发出 `meta/delta/done`。 |
| `host.resources` | `media`。`create` 用 `mime` 和 `text` 或 `base64` 返回带 `handle` 的描述。`read` 使用 `handle, offset, limit`，默认 256 KiB，最大 1 MiB，返回 `mime, base64, size, next`。所有者可用 `grant` 和 `pluginId` 授予读取，用 `release` 注销。传 `res://` 句柄，勿传任意路径。 |
| `host.files` | `ui.register, files`。`open` 让用户选择文件，返回 `mime, size, base64`。`save` 传 `name` 和 `text` 或 `base64`，由用户选择保存位置。单次二进制传输上限 8 MiB。 |
| `host.clipboard` | `ui.register, clipboard`。`read` 返回 `text`，`write` 传 `text`，最多 65,536 个 UTF-16 单元。 |
| `host.audio` 的 `recognize` | `ui.register, microphone`。`recognize` 调起系统语音识别，返回 `text`。设备需有可用识别服务。 |
| `host.compat` | `compat.invoke`。`ejs.evaluate` 传 `request:{template}`，使用独立的模板环境。`mvu.initialize` 传 `source`。`st.script` 传 `script`，还需 `storage, chat.read, chat.write, character.read, prompt.modify` 及可用的 `compat.st`。运行时令牌和生命周期由宿主管理。 |

## 错误处理与验收

`call` 的失败通过 `error.code` 区分。`PERMISSION_DENIED` 时提供权限入口，`PLUGIN_DISABLED` 或 `ACCESS_CHANGED` 时停止当前操作，`FOREGROUND_REQUIRED` 时回到前台，`BUSY` 时等用户完成前一请求，`CANCELLED` 时尊重取消。`INVALID_PARAMS` 表示字段不符合要求。不要为授权失败、冲突、取消或未知费用的操作自动重试。

在测试环境分别检查未授权、允许、使用中撤销、更换提供者、重启和停用原提供者。完整示例位于仓库 `examples/modules/workbench`、`examples/modules/phone` 和 `examples/modules/postcard`。
