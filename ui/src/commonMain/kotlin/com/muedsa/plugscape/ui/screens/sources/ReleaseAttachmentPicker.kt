package com.muedsa.plugscape.ui.screens.sources

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muedsa.plugscape.core.PluginRelease
import com.muedsa.plugscape.core.PluginReleaseCatalog
import com.muedsa.plugscape.core.ReleaseAsset
import com.muedsa.plugscape.core.ReleaseAssetRef
import com.muedsa.plugscape.core.ReleaseRef
import com.muedsa.plugscape.core.ReleaseRepositoryRef
import com.muedsa.plugscape.core.runCatchingCancellable
import com.muedsa.plugscape.ui.components.PlugscapeTextField
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.rememberTvRowFocus
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/** 安装进度替换表单时保留仓库、已查询的发行版与附件，失败后可以原样返回编辑。 */
internal class ReleaseAttachmentPickerState(
    defaultProviderId: String,
    initialRepository: ReleaseRepositoryRef?,
    val lockedRelease: ReleaseRef?,
) {
    var providerId by mutableStateOf(initialRepository?.providerId ?: defaultProviderId)
    var input by mutableStateOf(initialRepository?.webUrl.orEmpty())
    var invalidRepository by mutableStateOf(false)
    var selectedAsset by mutableStateOf<ReleaseAssetRef?>(null)
    var query by mutableStateOf(
        (lockedRelease?.repository ?: initialRepository)?.let { ReleaseAttachmentQuery(it, lockedRelease) },
    )

    fun setRepository(repository: ReleaseRepositoryRef?, invalid: Boolean = false) {
        selectedAsset = null
        invalidRepository = invalid
        query = repository?.let { ReleaseAttachmentQuery(it) }
    }
}

/** 重新查询同一个仓库时创建新实例，离开的查询无法覆盖当前附件选择。 */
internal class ReleaseAttachmentQuery(val repository: ReleaseRepositoryRef, val lockedRelease: ReleaseRef? = null) {
    var initialized by mutableStateOf(false)
    var releases by mutableStateOf<List<PluginRelease>>(emptyList())
    var nextCursor by mutableStateOf<String?>(null)
    var chosenRelease by mutableStateOf(lockedRelease)
    var assets by mutableStateOf<List<ReleaseAsset>?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var retry by mutableStateOf<(suspend () -> Unit)?>(null)
}

