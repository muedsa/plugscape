package com.muedsa.plugscape.core

import kotlinx.coroutines.flow.StateFlow

/** 共享界面使用的发布信息。大小存在时，当前平台拥有可校验并交给系统安装的附件。 */
data class AppUpdateRelease(
    val version: String,
    val notes: String,
    val pageUrl: String,
    val packageSize: Long?,
)

enum class AppUpdatePhase {
    IDLE,
    CHECKING,
    CURRENT,
    AVAILABLE,
    DOWNLOADING,
    VERIFYING,
    READY,
    OPENING_INSTALLER,
    PERMISSION_REQUIRED,
    INSTALLER_OPENED,
}

/** 失败保留原阶段与候选，让用户能重试原步骤或查看官方发布页。 */
data class AppUpdateState(
    val phase: AppUpdatePhase = AppUpdatePhase.IDLE,
    val release: AppUpdateRelease? = null,
    val percent: Int? = null,
    val error: String? = null,
    /** 已有待安装包时查到的较新版本，由用户选择是否切换。 */
    val newerVersion: String? = null,
) {
    val busy: Boolean get() = when (phase) {
        AppUpdatePhase.CHECKING, AppUpdatePhase.DOWNLOADING, AppUpdatePhase.VERIFYING,
        AppUpdatePhase.OPENING_INSTALLER -> true
        else -> false
    }
}

/** 检查可由后台发起。下载和安装仅由界面中的明确操作触发。 */
interface AppUpdateGateway {
    val currentVersion: String
    val releasesUrl: String
    val state: StateFlow<AppUpdateState>

    suspend fun check()
    suspend fun selectNewer(version: String)
    suspend fun download()
    suspend fun install()
}
