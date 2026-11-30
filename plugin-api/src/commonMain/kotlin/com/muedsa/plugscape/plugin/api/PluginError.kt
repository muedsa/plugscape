package com.muedsa.plugscape.plugin.api

/** 宿主识别的插件调用失败类型，供搜索等流程区别处理超时、登录、限流和脚本错误。 */
sealed class PluginError(message: String, cause: Throwable? = null) : Exception(message, cause) {

    class Timeout(val method: String, cause: Throwable? = null) : PluginError(
        if (cause == null) "Plugin call timed out: $method" else "Plugin call exceeded its execution budget: $method",
        cause,
    )

    class Network(cause: Throwable? = null) : PluginError("Network error", cause)

    class AuthRequired(val page: PageSpec? = null) : PluginError("Authentication required")

    class RateLimited(val retryAfterMs: Long? = null) : PluginError("Rate limited")

    class Parse(cause: Throwable? = null) : PluginError("Parse error", cause)

    class NotFound : PluginError("Not found")

    class PermissionDenied(val permission: String) : PluginError("Permission denied: $permission")

    class PluginBug(val stack: String? = null, cause: Throwable? = null) : PluginError("Plugin bug", cause)

    class Unknown(cause: Throwable? = null) : PluginError("Unknown error", cause)
}
