package com.muedsa.plugscape

import android.app.Application
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.muedsa.plugscape.plugin.runtime.db.PluginDatabase

class PlugscapeApplication : Application() {
    /**
     * 进程内共享驱动与连接池。Activity 重建时，旧界面收尾的播放进度写入和新界面的查询
     * 可以继续使用同一个数据库。等首次有数据访问需求时再初始化。
     */
    internal val database: PluginDatabase by lazy {
        val driver = AndroidSqliteDriver(PluginDatabase.Schema, applicationContext, "plugscape.db")
        PluginDatabase(driver)
    }
}
