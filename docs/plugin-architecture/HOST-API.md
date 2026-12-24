# 第五轮插件接口速查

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

用 `node plugin-sdk/tools/validate-plugin.mjs <目录>` 校验，用 `node plugin-sdk/tools/package-plugin.mjs <目录> <输出.tvplugin>` 打包。第五轮沿用原应用版本，`minHostVersion` 不能区分同版本的旧包。开发时使用本分支 APK，兼容旧包时还需处理服务缺失。

## 两类接口

- 在 `provides` 里声明要提供的业务服务。接管 `app.home`、`chat.ui`、`settings.ui`、`creation.ui`、`social.wechat.ui` 需要入口 `ui`、`ui.register`、`service.replace`，由用户选择连接。页面通过 `window.tellev.plugin.params.route` 获取具体入口。插件也可独立提供逻辑服务，用 `ctx.provide` 或 `ctx.provideStream` 注册。
- `host.*` 是宿主共用接口，放在 `optional` 或 `requires`。它们可以被调用，不能由插件注册或重定向。间接调用时中枢核对调用方和上游每个插件的授权。原生界面所需的额外权限取决于该界面实际执行的操作。
- `host.panel`、`host.files`、`host.clipboard`、`host.audio` 需要当前前台页面参与调用。文件、剪贴板和语音操作会询问用户。请求被取消、页面关闭或授权变化时保留用户未保存的输入。
- 业务服务的消费者单独连接优先于全局连接，再由中枢自动选择。明确指定的模型、兼容运行时等失效时，停止该调用。设置、创作和微信可退回仍有授权的内置页。用户可从插件中心改连接。

## 共享数据

下表列出 `service.call` 之外的权限。调用时以 `action` 选择操作。分页接口使用 `offset` 和 `limit`，默认 50，最多 200，返回 `items`、`total`、`hasMore`。`revision` 是不透明的版本号，必须从读取结果原样带回。遇到 `CONFLICT`，保留本地编辑，让用户重新载入或另存。禁止循环重试覆盖。涉及 `confirm:true` 的删除先向用户确认。

| 接口与操作 | 所需权限和关键字段 |
| --- | --- |
| `host.library` | 操作形如 `character.read`、`worldbook.import`、`preset.update`。`list/read/export` 需要对应 `.read`。`create/import` 需要 `.write` 和 `data`。`update/delete` 同时需要读写权限、`id`、`revision`，更新带 `patch`，删除带 `confirm:true`。预设可带 `category`，新增时带 `name`。`import/export` 使用外部 JSON，`read/update` 使用内部数据模型。 |
| `host.creation` | 总是需要 `creation.read`。`list/read/source.read/cover.read` 读取草稿、原文或封面。写操作另需 `creation.write`。`create` 带 `kind`，取 `character` 或 `worldbook`，可带 `data`。`update/delete/source.write/cover.write` 带 `id` 和 `revision`，分别附 `patch`、`confirm:true`、`text` 或 `base64`。 |
| `host.creation` 关联与发布 | `fromCharacter/fromWorldBook` 带来源 `id` 和对应库的读取权限。`publish` 带 `id`、`revision`、`kind`，另需目标库的读写权限。已有发布目标还需先读目标，传入 `artifactRevision`。返回 `artifactId` 和新草稿版本。 |
| `host.conversation` | `chat.read` 可调用 `list/current/history/variable.get`，`list` 可按 `characterId` 过滤。`history` 返回 `sessionId` 和 `revision`。修改另需 `chat.write`，传入会话与版本。`rename` 用 `title`，`message.append` 用 `role/name/content`，`message.edit/delete` 用 `messageId` 和 `content` 或 `confirm:true`。`variable.get/set/delete` 用 `key`，设置带 `value`，全局变量用 `scope:"global"` 和字符串值，不传会话版本。生成中的会话拒绝并发改写。 |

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

## 模拟微信

`host.wechat` 需要 `wechat.read`。除全局设置外，每份记录对应当前故事的 `sessionId`。先 `read`，再带回读取到的 `sessionId`。未选会话会返回 `NO_SESSION`，旧会话会返回 `STALE_SESSION`。页面可以用 `window.tellev.ui.openHostRoute('chat')` 引导用户选对话。用户关闭「使用微信」后停止写入和生成。

| 操作 | 额外权限和参数 |
| --- | --- |
| `read / update` | 读取返回 `sessionId, revision, data`。更新需 `wechat.write`，传 `revision` 和 `patch`，可修改联系人、聊天、动态、用户信息、时间和会话设置。用对象 ID 保留关联，媒体路径由宿主管理。 |
| `settings.read / settings.update` | 需要 `settings.manage`，更新另需 `wechat.write` 和 `revision, patch`。只共享非凭据字段。 |
| `sync` | `wechat.write, chat.read`，将当前正文的微信内容同步到手机。反向联动使用所选 `social.wechat.ui` 插件的 `wechat.read, chat.read, prompt.modify, service.call`，并受用户微信总开关控制。允许后微信信息可能随正文发给所选模型。 |
| `reply / moments.refresh / contacts.generate` | `wechat.write, chat.read, character.read, worldbook.read, llm.invoke, network`。回复需 `chatId`。生成的联系人供用户选用。调用前说明可能产生费用。 |
| `media.read / avatar.set` | `media`。读取指定 `kind`，取 `self`、`avatar`（`contactId`）、`message`（`chatId, messageId`）或 `moment`（`postId, imageId`）。设置头像另需 `wechat.write`，带 `revision, handle`，省略 `contactId` 表示自己。 |
| `message.media / moment.media` | `wechat.write, media`，传对应消息或动态图片标识。实际生成由选中的媒体服务处理。 |

