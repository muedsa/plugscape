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
import kotlinx.coroutines.launch

/** 旧来源可预填仓库，更新缺少匹配附件时则固定发行版，只允许选择它上传的 ZIP。 */
@Composable
internal fun ReleaseAttachmentPicker(
    catalog: PluginReleaseCatalog,
    initialRepository: ReleaseRepositoryRef?,
    lockedRelease: ReleaseRef?,
    selectedAsset: ReleaseAssetRef?,
    isTv: Boolean,
    onAssetChange: (ReleaseAssetRef?) -> Unit,
) {
    if (lockedRelease != null) {
        Text(lockedRelease.repository.webUrl, style = MaterialTheme.typography.bodySmall)
        Text("发行版 ${lockedRelease.tag}")
        ReleaseOptions(catalog, lockedRelease.repository, lockedRelease, selectedAsset, isTv, onAssetChange)
        return
    }

    var providerId by remember { mutableStateOf(initialRepository?.providerId ?: catalog.providers.first().id) }
    var input by remember { mutableStateOf(initialRepository?.webUrl.orEmpty()) }
    var query by remember { mutableStateOf(initialRepository?.let(::RepositoryQuery)) }
    var invalidRepository by remember { mutableStateOf(false) }

    fun clearQuery() {
        // 变更平台或仓库时立即清除附件。旧查询随对应的组合一起取消。
        onAssetChange(null)
        query = null
        invalidRepository = false
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        catalog.providers.forEach { provider ->
            FilterChip(
                selected = provider.id == providerId,
                onClick = {
                    if (providerId != provider.id) {
                        providerId = provider.id
                        clearQuery()
                    }
                },
                label = { Text(provider.name) },
                modifier = Modifier.rememberTvFocus(isTv),
            )
        }
    }
    PlugscapeTextField(
        value = input,
        onValueChange = {
            input = it
            clearQuery()
        },
        label = "公开仓库地址或 owner/repo",
        isError = invalidRepository,
        supportingText = if (invalidRepository) {
            { Text("请输入所选平台的仓库根地址或仓库名") }
        } else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        fieldModifier = Modifier.rememberTvFocus(isTv),
    )
    OutlinedButton(
        onClick = {
            val repository = catalog.parseRepository(providerId, input)
            onAssetChange(null)
            invalidRepository = repository == null
            query = repository?.let(::RepositoryQuery)
        },
        enabled = input.isNotBlank(),
        modifier = Modifier.fillMaxWidth().rememberTvFocus(isTv),
    ) {
        Text("查询发行版")
    }

    val activeQuery = query
    if (activeQuery != null) key(activeQuery) {
        ReleaseOptions(catalog, activeQuery.repository, null, selectedAsset, isTv) { asset ->
            if (query === activeQuery) onAssetChange(asset)
        }
    }
}

/** 同一个仓库再次查询也要建立独立的选择状态，避免沿用旧附件。 */
private class RepositoryQuery(val repository: ReleaseRepositoryRef)

@Composable
private fun ReleaseOptions(
    catalog: PluginReleaseCatalog,
    repository: ReleaseRepositoryRef,
    lockedRelease: ReleaseRef?,
    selectedAsset: ReleaseAssetRef?,
    isTv: Boolean,
    onAssetChange: (ReleaseAssetRef?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var releases by remember { mutableStateOf<List<PluginRelease>>(emptyList()) }
    var nextCursor by remember { mutableStateOf<String?>(null) }
    var chosenRelease by remember { mutableStateOf(lockedRelease) }
    var assets by remember { mutableStateOf<List<ReleaseAsset>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableStateOf<(suspend () -> Unit)?>(null) }

    fun setAssets(items: List<ReleaseAsset>) {
        assets = items
        onAssetChange(items.singleOrNull()?.ref)
    }

    suspend fun readReleases(firstPage: String?) {
        val seen = mutableSetOf<String>()
        var cursor = firstPage
        do {
            val page = catalog.listReleases(repository, cursor)
            val newReleases = page.releases.filter { seen.add(it.ref.key) }
            releases = (releases + newReleases).distinctBy { it.ref.key }
            nextCursor = page.nextCursor.takeUnless { page.releases.isNotEmpty() && newReleases.isEmpty() }

            if (chosenRelease == null) {
                // 按平台顺序向后找最近的正式版，并通过附件接口确认有 ZIP。
                for (candidate in newReleases) {
                    if (candidate.preRelease || candidate.hasZipAssets == false) continue
                    val items = catalog.listAssets(candidate.ref)
                    if (items.isEmpty()) continue
                    chosenRelease = candidate.ref
                    setAssets(items)
                    break
                }
            }
            cursor = nextCursor
        } while (chosenRelease == null && firstPage == null && cursor != null)
    }

    fun load(block: suspend () -> Unit) {
        if (loading) return
        loading = true
        error = null
        retry = null
        scope.launch {
            try {
                runCatchingCancellable { block() }.onFailure {
                    error = it.message ?: "无法读取发行版或附件列表"
                    retry = block
                }
            } finally {
                loading = false
            }
        }
    }

    fun chooseRelease(release: ReleaseRef) {
        if (loading) return
        chosenRelease = release
        assets = null
        onAssetChange(null)
        load { setAssets(catalog.listAssets(release)) }
    }

    LaunchedEffect(Unit) {
        if (lockedRelease == null) load { readReleases(null) } else chooseRelease(lockedRelease)
    }

    val release = chosenRelease
    if (lockedRelease == null && releases.isNotEmpty()) {
        SelectionMenu(
            label = release?.let { "发行版 ${it.tag}" } ?: "选择发行版",
            items = releases,
            itemLabel = { item ->
                val title = item.title?.takeIf { it.isNotBlank() && it != item.ref.tag }
                val suffix = when {
                    item.hasZipAssets == false -> "（无 ZIP 附件）"
                    item.preRelease -> "（预发行）"
                    else -> ""
                }
                item.ref.tag + title?.let { " · $it" }.orEmpty() + suffix
            },
            enabled = !loading,
            isTv = isTv,
            onSelect = { chooseRelease(it.ref) },
        )
    }

    val loadedAssets = assets
    if (!loadedAssets.isNullOrEmpty()) {
        SelectionMenu(
            label = selectedAsset?.name ?: "选择 ZIP 附件",
            items = loadedAssets,
            itemLabel = { item -> item.ref.name + item.size?.let { " · $it B" }.orEmpty() },
            enabled = !loading,
            isTv = isTv,
            onSelect = { onAssetChange(it.ref) },
        )
    }

    when {
        loading -> Text("正在查询发行版或附件…", style = MaterialTheme.typography.bodySmall)
        error != null -> {
            Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
            TextButton(
                onClick = { retry?.let(::load) },
                modifier = Modifier.rememberTvFocus(isTv),
            ) { Text("重试") }
        }
        release != null && loadedAssets?.isEmpty() == true -> Text("该发行版没有上传 ZIP 附件")
        lockedRelease == null && releases.isEmpty() -> Text("该仓库没有公开发行版")
    }

    nextCursor?.let { cursor ->
        TextButton(
            enabled = !loading,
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
