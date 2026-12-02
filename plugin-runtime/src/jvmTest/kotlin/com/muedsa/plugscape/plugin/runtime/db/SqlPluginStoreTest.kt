package com.muedsa.plugscape.plugin.runtime.db

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleaseOrigin
import com.muedsa.plugscape.core.ReleaseRef
import com.muedsa.plugscape.core.ReleaseRepositoryRef
import com.muedsa.plugscape.core.VersionedReleaseAssetName
import com.muedsa.plugscape.plugin.runtime.install.PluginVersionRecord
import com.muedsa.plugscape.plugin.runtime.install.SqlPluginVersionStore
import com.muedsa.plugscape.plugin.runtime.install.VersionStatus
import com.muedsa.plugscape.plugin.runtime.update.PluginUpdateState
import com.muedsa.plugscape.plugin.runtime.update.ReleaseUpdateCandidate
import com.muedsa.plugscape.plugin.runtime.update.SqlPluginUpdateStore
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class SqlPluginStoreTest {

    @Test
    fun versionStoreRoundTrip() {
        val database = database()
        val store = SqlPluginVersionStore(database)
        val record = PluginVersionRecord(
            pluginId = "com.example.a",
            installId = "1.0.0-abcdef123456",
            version = "1.0.0",
            installPath = "/plugins/com.example.a/versions/1.0.0-abcdef123456",
            bundleSha256 = "a".repeat(64),
            sourceUrl = "https://example.com/a.zip",
            sourceRef = "v1.0.0",
            status = VersionStatus.ACTIVE,
            installedAt = 1000L,
        )

        store.upsert(record)
        val loaded = store.all().single()
        assertEquals(record.installId, loaded.installId)
        assertEquals(VersionStatus.ACTIVE, loaded.status)

        store.upsert(record.copy(status = VersionStatus.PREVIOUS))
        assertEquals(VersionStatus.PREVIOUS, store.all().single().status)

        store.remove(record.pluginId, record.installId)
        assertEquals(emptyList(), store.all())
    }

    @Test
    fun failedActivationKeepsThePreviousActiveVersion() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            PluginDatabase.Schema.create(driver).value
            val store = SqlPluginVersionStore(PluginDatabase(driver))
            val initial = PluginVersionRecord(
                pluginId = "com.example.atomic",
                installId = "1.0.0-abcdef123456",
                version = "1.0.0",
                installPath = "/plugins/com.example.atomic/versions/1.0.0-abcdef123456",
                bundleSha256 = "a".repeat(64),
                status = VersionStatus.ACTIVE,
                installedAt = 1L,
            )
            store.activate(initial)
            // 模拟旧版降级后、新版写入时的数据库错误。
            driver.execute(
                null,
                """
                CREATE TRIGGER fail_activation BEFORE INSERT ON plugin_version
                WHEN new.version = '1.1.0'
                BEGIN
                    SELECT RAISE(ABORT, 'test activation failure');
                END
                """.trimIndent(),
                0,
            ).value

            val next = initial.copy(installId = "1.1.0-fedcba654321", version = "1.1.0", installedAt = 2L)
            assertFailsWith<SQLException> { store.activate(next) }
            assertEquals(listOf(initial), store.all())
        } finally {
            driver.close()
        }
    }

    @Test
    fun updateStoreRoundTrip() {
        val database = database()
        val store = SqlPluginUpdateStore(database)

        val candidate = PluginUpdateState(
            pluginId = "com.example.a",
            latestVersion = "1.1.0",
            latestUrl = "https://github.com/example/a/archive/v1.1.0.zip",
            sourceKind = "GIT",
            sourceUrl = "https://github.com/example/a",
            sourceRef = "v1.1.0",
            lastCheckedAt = 100L,
        )
        store.putPlugin(candidate)

        assertEquals(candidate, store.plugin(candidate.pluginId))
        assertNull(store.plugin("missing"))
    }

    @Test
    fun structuredReleaseSourceRoundTripsAlongsideLegacyRecords() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            PluginDatabase.Schema.create(driver).value
            val database = PluginDatabase(driver)
            val repository = ReleaseRepositoryRef("gitee", "owner/plugin", "https://gitee.com/owner/plugin")
            val release = ReleaseRef(repository, "11", "v1.0.0")
            val ref = ReleaseAssetRef(release, "22", "my-plugin-v1.0.0.zip")
            val origin = ReleaseOrigin(ref, VersionedReleaseAssetName("my-plugin-v", ".zip"))
            val version = PluginVersionRecord(
                pluginId = "com.example.release",
                installId = "1.0.0-abcdef123456",
                version = "1.0.0",
                installPath = "/plugins/com.example.release/versions/1.0.0-abcdef123456",
                bundleSha256 = "a".repeat(64),
                sourceUrl = repository.webUrl,
                sourceRef = release.tag,
                status = VersionStatus.ACTIVE,
                installedAt = 1000L,
                releaseOrigin = origin,
            )
            val legacy = version.copy(pluginId = "com.example.legacy", sourceRef = "main", releaseOrigin = null)
            val versions = SqlPluginVersionStore(database)
            versions.upsert(legacy)
            versions.upsert(version)
            assertEquals(setOf(version, legacy), SqlPluginVersionStore(database).all().toSet())

            val next = release.copy(key = "12", tag = "v1.1.0")
            val state = PluginUpdateState(
                pluginId = version.pluginId,
                latestVersion = "1.1.0",
                sourceUrl = repository.webUrl,
                sourceRef = next.tag,
                sourceKind = "RELEASE",
                lastCheckedAt = 2000L,
                releaseUpdate = ReleaseUpdateCandidate(origin, next),
            )
            SqlPluginUpdateStore(database).putPlugin(state)
            assertEquals(state, SqlPluginUpdateStore(database).plugin(version.pluginId))
        } finally {
            driver.close()
        }
    }

    private fun database(): PluginDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        PluginDatabase.Schema.create(driver).value
        return PluginDatabase(driver)
    }
}
