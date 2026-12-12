package com.muedsa.plugscape.ui.screens.sources

import com.muedsa.plugscape.plugin.api.CatalogConfig
import com.muedsa.plugscape.plugin.api.CatalogGroup
import com.muedsa.plugscape.plugin.api.CatalogOption
import com.muedsa.plugscape.plugin.api.PluginError
import com.muedsa.plugscape.plugin.api.PluginPageRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatalogFiltersTest {
    private val category = CatalogGroup(
        key = "category",
        title = "分类",
        required = true,
        options = listOf(CatalogOption("全部", "all", selected = true), CatalogOption("电影", "movie")),
    )

    @Test
    fun retriesConfigurationBeforeQueryingAndKeepsTheSelectionOnReturn() = runBlocking {
        val filters = CatalogFilters()
        assertNull(filters.querySelection)
        assertFalse(filters.loadConfig { error("暂时无法读取分类") })
        assertEquals("暂时无法读取分类", filters.error)
        assertNull(filters.querySelection)

        filters.retryConfig()
        filters.retryConfig()
        assertEquals(1, filters.attempt)
        assertNull(filters.error)
        assertNull(filters.querySelection)
        assertTrue(filters.loadConfig { CatalogConfig(listOf(category)) })
        assertEquals(mapOf("category" to listOf("all")), filters.querySelection)

        assertTrue(filters.select(category, "movie"))
        assertFalse(filters.select(category, "movie"))
        // 切回页签时不再调用配置接口，内容重试也继续使用用户刚选中的分类。
        assertFalse(filters.loadConfig { error("不应重复加载配置") })
        assertNull(filters.error)
        assertEquals(mapOf("category" to listOf("movie")), filters.querySelection)
    }

    @Test
    fun authenticationRetriesConfigurationAndAllowsAConfigWithoutGroups() = runBlocking {
        val filters = CatalogFilters()
        val page = PluginPageRef("fixture", "captcha")
        assertFalse(filters.loadConfig { throw PluginError.AuthRequired(page, "请先验证") })
        assertEquals("请先验证", filters.error)
        assertNull(filters.querySelection)
        assertNotNull(filters.auth).openOnce { target, retry ->
            assertEquals(page, target)
            retry()
            true
        }
        assertEquals(1, filters.attempt)
        assertNull(filters.auth)
        assertNull(filters.querySelection)
        assertTrue(filters.loadConfig { CatalogConfig() })
        assertEquals(emptyMap(), filters.querySelection)
    }

    @Test
    fun requiresASelectionBeforeInitialQueryAndAfterClearingMultipleOptions() = runBlocking {
        val filters = CatalogFilters()
        val single = category.copy(options = listOf(CatalogOption("电影", "movie")))
        val tags = CatalogGroup(
            key = "tags", title = "题材", required = true, multiple = true,
            options = listOf(CatalogOption("科幻", "sci-fi"), CatalogOption("冒险", "adventure")),
        )
        val optional = CatalogGroup(key = "year", title = "年份")
        assertTrue(filters.loadConfig { CatalogConfig(listOf(single, tags, optional)) })
        assertEquals(single, filters.missingRequired)
        assertNull(filters.querySelection)
        filters.select(single, "movie")
        assertEquals(tags, filters.missingRequired)
        assertNull(filters.querySelection)

        filters.select(tags, "sci-fi")
        filters.select(tags, "adventure")
        val submitted = assertNotNull(filters.querySelection)
        assertEquals(listOf("sci-fi", "adventure"), submitted["tags"])
        assertEquals(emptyList(), submitted["year"])
        filters.select(tags, "sci-fi")
        assertEquals(listOf("adventure"), filters.querySelection?.get("tags"))
        filters.select(tags, "adventure")
        assertNull(filters.querySelection)
        // 新选择不能原地改写分页或认证重试持有的已提交快照。
        assertEquals(listOf("sci-fi", "adventure"), submitted["tags"])
    }

    @Test
    fun requiredGroupWithoutOptionsCanReloadConfiguration() = runBlocking {
        val filters = CatalogFilters()
        assertFalse(filters.loadConfig { CatalogConfig(listOf(category.copy(options = emptyList()))) })
        assertTrue(assertNotNull(filters.error).contains(category.title))
        assertNull(filters.querySelection)
        filters.retryConfig()
        assertTrue(filters.loadConfig { CatalogConfig(listOf(category)) })
        assertEquals(listOf("all"), filters.querySelection?.get("category"))
    }

    @Test
    fun cancelledConfigurationDoesNotBecomeAnErrorOrAllowQueries() = runBlocking {
        val filters = CatalogFilters()
        assertFailsWith<CancellationException> {
            filters.loadConfig { throw CancellationException("离开目录") }
        }
        // 模拟加载被取消后，插件仍正常返回。过期配置不能让首屏查询获得可用参数。
        assertFailsWith<CancellationException> {
            coroutineScope {
                filters.loadConfig {
                    cancel()
                    CatalogConfig()
                }
            }
        }
        assertNull(filters.config)
        assertNull(filters.error)
        assertNull(filters.querySelection)
        assertTrue(filters.loadConfig { CatalogConfig() })
    }
}
