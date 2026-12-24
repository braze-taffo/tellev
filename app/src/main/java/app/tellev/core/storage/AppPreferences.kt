package app.tellev.core.storage

import android.content.Context
import androidx.core.content.edit

/**
 * Lightweight app-level preferences backed by SharedPreferences, mirroring the
 * pattern in [app.tellev.core.security.AndroidKeystoreSecretStore]. Currently
 * tracks small app-wide migration, update-check and one-shot notice markers.
 */
class AppPreferences(
    context: Context,
    prefsName: String = "tellev_prefs",
) {
    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    var lastUpdateCheckEpochMs: Long
        get() = prefs.getLong(KEY_LAST_CHECK, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_CHECK, value).apply()

    /**
     * Whether every cold start checks for a new release. Defaults to true,
     * which is the behaviour existing installs already have; turning it off
     * only skips the automatic launch check — the manual check in 设置 → 关于
     * keeps working either way.
     */
    var autoUpdateCheckEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_UPDATE_CHECK, DEFAULT_AUTO_UPDATE_CHECK)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_UPDATE_CHECK, value).apply()

    /**
     * Theme preference stored as the enum name so the storage layer stays
     * independent of the UI-layer ThemeMode type; callers parse with
     * [app.tellev.ui.theme.parseThemeMode].
     */
    var themeModeName: String
        get() = prefs.getString(KEY_THEME_MODE, DEFAULT_THEME_MODE) ?: DEFAULT_THEME_MODE
        set(value) = prefs.edit().putString(KEY_THEME_MODE, value).apply()

    /**
     * Accent palette preference stored as the enum name so the storage layer
     * stays independent of the UI-layer ThemeAccent type; callers parse with
     * [app.tellev.ui.theme.parseThemeAccent]. Defaults to the Warm palette so
     * existing installs (which have no stored value) pick up the new look.
     */
    var themeAccentName: String
        get() = prefs.getString(KEY_THEME_ACCENT, DEFAULT_THEME_ACCENT) ?: DEFAULT_THEME_ACCENT
        set(value) = prefs.edit().putString(KEY_THEME_ACCENT, value).apply()

    /**
     * Chat bubble opacity (1 = opaque, 0 = fully transparent). Stored as a
     * float so Settings can expose it as a slider; defaults to the legacy
     * hardcoded bubble alpha so existing installs see no visual change.
     */
    var chatBubbleAlpha: Float
        get() = prefs.getFloat(KEY_CHAT_BUBBLE_ALPHA, DEFAULT_CHAT_BUBBLE_ALPHA)
        set(value) = prefs.edit().putFloat(KEY_CHAT_BUBBLE_ALPHA, value).apply()

    /**
     * 沉浸式聊天：开启后聊天页在拖动列表时收起顶栏/底栏/输入栏、滚回最底部
     * 或点击消息区恢复，同时三条栏使用紧凑尺寸、底部导航栏贴到屏幕最下沿。
     * 默认 false，保持现有安装的界面逐像素不变。
     */
    var chatImmersive: Boolean
        get() = prefs.getBoolean(KEY_CHAT_IMMERSIVE, DEFAULT_CHAT_IMMERSIVE)
        set(value) = prefs.edit().putBoolean(KEY_CHAT_IMMERSIVE, value).apply()

    /** Existing installs keep the classic interface until the user switches. */
    var interfaceStyleName: String
        get() = prefs.getString("interface_style", "Classic") ?: "Classic"
        set(value) = prefs.edit().putString("interface_style", value).apply()

    /** Chat message body size in sp. The old bodyLarge size is 16 sp. */
    var chatFontSizeSp: Int
        get() = prefs.getInt(KEY_CHAT_FONT_SIZE, DEFAULT_CHAT_FONT_SIZE).coerceIn(14, 20)
        set(value) = prefs.edit().putInt(KEY_CHAT_FONT_SIZE, value.coerceIn(14, 20)).apply()

    /**
     * 聊天页选角网格每行卡数（1~5）。默认 2 与旧版 GridCells.Adaptive(148dp)
     * 在手机上的实际列数一致，已有安装看不到变化。存储层只管数字，列数含义
     * 由 UI 层解释。
     */
    var chatPickerColumns: Int
        get() = prefs.getInt(KEY_CHAT_PICKER_COLUMNS, DEFAULT_CHAT_PICKER_COLUMNS).coerceIn(1, 5)
        set(value) = prefs.edit { putInt(KEY_CHAT_PICKER_COLUMNS, value.coerceIn(1, 5)) }

    /**
     * 聊天页选角排序规则，存枚举名（ChatPickerSort.name），由 UI 层解析；
     * 默认 NAME_ASC 与旧版按文件名排序的行为一致。
     */
    var chatPickerSortName: String
        get() = prefs.getString(KEY_CHAT_PICKER_SORT, DEFAULT_CHAT_PICKER_SORT) ?: DEFAULT_CHAT_PICKER_SORT
        set(value) = prefs.edit { putString(KEY_CHAT_PICKER_SORT, value) }

    /** 聊天页选角置顶的角色卡 id 集合。 */
    var chatPickerPinnedIds: Set<String>
        get() = prefs.getStringSet(KEY_CHAT_PICKER_PINNED, emptySet()).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet(KEY_CHAT_PICKER_PINNED, value) }

    /**
     * UI language as a BCP-47 tag (e.g. "en", "ja", "ko", "zh-CN"). An empty
     * string means "follow the system locale", which is the default so
     * existing installs see no change. Consumed by [app.tellev.core.i18n.AppLocale].
     */
    var languageTag: String
        get() = prefs.getString(KEY_LANGUAGE_TAG, DEFAULT_LANGUAGE_TAG) ?: DEFAULT_LANGUAGE_TAG
        set(value) = prefs.edit().putString(KEY_LANGUAGE_TAG, value).apply()

    /**
     * 微信手机模块的总开关。关闭时正文上下文不注入任何微信内容、微信侧的一切
     * 生成/写入停止，微信页面整体遮罩；数据保留，重新打开即恢复。默认 true，
     * 保持现有安装的行为。
     */
    var wechatEnabled: Boolean
        get() = prefs.getBoolean(KEY_WECHAT_ENABLED, DEFAULT_WECHAT_ENABLED)
        set(value) = prefs.edit().putBoolean(KEY_WECHAT_ENABLED, value).apply()

    fun shouldShowPresetLimitUpgradeNotice(
        firstInstallTime: Long,
        lastUpdateTime: Long,
    ): Boolean {
        val alreadyHandled = prefs.getBoolean(KEY_PRESET_LIMIT_NOTICE_HANDLED, false)
        val shouldShow = shouldShowOnceAfterUpdate(
            alreadyHandled = alreadyHandled,
            firstInstallTime = firstInstallTime,
            lastUpdateTime = lastUpdateTime,
        )
        // A clean install already receives the corrected defaults. Mark it now
        // so a later unrelated app update does not show this migration notice.
        if (!shouldShow && !alreadyHandled) markPresetLimitUpgradeNoticeHandled()
        return shouldShow
    }

    fun markPresetLimitUpgradeNoticeHandled() {
        prefs.edit().putBoolean(KEY_PRESET_LIMIT_NOTICE_HANDLED, true).apply()
    }

    /**
     * QQ group notice: shown once on the very first launch, whether that is a
     * fresh install or an update over an older version. The dialog closing
     * marks it handled; afterwards the group stays listed in 设置 → 关于.
     */
    fun shouldShowQqGroupNotice(): Boolean =
        !prefs.getBoolean(KEY_QQ_GROUP_NOTICE_HANDLED, false)

    fun markQqGroupNoticeHandled() {
        prefs.edit().putBoolean(KEY_QQ_GROUP_NOTICE_HANDLED, true).apply()
    }

    /**
     * 最后一次提示过「本次更新了什么」的版本号；空串 = 从未提示过。
     * 判定规则见 [app.tellev.core.guide.decideStartupGuide]。
     */
    var updateGuideShownVersion: String
        get() = prefs.getString(KEY_UPDATE_GUIDE_VERSION, "") ?: ""
        set(value) = prefs.edit().putString(KEY_UPDATE_GUIDE_VERSION, value).apply()

    /** 新手引导只对全新安装提示一次。 */
    var onboardingShown: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING_SHOWN, false)
        set(value) = prefs.edit().putBoolean(KEY_ONBOARDING_SHOWN, value).apply()

    /** 关掉更新指引：记下版本，下次只在版本再变时提示。 */
    fun markUpdateGuideShown(version: String) {
        updateGuideShownVersion = version
    }

    /**
     * 关掉新手引导：既标记引导看过，也把更新指引的版本记为当前版本——
     * 新装用户不该紧接着再看一次「本次更新了什么」。
     */
    fun markOnboardingShown(version: String) {
        onboardingShown = true
        updateGuideShownVersion = version
    }

    private companion object {
        const val KEY_LAST_CHECK = "last_update_check_ms"
        const val KEY_AUTO_UPDATE_CHECK = "auto_update_check"
        const val KEY_PRESET_LIMIT_NOTICE_HANDLED = "preset_limits_1_5_1_notice_handled"
        const val KEY_QQ_GROUP_NOTICE_HANDLED = "qq_group_notice_handled"
        const val KEY_UPDATE_GUIDE_VERSION = "update_guide_shown_version"
        const val KEY_ONBOARDING_SHOWN = "onboarding_guide_shown"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_THEME_ACCENT = "theme_accent"
        const val KEY_CHAT_BUBBLE_ALPHA = "chat_bubble_alpha"
        const val KEY_CHAT_FONT_SIZE = "chat_font_size_sp"
        const val KEY_CHAT_PICKER_COLUMNS = "chat_picker_columns"
        const val KEY_CHAT_PICKER_SORT = "chat_picker_sort"
        const val KEY_CHAT_PICKER_PINNED = "chat_picker_pinned_ids"

        /** 与旧版 Adaptive(148dp) 在手机上的实际列数一致。 */
        const val DEFAULT_CHAT_PICKER_COLUMNS = 2

        /** 与旧版按文件名排序的行为一致。 */
        const val DEFAULT_CHAT_PICKER_SORT = "NAME_ASC"
        const val KEY_LANGUAGE_TAG = "language_tag"
        const val KEY_WECHAT_ENABLED = "wechat_enabled"
        const val KEY_CHAT_IMMERSIVE = "chat_immersive"

        /** Defaults to off so an upgrade keeps the previous chat layout. */
        const val DEFAULT_CHAT_IMMERSIVE = false

        /** Defaults to on so an upgrade keeps the previous behaviour. */
        const val DEFAULT_WECHAT_ENABLED = true

        /** Defaults to on so an upgrade keeps the previous launch-check behaviour. */
        const val DEFAULT_AUTO_UPDATE_CHECK = true

        /** Literal "System" — the ThemeMode.System enum name, kept as a
         *  string so this layer does not depend on the UI enum. */
        const val DEFAULT_THEME_MODE = "System"

        /** Literal "Warm" — the ThemeAccent.Warm enum name; same rationale as
         *  [DEFAULT_THEME_MODE]. */
        const val DEFAULT_THEME_ACCENT = "Warm"

        /** Legacy hardcoded bubble alpha in ChatScreen; keep as default so
         *  existing installs see no visual change. */
        const val DEFAULT_CHAT_BUBBLE_ALPHA = 0.6f
        const val DEFAULT_CHAT_FONT_SIZE = 16

        /** Empty = follow the system locale. */
        const val DEFAULT_LANGUAGE_TAG = ""
    }
}

/** True when the app has been updated since install and this one-shot
 *  notice has not been shown/marked yet. Fresh installs (equal timestamps)
 *  never trigger it. */
internal fun shouldShowOnceAfterUpdate(
    alreadyHandled: Boolean,
    firstInstallTime: Long,
    lastUpdateTime: Long,
): Boolean = !alreadyHandled && lastUpdateTime > firstInstallTime
