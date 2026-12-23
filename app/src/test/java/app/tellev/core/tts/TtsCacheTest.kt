package app.tellev.core.tts

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 落盘缓存：全局按 provider+voice+emotion+text 命中，联系人试听按 contact+…命中并随联系人清理。 */
class TtsCacheTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun cache() = TtsCache(temporary.newFolder())

    @Test
    fun globalCacheMatchesSameProviderVoiceEmotionTextOnly() {
        val cache = cache()
        val stored = cache.store("local", "软糯萝莉.wav", 0.6, "你好呀", byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), cache.lookup("local", "软糯萝莉.wav", 0.6, "你好呀")?.readBytes())
        assertEquals(stored.absolutePath, cache.lookup("local", "软糯萝莉.wav", 0.6, "你好呀")?.absolutePath)
        assertNull(cache.lookup("local", "软糯萝莉.wav", 0.8, "你好呀"))
        assertNull(cache.lookup("local", "软糯萝莉.wav", 0.6, "再见"))
        assertNull(cache.lookup("local", "甜美萌妹.wav", 0.6, "你好呀"))
    }

    @Test
    fun providersNeverServeEachOthersClips() {
        val cache = cache()
        cache.store("local", "软糯萝莉.wav", 0.6, "你好呀", byteArrayOf(1, 2, 3))
        // 同一 voice+text 在另一个引擎下必须重新合成，不能命中 IndexTTS 的音频。
        assertNull(cache.lookup("voxcpm2", "软糯萝莉.wav", 0.6, "你好呀"))
        cache.store("voxcpm2", "软糯萝莉.wav", 0.6, "你好呀", byteArrayOf(9))
        assertArrayEquals(byteArrayOf(9), cache.lookup("voxcpm2", "软糯萝莉.wav", 0.6, "你好呀")?.readBytes())
        assertArrayEquals(byteArrayOf(1, 2, 3), cache.lookup("local", "软糯萝莉.wav", 0.6, "你好呀")?.readBytes())
    }

    @Test
    fun contactCacheIsScopedPerContactAndClearedWithIt() {
        val cache = cache()
        cache.storeContact("alice", "local", "软糯萝莉.wav", 0.6, "试听文本", byteArrayOf(7, 8))
        assertArrayEquals(
            byteArrayOf(7, 8),
            cache.lookupContact("alice", "local", "软糯萝莉.wav", 0.6, "试听文本")?.readBytes(),
        )
        assertNull(cache.lookupContact("bob", "local", "软糯萝莉.wav", 0.6, "试听文本"))
        // Global cache is a separate scope: a contact preview does not pollute chat playback.
        assertNull(cache.lookup("local", "软糯萝莉.wav", 0.6, "试听文本"))

        cache.clearContact("alice")
        assertNull(cache.lookupContact("alice", "local", "软糯萝莉.wav", 0.6, "试听文本"))
    }

    @Test
    fun cacheKeyIsDeterministicAndSeparatesFields() {
        val first = TtsCache.cacheKey("local", "v.wav", 0.6, "abc")
        val second = TtsCache.cacheKey("local", "v.wav", 0.6, "abc")
        assertEquals(first, second)
        // Field boundaries matter: whole "localv.wav0.6abc"-style collisions are not produced.
        assertNotNull(TtsCache.cacheKey("local", "v.wav", 0.6, "abc"))
        assertFalse(TtsCache.cacheKey("local", "v.wav", 0.6, "abc") == TtsCache.cacheKey("local", "v.wav0.6", 0.6, "abc"))
    }

    @Test
    fun voxcpm2EntriesAreSeparatedByCfgAndTimesteps() {
        val cache = cache()
        cache.store("voxcpm2", "vox.wav", 0.0, "你好呀", byteArrayOf(1), cfgValue = 2.0, timesteps = 10)
        // 同文本同音色但参数不同 = 不同缓存条目，互不污染（参数参与结果缓存 key）。
        assertNotNull(cache.lookup("voxcpm2", "vox.wav", 0.0, "你好呀", cfgValue = 2.0, timesteps = 10))
        assertNull(cache.lookup("voxcpm2", "vox.wav", 0.0, "你好呀", cfgValue = 2.5, timesteps = 10))
        assertNull(cache.lookup("voxcpm2", "vox.wav", 0.0, "你好呀", cfgValue = 2.0, timesteps = 12))
        assertNull(cache.lookup("voxcpm2", "vox.wav", 0.0, "你好呀"))
        // IndexTTS 老路径不传参数：key 布局不变，旧缓存条目仍然命中。
        cache.store("local", "v.wav", 0.6, "abc", byteArrayOf(2))
        assertNotNull(cache.lookup("local", "v.wav", 0.6, "abc"))
    }
}
