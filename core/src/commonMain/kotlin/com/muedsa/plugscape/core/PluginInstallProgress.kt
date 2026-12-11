package com.muedsa.plugscape.core

/** 安装流程的实际阶段。下载百分比只在响应提供可信的正文长度时更新。 */
sealed interface PluginInstallProgress {
    data object ReadingZip : PluginInstallProgress
    data object CancellingZipRead : PluginInstallProgress
    data object ResolvingPackage : PluginInstallProgress
    data class Downloading(val percent: Int? = null) : PluginInstallProgress
    data object PreparingPackage : PluginInstallProgress
    data object ActivatingPlugin : PluginInstallProgress
}

/** 回调随安装任务执行，接收方需要允许从 I/O 线程报告进度。 */
typealias PluginInstallProgressListener = (PluginInstallProgress) -> Unit
