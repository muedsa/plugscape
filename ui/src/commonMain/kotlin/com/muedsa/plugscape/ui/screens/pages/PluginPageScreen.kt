package com.muedsa.plugscape.ui.screens.pages

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.muedsa.plugscape.plugin.api.MediaRow
import com.muedsa.plugscape.plugin.api.PageAction
import com.muedsa.plugscape.plugin.api.PageBlock
import com.muedsa.plugscape.plugin.api.PageField
import com.muedsa.plugscape.plugin.api.PageSpec
import com.muedsa.plugscape.ui.components.CompactPagePadding
import com.muedsa.plugscape.ui.components.QrCode
import com.muedsa.plugscape.ui.components.currentMediaImageLoader
import com.muedsa.plugscape.ui.components.isCompactWindow
import com.muedsa.plugscape.ui.components.mediaGridMode
import com.muedsa.plugscape.ui.components.mediaSection
import com.muedsa.plugscape.ui.components.PlugscapeTextField
import com.muedsa.plugscape.ui.components.rememberTvFocus
import com.muedsa.plugscape.ui.components.rememberTvRowFocus
import kotlinx.serialization.json.Json

/** 插件提供数据和动作标识，主题、布局和焦点由共享 Compose 组件负责。 */
@Composable
internal fun PluginPageScreen(
    page: PageSpec?,
    isTv: Boolean,
    loading: Boolean,
    submitting: Boolean,
    error: String?,
    values: Map<String, String>,
    fieldErrors: Map<String, String>,
    onValueChanged: (PageField, String) -> Unit,
    onAction: (String) -> Unit,
    onOpenMedia: (String) -> Unit,
    onRetry: () -> Unit,
) {
    val compact = !isTv && isCompactWindow()
    val mode = mediaGridMode(isTv)
    // TV 提交时保留控件的焦点。路由会拦截提交期间的编辑和重复操作。
    val controlsEnabled = isTv || !submitting
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isTv) Modifier else Modifier.safeDrawingPadding())
                .padding(
                    horizontal = if (compact) CompactPagePadding else 24.dp,
                    vertical = if (compact) 8.dp else 24.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = page?.title ?: "插件页面",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (submitting) CircularProgressIndicator(Modifier.size(20.dp))
            }
            if (page == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (loading) {
                        CircularProgressIndicator()
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(error ?: "页面加载失败", color = MaterialTheme.colorScheme.error)
                            Button(
                                onClick = onRetry,
                                modifier = Modifier.rememberTvFocus(isTv),
                            ) { Text("重试") }
                        }
                    }
                }
            } else {
                key(page.id) {
                    BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        val contentWidth = maxWidth
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            page.description?.let { description ->
                                item { Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                            page.status?.let { status -> item { Text(status) } }
                            error?.let { message ->
                                item { Text(message, color = MaterialTheme.colorScheme.error) }
                            }
                            page.qr?.let { qr ->
                                item {
                                    val image = qr.imageUrl
                                    if (image != null) {
                                        PageImage(image, "登录二维码", Modifier.size(224.dp))
                                    } else {
                                        QrCode(qr.data, description = "登录二维码")
                                    }
                                }
                            }
                            page.imageUrl?.let { url ->
                                item {
                                    PageImage(
                                        url,
                                        if (page.type == "captcha") "验证码图片" else null,
                                        Modifier.fillMaxWidth().heightIn(max = 240.dp),
                                    )
                                }
                            }
                            if (page.type == "webview") {
                                item { Text("此页面需要浏览器支持。") }
                            }
                            items(page.fields.filter { it.type != "hidden" }, key = { "field:${it.key}" }) { field ->
                                PageFieldInput(
                                    field = field,
                                    value = values[field.key].orEmpty(),
                                    error = fieldErrors[field.key],
                                    isTv = isTv,
                                    enabled = controlsEnabled,
                                    readOnly = isTv && submitting,
                                    onChange = { onValueChanged(field, it) },
                                )
                            }
                            page.blocks.forEachIndexed { index, block ->
                                when (block) {
                                    is PageBlock.Text -> item(key = "block:$index") {
                                        Text(block.text)
                                    }

                                    is PageBlock.Image -> item(key = "block:$index") {
                                        PageImage(
                                            block.url, block.description, Modifier.fillMaxWidth().heightIn(max = 320.dp),
                                        )
                                    }

                                    is PageBlock.Media -> mediaSection(
                                        key = "block:$index",
                                        row = MediaRow(
                                            title = block.title.orEmpty(),
                                            items = block.items,
                                            layout = block.layout,
                                            aspect = block.aspect,
                                        ),
                                        contentWidth = contentWidth,
                                        mode = mode,
                                        horizontalOnTv = block.horizontal,
                                        onItemClick = { onOpenMedia(it.id) },
                                    )
                                }
                            }
                            if (page.actions.isNotEmpty()) {
                                item(key = "actions") {
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        page.actions.forEach { action ->
                                            key(action.id) {
                                                PageActionButton(action, isTv, controlsEnabled) { onAction(action.id) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PageFieldInput(
    field: PageField,
    value: String,
    error: String?,
    isTv: Boolean,
    enabled: Boolean,
    readOnly: Boolean,
    onChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (field.type) {
            "switch" -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(field.label, Modifier.weight(1f))
                Switch(
                    checked = value.toBoolean(),
                    onCheckedChange = { onChange(it.toString()) },
                    enabled = enabled,
                    modifier = Modifier.rememberTvFocus(isTv),
                )
            }
            "checkbox" -> {
                val checked = value.toBoolean()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .rememberTvFocus(isTv)
                        .toggleable(
                            value = checked,
                            enabled = enabled,
                            role = Role.Checkbox,
                            interactionSource = null,
                            indication = ripple(focusRingShape = RoundedCornerShape(8.dp)),
                            onValueChange = { onChange(it.toString()) },
                        )
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 文案和勾选图标共用整行点击区域与一个遥控器焦点。
                    Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
                    Text(field.label)
                }
            }
            "select", "multiselect" -> {
                val multiple = field.type == "multiselect"
                val selection = remember(field, value) {
                    if (multiple) field.selectedValues(value) else setOf(value)
                }
                val (rowFocus, firstOptionFocus) = rememberTvRowFocus(isTv && field.options.isNotEmpty())
                Text(field.label, style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()).then(rowFocus),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    field.options.forEachIndexed { index, option ->
                        key(option.value) {
                            val selected = option.value in selection
                            val focus = if (index == 0) firstOptionFocus else Modifier
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    if (multiple) {
                                        val next = if (selected) selection - option.value else selection + option.value
                                        onChange(Json.encodeToString(next))
                                    } else {
                                        onChange(option.value)
                                    }
                                },
                                label = { Text(option.label) },
                                enabled = enabled,
                                modifier = focus.rememberTvFocus(isTv),
                            )
                        }
                    }
                }
            }
            else -> {
                val multiline = field.type == "textarea"
                val focusManager = LocalFocusManager.current
                val tvNavigation = if (isTv) {
                    // 遥控器的上下键优先遍历控件，输入和换行交给系统输入法。
                    Modifier.onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (event.key) {
                            Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Up)
                            Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
                            else -> false
                        }
                    }
                } else Modifier
                PlugscapeTextField(
                    value = value,
                    onValueChange = onChange,
                    label = field.label,
                    placeholder = field.placeholder,
                    enabled = enabled,
                    readOnly = readOnly,
                    singleLine = !multiline,
                    minLines = if (multiline) 3 else 1,
                    maxLines = if (multiline) 6 else 1,
                    isError = error != null,
                    modifier = Modifier.fillMaxWidth(),
                    fieldModifier = Modifier.rememberTvFocus(isTv).then(tvNavigation),
                    visualTransformation = if (field.type == "password") PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = when (field.type) {
                            "number" -> KeyboardType.Decimal
                            "password" -> KeyboardType.Password
                            else -> KeyboardType.Text
                        },
                    ),
                )
            }
        }
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PageActionButton(action: PageAction, isTv: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val modifier = Modifier.rememberTvFocus(isTv)
    if (action.style == "secondary") {
        OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier) { Text(action.label) }
    } else {
        val colors = MaterialTheme.colorScheme
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier,
            colors = if (action.style == "danger") {
                ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)
            } else {
                ButtonDefaults.buttonColors()
            },
        ) { Text(action.label) }
    }
}

@Composable
private fun PageImage(url: String, description: String?, modifier: Modifier) {
    val supported = url.startsWith("https://") || url.startsWith("http://") || url.startsWith("data:image/")
    if (supported) {
        AsyncImage(
            model = url,
            imageLoader = currentMediaImageLoader(),
            contentDescription = description,
            modifier = modifier,
            contentScale = ContentScale.Fit,
        )
    }
}
