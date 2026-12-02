package com.muedsa.plugscape.plugin.runtime.install

import com.muedsa.plugscape.core.ReleaseOrigin

enum class InstallErrorCode {
    INVALID_PACKAGE,
    UNSUPPORTED_API,
    HASH_MISMATCH,
    UPDATE_TARGET_MISMATCH,
    VERSION_CONFLICT,
    IO,
    VERIFY_FAILED,
}

/** 更新必须匹配清单 ID 和版本。发布附件更新还要确认安装期间绑定的来源未被更改。 */
data class PluginUpdateTarget(
    val pluginId: String,
    val version: String,
    val releaseOrigin: ReleaseOrigin? = null,
)

class InstallException(
    val code: InstallErrorCode,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** 安装服务返回的结果，供宿主显示具体错误或刷新已安装版本。协程取消沿原调用链传播。 */
sealed interface InstallOutcome {
    data class Success(val record: PluginVersionRecord) : InstallOutcome

    data class Failure(val code: InstallErrorCode, val message: String) : InstallOutcome
}
