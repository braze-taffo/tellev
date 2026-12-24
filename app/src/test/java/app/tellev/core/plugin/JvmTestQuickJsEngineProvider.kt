package app.tellev.core.plugin

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * 专用于 JVM 单元测试（Windows/macOS/Linux）的真实 QuickJS 引擎提供者。
 * 生产 Android APK 使用 16KB 页对齐的 `AndroidQuickJsEngineProvider`（`wang.harlon.quickjs:wrapper-android`），
 * 两者执行完全同一份 `PluginJsRuntime` SDK 引导与事件循环代码。
 */
object JvmTestQuickJsEngineProvider : JsEngineProvider {
    override fun create(pluginId: String, memoryLimitBytes: Long): JsEngineHandle {
        val qjs = QuickJs.create(Dispatchers.Unconfined)
        qjs.memoryLimit = memoryLimitBytes
        return object : JsEngineHandle {
            override fun bindFunction(name: String, fn: (Array<Any?>) -> Any?) {
                qjs.function(name) { args ->
                    val arr: Array<Any?> = Array(args.size) { i -> args[i] }
                    val res = fn(arr)
                    if (res === Unit) Unit else res
                }
            }

            override fun evaluate(script: String) {
                runBlocking { qjs.evaluate<Any?>(script) }
            }

            override fun destroy() {
                qjs.close()
            }
        }
    }
}