/** 旧来源可预填仓库，更新缺少匹配附件时则固定发行版，只允许选择它上传的 ZIP。 */
@Composable
internal fun ReleaseAttachmentPicker(
    catalog: PluginReleaseCatalog,
    state: ReleaseAttachmentPickerState,
    isTv: Boolean,
) {
    val lockedRelease = state.lockedRelease
    if (lockedRelease != null) {
        Text(lockedRelease.repository.webUrl, style = MaterialTheme.typography.bodySmall)
        Text("发行版 ${lockedRelease.tag}")
    } else {
        val focus = rememberTvRowFocus(isTv, catalog.providers.map { it.id }, state.providerId)
        Row(modifier = focus.group, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            catalog.providers.forEachIndexed { index, provider ->
                FilterChip(
                    selected = provider.id == state.providerId,
                    onClick = {
                        if (state.providerId != provider.id) {
                            state.providerId = provider.id
                            state.setRepository(null)
                        }
                    },
                    label = { Text(provider.name) },
                    modifier = focus.item(index).rememberTvFocus(isTv),
                )
            }
        }
        PlugscapeTextField(
            value = state.input,
            onValueChange = {
                state.input = it
                state.setRepository(null)
            },
            label = "公开仓库地址或 owner/repo",
            isError = state.invalidRepository,
            supportingText = if (state.invalidRepository) {
                { Text("请输入所选平台的仓库根地址或仓库名") }
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            fieldModifier = Modifier.rememberTvFocus(isTv),
        )
        OutlinedButton(
            onClick = {
                val repository = catalog.parseRepository(state.providerId, state.input)
                state.setRepository(repository, invalid = repository == null)
            },
            enabled = state.input.isNotBlank(),
            modifier = Modifier.fillMaxWidth().rememberTvFocus(isTv),
        ) {
            Text("查询发行版")
        }
    }

    val query = state.query
    if (query != null) key(query) {
        ReleaseOptions(catalog, query, state.selectedAsset, isTv) { asset ->
            if (state.query === query) state.selectedAsset = asset
        }
    }
}

@Composable
private fun ReleaseOptions(
    catalog: PluginReleaseCatalog,
    query: ReleaseAttachmentQuery,
    selectedAsset: ReleaseAssetRef?,
    isTv: Boolean,
    onAssetChange: (ReleaseAssetRef?) -> Unit,
) {
    val scope = rememberCoroutineScope()

    fun setAssets(items: List<ReleaseAsset>) {
        query.assets = items
        onAssetChange(items.singleOrNull()?.ref)
    }

    suspend fun readReleases(firstPage: String?) {
        val seen = mutableSetOf<String>()
        var cursor = firstPage
        do {
            val page = catalog.listReleases(query.repository, cursor)
            val newReleases = page.releases.filter { seen.add(it.ref.key) }
            query.releases = (query.releases + newReleases).distinctBy { it.ref.key }
            query.nextCursor = page.nextCursor.takeUnless { page.releases.isNotEmpty() && newReleases.isEmpty() }

            if (query.chosenRelease == null) {
                // 按平台顺序向后找最近的正式版，并通过附件接口确认有 ZIP。
                for (candidate in newReleases) {
                    if (candidate.preRelease || candidate.hasZipAssets == false) continue
                    val items = catalog.listAssets(candidate.ref)
                    if (items.isEmpty()) continue
                    query.chosenRelease = candidate.ref
                    setAssets(items)
                    break
                }
            }
            cursor = query.nextCursor
        } while (query.chosenRelease == null && firstPage == null && cursor != null)
    }

    fun load(block: suspend () -> Unit) {
        if (query.loading) return
        query.loading = true
        query.error = null
        query.retry = null
        // 先进入 try，保证刚切换到进度弹窗就取消查询时也能复位 loading。
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                runCatchingCancellable { block() }.onFailure {
                    query.error = it.message ?: "无法读取发行版或附件列表"
                    query.retry = block
                }
            } finally {
                query.loading = false
            }
        }
    }

    fun chooseRelease(release: ReleaseRef) {
        if (query.loading) return
        query.chosenRelease = release
        query.assets = null
        onAssetChange(null)
        load { setAssets(catalog.listAssets(release)) }
    }

    LaunchedEffect(Unit) {
        if (!query.initialized && query.error == null) load {
            val lockedRelease = query.lockedRelease
            if (lockedRelease == null) readReleases(null) else setAssets(catalog.listAssets(lockedRelease))
            query.initialized = true
        }
    }

    val release = query.chosenRelease
    if (query.lockedRelease == null && query.releases.isNotEmpty()) {
        SelectionMenu(
            label = release?.let { "发行版 ${it.tag}" } ?: "选择发行版",
            items = query.releases,
            itemLabel = { item ->
                val title = item.title?.takeIf { it.isNotBlank() && it != item.ref.tag }
                val suffix = when {
                    item.hasZipAssets == false -> "（无 ZIP 附件）"
                    item.preRelease -> "（预发行）"
                    else -> ""
                }
                item.ref.tag + title?.let { " · $it" }.orEmpty() + suffix
            },
            enabled = !query.loading,
            isTv = isTv,
            onSelect = { chooseRelease(it.ref) },
        )
    }

    val loadedAssets = query.assets
    if (!loadedAssets.isNullOrEmpty()) {
        SelectionMenu(
            label = selectedAsset?.name ?: "选择 ZIP 附件",
            items = loadedAssets,
            itemLabel = { item -> item.ref.name + item.size?.let { " · $it B" }.orEmpty() },
            enabled = !query.loading,
            isTv = isTv,
            onSelect = { onAssetChange(it.ref) },
        )
    }

    when {
        query.loading -> {
            Text("正在查询发行版或附件…")
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        query.error != null -> {
            Text(query.error.orEmpty(), color = MaterialTheme.colorScheme.error)
            TextButton(
                onClick = { query.retry?.let(::load) },
                modifier = Modifier.rememberTvFocus(isTv),
            ) { Text("重试") }
        }
        release != null && loadedAssets?.isEmpty() == true -> Text("该发行版没有上传 ZIP 附件")
        query.initialized && query.lockedRelease == null && query.releases.isEmpty() -> Text("该仓库没有公开发行版")
    }

    query.nextCursor?.let { cursor ->
        TextButton(
            enabled = !query.loading,
            onClick = { load { readReleases(cursor) } },
            modifier = Modifier.rememberTvFocus(isTv),
        ) { Text("加载更早的发行版") }
    }
}

@Composable
private fun <T> SelectionMenu(
    label: String,
    items: List<T>,
    itemLabel: (T) -> String,
    enabled: Boolean,
    isTv: Boolean,
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = { expanded = true },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().rememberTvFocus(isTv),
        ) {
            Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = 320.dp),
        ) {
            items.forEach { item ->
                DropdownMenuItem(
                    text = { Text(itemLabel(item), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    onClick = {
                        expanded = false
                        onSelect(item)
                    },
                )
            }
        }
    }
}