## 设置与受控面板

`host.settings` 都需要 `storage`。所有配置操作使用有限字段，不返回现有 API 密钥。配置有凭据的供应商时，插件不可把密钥改送到另一个地址。

| `action` | 附加授权与参数 |
| --- | --- |
| `appearance.read / appearance.write` | 分别需 `settings.read` 和 `settings.write`。用 `key, value` 修改 `themeMode`、`themeAccent`、`interfaceStyle`、`chatBubbleAlpha`、`chatFontSizeSp` 或 `chatImmersive`。 |
| `app.read / app.update` | `settings.manage`。可改 `languageTag`、`wechatEnabled` 和 `autoUpdateCheckEnabled`，更改自动更新开关另需 `network`。 |
| `provider.list / create / update / delete / select / test / models` | `provider.manage`。已有项传 `id`。自定义项支持 `name, baseUrl, model, options`。传 `baseUrl`、测试连接和获取模型另需 `network`。内置供应商只能通过此接口改模型。 |
| `preset.list / select / update` | `preset.read`，选择或更新加 `preset.write`。传 `id, category`，更新另传 `key, value`，可调 `temperature, topP, topK, maxTokens, maxContextTokens`。 |
| `persona.list / create / update / delete` | `persona.manage`，使用 `name, description` 和已有项的 `id`。 |
| `media.read / media.update` | `media.manage`。更新传 `key, value`，可能恢复生成任务，另需 `media, network`。用 `activePresetName` 选择配置档。开关、媒体类型、美化包和超时等选项只改当前档。 |

`host.panel` 接受 `{route}`，需前台页面、`ui.register, storage`，返回 `{opened:true}`。宿主显示来源插件，用户直接与 Android 控件交互。打开面板不附送权限。

| `route` | 额外权限 |
| --- | --- |
| `settings` | 依授权显示各分区。管理凭据需 `secrets.manage`，备份和恢复需 `backup.manage, files`。 |
| `settings/providers` | `provider.manage, secrets.manage` |
| `settings/imagegen` | `media.manage, media, secrets.manage, network` |
| `settings/tts` | `settings.manage, provider.manage, secrets.manage, media, network`。使用宿主语音设置页，凭据留在宿主。 |
| `creation/home` | `creation.read`。编辑、导入、发布和生成分别检查所需授权。 |
| `wechat` | `wechat.read, wechat.write, chat.read, character.read`。向正文写回时间或删除正文媒体另需 `chat.write`，从预设库复制配置需 `preset.read`，旧版微信预设迁入主库需 `preset.write, settings.manage`，合成语音需 `media, network`。 |

## 网络、文件和兼容引擎

| 服务 | 调用约定 |
| --- | --- |
| `host.network` | `network`。`url` 使用 HTTPS，HTTP 限本机和 Android 模拟器宿主地址。可传 `method, headers, mime` 和 `text` 或 `base64`。请求不继承宿主身份，不自动跟随重定向。`call` 返回 `status, ok, mime` 和 `text` 或 `base64`，`stream` 顺序发出 `meta/delta/done`。 |
| `host.resources` | `media`。`create` 用 `mime` 和 `text` 或 `base64` 返回带 `handle` 的描述。`read` 使用 `handle, offset, limit`，默认 256 KiB，最大 1 MiB，返回 `mime, base64, size, next`。所有者可用 `grant` 和 `pluginId` 授予读取，用 `release` 注销。传 `res://` 句柄，勿传任意路径。 |
| `host.files` | `ui.register, files`。`open` 让用户选择文件，返回 `mime, size, base64`。`save` 传 `name` 和 `text` 或 `base64`，由用户选择保存位置。单次二进制传输上限 8 MiB。 |
| `host.clipboard` | `ui.register, clipboard`。`read` 返回 `text`，`write` 传 `text`，最多 65,536 个 UTF-16 单元。 |
| `host.audio` | `ui.register, microphone`。`recognize` 调起系统语音识别，返回 `text`。设备需有可用识别服务。 |
| `host.compat` | `compat.invoke`。`ejs.evaluate` 传 `request:{template}`，使用独立的模板环境。`mvu.initialize` 传 `source`。`st.script` 传 `script`，还需 `storage, chat.read, chat.write, character.read, prompt.modify` 及可用的 `compat.st`。运行时令牌和生命周期由宿主管理。 |

## 错误处理与验收

`call` 的失败通过 `error.code` 区分。`PERMISSION_DENIED` 时提供权限入口，`PLUGIN_DISABLED` 或 `ACCESS_CHANGED` 时停止当前操作，`FOREGROUND_REQUIRED` 时回到前台，`BUSY` 时等用户完成前一请求，`CANCELLED` 时尊重取消。`INVALID_PARAMS` 表示字段不符合要求。不要为授权失败、冲突、取消或未知费用的操作自动重试。

在测试环境分别检查未授权、允许、使用中撤销、更换提供者、重启和停用原提供者。完整示例位于仓库 `examples/modules/workbench`、`examples/modules/phone` 和 `examples/modules/postcard`。
