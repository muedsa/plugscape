package com.muedsa.plugscape.plugin.runtime.install

enum class InstallErrorCode {
    INVALID_PACKAGE,
    UNSUPPORTED_API,
    HASH_MISMATCH,
    UPDATE_TARGET_MISMATCH,
    VERSION_CONFLICT,
    IO,
    VERIFY_FAILED,
}

/** 更新检查选中的插件和发行版本。下载包的清单必须同时与两者一致。 */
data class PluginUpdateTarget(val pluginId: String, val version: String)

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
