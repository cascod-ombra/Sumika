package io.github.cascodombra.sumika.anime.download

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheKeyFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import sun.misc.Unsafe

@OptIn(UnstableApi::class)
class CacheKeyFactoryTest {
    private val unsafe: Unsafe by lazy {
        Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe
    }

    /** Allocates a DataSpec without touching Android's stubbed Uri class in JVM unit tests. */
    private fun dataSpecWithKey(key: String?): DataSpec {
        val spec = unsafe.allocateInstance(DataSpec::class.java) as DataSpec
        if (key != null) {
            val field = DataSpec::class.java.getDeclaredField("key")
            unsafe.putObject(spec, unsafe.objectFieldOffset(field), key)
        }
        return spec
    }

    @Test
    fun prefixesDelegateKeyWithEpisodeId() {
        val delegate = CacheKeyFactory { spec -> spec.key ?: "https://cdn.example.com/shared.mp4" }
        val factoryEp1 = episodeCacheKeyFactory(1L, delegate)
        val factoryEp2 = episodeCacheKeyFactory(2L, delegate)
        val spec = dataSpecWithKey(null)

        val key1 = factoryEp1.buildCacheKey(spec)
        val key2 = factoryEp2.buildCacheKey(spec)

        assertEquals("ep1|https://cdn.example.com/shared.mp4", key1)
        assertEquals("ep2|https://cdn.example.com/shared.mp4", key2)
        assertNotEquals(key1, key2)
    }

    @Test
    fun prefixesDefaultFactoryCustomKeyWithEpisodeId() {
        val spec = dataSpecWithKey("shared-custom-key")
        val key1 = episodeCacheKeyFactory(10L).buildCacheKey(spec)
        val key2 = episodeCacheKeyFactory(20L).buildCacheKey(spec)

        assertEquals("ep10|shared-custom-key", key1)
        assertEquals("ep20|shared-custom-key", key2)
        assertNotEquals(key1, key2)
    }

    @Test
    fun episodeCacheKeyPrefixAndHelperFormat() {
        assertEquals("ep42|", episodeCacheKeyPrefix(42L))
        assertEquals("ep42|custom-key", episodeCacheKey(42L, "custom-key"))
    }
}
