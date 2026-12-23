package app.tellev.core.tts

import android.content.Context

/**
 * 随 APK 打包的本机部署安装提示词（中文原文，合并了「从零安装引擎 + OpenAI 兼容服务」）。
 * 文本很长，界面只提供一键复制，不在手机上展开。
 */
const val TTS_INSTALL_PROMPT_INDEX_ASSET = "guide/tts/install-index-tts.md"
const val TTS_INSTALL_PROMPT_VOXCPM2_ASSET = "guide/tts/install-voxcpm2.md"

/** 当前服务商对应的安装提示词资产路径；未知/旧 provider id 按 IndexTTS 处理。 */
fun ttsInstallPromptAsset(provider: String?): String =
    if (normalizeTtsProvider(provider) == TTS_PROVIDER_VOXCPM2) TTS_INSTALL_PROMPT_VOXCPM2_ASSET
    else TTS_INSTALL_PROMPT_INDEX_ASSET

/** 读取当前服务商对应的安装提示词全文（UTF-8）。读取失败由调用方兜底提示。 */
fun loadTtsInstallPrompt(context: Context, provider: String?): String =
    context.assets.open(ttsInstallPromptAsset(provider)).bufferedReader(Charsets.UTF_8).use { it.readText() }