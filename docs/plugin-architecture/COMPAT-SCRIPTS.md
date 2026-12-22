# ST 扩展和酒馆助手脚本

## 运行入口

| 服务 | 默认插件 | 接管范围 |
| --- | --- | --- |
| `compat.st` | `tellev.compat.st` | 扩展管理页安装的 ST 扩展、原始 STScript、已注册的斜杠命令 |
| `compat.tavern-helper` | `tellev.compat.tavern-helper` | 当前角色卡和预设合并的隔离脚本及其事件 |

宿主在内部设置脚本来源，安装包中的清单不能把 ST 扩展标记为角色脚本。两个服务可以分开绑定。官方插件使用原来的 WebView 及令牌、网络、文件、扩展权限边界。第三方处理器在自身的插件环境里解释收到的脚本，宿主不会同时执行一份原生副本，也不会向它发送原生 WebView 的令牌。脚本引擎替换不提供原生 WebView 的直接访问权。

## 授权与路由

在插件管理器中启用所需服务并选择提供者。提供者需要 `chat.read`、`chat.write`、`character.read`、`prompt.modify`、`storage`，第三方还需要 `service.replace`。从仅登记这些模块的旧版本升级时，用户需另行确认新增敏感权限。原有扩展的权限决定和运行引擎授权分开保存。由于替代引擎会接收脚本源码以及相关上下文，只应选择可信插件。

只有宿主可以发起下表中的请求。实现方在清单的 `provides` 内声明服务，用 `ctx.provide("compat.st", async params => { ... })` 或对应的助手服务注册处理器。每个请求均有 `action` 字段。

| action | 附加参数 | 返回值 |
| --- | --- | --- |
| `load` | `extensionId`、`manifest`、`source` | 处理器成功接管后返回 `{loaded: true}` |
| `unload` | `extensionId` | 释放关联脚本、回调和计时器后返回 `{}` |
| `event` | `event` 包含 `name`、可选 `extensionId` 和 `payload` | `{}` |
| `mutableEvent` | 同上，`event.payload.args` 为可编辑参数数组 | `{payload: {args: [...]}}` 或返回 `{}` 保留原参数 |
| `script` | `script` 为完整 STScript，仅 ST 服务 | `{handled: true, output: "...", metadata: {}}` |
| `slash` | `input` 含 `commandName`、`rawInput`、`args`，仅 ST 服务 | 与 `script` 相同 |

处理器按服务管理多个 `extensionId`，每个事件对每个已接管的服务发一次。原生 WebView 在自身安全边界内分发事件。用户切换提供者后，原提供者如仍有授权，仅可收到带原脚本 ID 的清理请求。撤权、服务失效和禁用后不再向该提供者发起请求。插件应在自身停用时释放所持资源，不要依赖最终一定收到 `unload`。

## 恢复与验证

运行时在内存中记录当前仍需运行的脚本。插件启动尚未结束、暂时禁用、撤权或目标失效时，宿主保留登记但不执行脚本。恢复权限或重新选择有效提供者后自动装载。用户显式卸载或原会话销毁后删除对应登记，过期的会话清理任务不能卸载新登记。MVU 或 EJS 的原生开关变化时会重建相关原生环境。

自动测试 `StCompatRoutingTest` 用真实 QuickJS 插件与模拟原生运行时验证服务切换、权限撤销、启动恢复和清理。Android 设备验收应另行验证实际 WebView、角色脚本及扩展 UI。
