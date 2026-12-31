package com.wcm.checkin

import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

/**
 * 文案库子页：预设导入 + 手动录入 + 批量粘贴导入 + 跨库导入 + 空白转发条目 + 分类筛选 + 编辑。
 *
 * 0.14.0 起按 [kind] 区分三套库。评论与转发库的单条上限是 140 字（平台硬限），
 * 所以在录入、导入、列表展示三处都按各自上限处理；发帖库沿用配置里的正文长度上限。
 *
 * **列表用 `LazyColumn`**：0.16.0 起单库上限 2000 条、内置预设一次就占掉评论 280 条，
 * 原来那种「外层 Column + verticalScroll + forEach 铺卡片」会一次性 compose 全部条目，
 * 进页面明显掉帧。头部几张配置卡改成 `item`，列表部分交给 `items(...)` 只组合可见项。
 *
 * 关于「从百度输入法圈子获取」：圈子没有公开接口，这里**不做任何抓取**，
 * 只提供「用户自己复制 → 粘贴 → 拆分入库」。界面上明写这一点，
 * 免得用户以为应用会去联网取文案。
 */
@Composable
fun EngageTextScreen(viewModel: EngageViewModel, kind: TextKind, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    var newBody by remember { mutableStateOf("") }
    var newCategory by remember { mutableStateOf("") }
    var importRaw by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(EngageTextPool.ImportMode.BLANK_LINE) }
    var separator by remember { mutableStateOf("###") }
    var lastResult by remember { mutableStateOf("") }
    // 跨库导入与空白条目各自的结果，与批量导入分开显示：
    // 共用一个变量时，两边卡片会同时冒出同一句话，看起来像「两个动作都执行了」。
    var crossResult by remember { mutableStateOf("") }
    /** 当前分类筛选；空串 = 全部。换库时重置，否则从评论库切到发帖库会带着不存在的分类。 */
    var filterCategory by remember(kind) { mutableStateOf("") }
    var showDeleted by remember(kind) { mutableStateOf(false) }
    /** 正在编辑的条目；null 表示没开对话框。 */
    var editing by remember { mutableStateOf<EngageText?>(null) }

    // 文案页自己有「保存」按钮，提示要在这页显示（否则只在任务页弹一次残影）
    LaunchedEffect(state.message) {
        if (state.message.isNotEmpty()) {
            Toast.makeText(context, state.message, Toast.LENGTH_SHORT).show()
            viewModel.consumeMessage()
        }
    }

    val limit = viewModel.maxLenOf(kind)
    val all = state.textsOf(kind)
    val deletedCount = all.count { it.deleted }
    val visible = if (showDeleted) all else all.filter { !it.deleted }
    val filtered = EngageTextPool.filterByCategory(visible, filterCategory)
    val categories = EngageTextPool.categoriesOf(all)
    val presetCount = state.presetCounts[kind] ?: 0

    val pagePad = dimensionResource(R.dimen.page_padding_horizontal)
    WcmPage(
        title = stringResource(R.string.engage_texts_of_kind_title, kind.label),
        subtitle = stringResource(R.string.engage_texts_count, state.availableTexts(kind), all.size),
        onBack = onBack,
    ) {
        LazyColumn(
            // 用 weight 而不是 fillMaxSize：WcmPage 的内容槽本身就是 Column，
            // fillMaxSize 会按「整屏高度」量一遍，与顶栏叠起来会溢出被裁。
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = pagePad),
            contentPadding = PaddingValues(bottom = WcmSpace.pageBottom),
            verticalArrangement = Arrangement.spacedBy(WcmSpace.cardGap),
        ) {
            item { Spacer(Modifier.height(WcmSpace.section)) }

            // ---- 取用方式 ----
            item {
                WcmCard {
                    Column {
                        Text(
                            stringResource(R.string.engage_texts_pick_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextPickMode.entries.forEach { m ->
                                FilterChip(
                                    selected = state.config.textModeOf(kind) == m,
                                    onClick = { viewModel.setPickMode(kind, m) },
                                    label = { Text(m.label) },
                                )
                            }
                        }
                        Text(
                            state.config.textModeOf(kind).hint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            stringResource(R.string.engage_texts_limit_note, limit),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // ---- 内置预设 ----
            if (presetCount > 0) {
                item {
                    WcmCard {
                        Column {
                            Text(
                                stringResource(R.string.engage_texts_preset_title),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                stringResource(
                                    R.string.engage_texts_preset_hint,
                                    state.presetCounts[TextKind.COMMENT] ?: 0,
                                    state.presetCounts[TextKind.POST] ?: 0,
                                    state.presetCounts[TextKind.REPOST] ?: 0,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Spacer(Modifier.weight(1f))
                                WcmTextButton(onClick = {
                                    // 返回值自带「已导入 N 条 / 已全部在库里」，直接弹：
                                    // 走 state.message 会和本页的 LaunchedEffect 重复弹两次。
                                    Toast.makeText(
                                        context,
                                        viewModel.importPreset(kind),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }) { Text(stringResource(R.string.engage_texts_preset_do, presetCount)) }
                            }
                        }
                    }
                }
            }

            // ---- 手动新增 ----
            item {
                WcmCard {
                    Column {
                        Text(
                            stringResource(R.string.engage_texts_add),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = newBody,
                            onValueChange = { newBody = it.take(limit) },
                            label = { Text(stringResource(R.string.engage_texts_body)) },
                            supportingText = { Text("${newBody.length} / $limit") },
                            minLines = 3,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = newCategory,
                            onValueChange = { newCategory = it.take(20) },
                            label = { Text(stringResource(R.string.engage_texts_add_category)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row {
                            Spacer(Modifier.weight(1f))
                            WcmTextButton(
                                onClick = {
                                    viewModel.addText(kind, newBody, newCategory)
                                    newBody = ""
                                },
                                enabled = newBody.isNotBlank(),
                            ) { Text(stringResource(R.string.engage_texts_save)) }
                        }
                    }
                }
            }

            // ---- 批量导入 ----
            item {
                WcmCard {
                    Column {
                        Text(
                            stringResource(R.string.engage_texts_import),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            stringResource(R.string.engage_texts_import_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = mode == EngageTextPool.ImportMode.BLANK_LINE,
                                onClick = { mode = EngageTextPool.ImportMode.BLANK_LINE },
                                label = { Text(stringResource(R.string.engage_texts_import_mode_blank)) },
                            )
                            FilterChip(
                                selected = mode == EngageTextPool.ImportMode.SINGLE_LINE,
                                onClick = { mode = EngageTextPool.ImportMode.SINGLE_LINE },
                                label = { Text(stringResource(R.string.engage_texts_import_mode_line)) },
                            )
                            FilterChip(
                                selected = mode == EngageTextPool.ImportMode.CUSTOM,
                                onClick = { mode = EngageTextPool.ImportMode.CUSTOM },
                                label = { Text(stringResource(R.string.engage_texts_import_mode_custom)) },
                            )
                        }
                        if (mode == EngageTextPool.ImportMode.CUSTOM) {
                            OutlinedTextField(
                                value = separator,
                                onValueChange = { separator = it.take(8) },
                                label = { Text(stringResource(R.string.engage_texts_import_separator)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        OutlinedTextField(
                            value = importRaw,
                            onValueChange = { importRaw = it },
                            label = { Text(stringResource(R.string.engage_texts_paste_here)) },
                            minLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            WcmTextButton(onClick = {
                                scope.launch {
                                    val entry = clipboard.getClipEntry()
                                    val text = entry?.clipData?.let { clip ->
                                        if (clip.itemCount > 0) {
                                            clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
                                        } else {
                                            ""
                                        }
                                    }.orEmpty()
                                    if (text.isNotEmpty()) importRaw = text
                                }
                            }) { Text(stringResource(R.string.engage_texts_paste)) }
                            Spacer(Modifier.weight(1f))
                            WcmTextButton(
                                onClick = {
                                    lastResult = viewModel.importTexts(kind, importRaw, mode, separator)
                                    importRaw = ""
                                },
                                enabled = importRaw.isNotBlank(),
                            ) { Text(stringResource(R.string.engage_texts_import_do)) }
                        }
                        if (lastResult.isNotEmpty()) {
                            Text(lastResult, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            // ---- 空白转发（只有转发库有：评论正文为空会被平台拒）----
            if (kind == TextKind.REPOST) {
                item {
                    val hasBlank = EngageTextPool.hasBlank(all)
                    WcmCard {
                        Column {
                            Text(
                                stringResource(R.string.engage_texts_blank_title),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                stringResource(R.string.engage_texts_blank_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    stringResource(
                                        if (hasBlank) {
                                            R.string.engage_texts_blank_state_on
                                        } else {
                                            R.string.engage_texts_blank_state_off
                                        }
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.weight(1f))
                                if (hasBlank) {
                                    WcmTextButton(onClick = { viewModel.removeBlankText(kind) }) {
                                        Text(stringResource(R.string.engage_texts_blank_remove))
                                    }
                                } else {
                                    WcmTextButton(onClick = {
                                        // 只弹 Toast、不写 crossResult：那句话会渲染在下面的
                                        // 「从其他库导入」卡片里，位置对不上，看着像导入失败。
                                        val hint = viewModel.addBlankText(kind)
                                        Toast.makeText(context, hint, Toast.LENGTH_SHORT).show()
                                    }) { Text(stringResource(R.string.engage_texts_blank_add)) }
                                }
                            }
                            if (!state.config.repostTextEnabled) {
                                Text(
                                    stringResource(R.string.engage_texts_blank_off_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            // ---- 跨库导入（发帖 / 评论 / 转发两两可导）----
            item {
                WcmCard {
                    Column {
                        Text(
                            stringResource(R.string.engage_texts_import_cross),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            stringResource(R.string.engage_texts_import_cross_hint, limit),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        TextKind.entries.filter { it != kind }.forEach { source ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    stringResource(R.string.engage_texts_import_from_fmt, source.label),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                WcmTextButton(onClick = {
                                    crossResult = viewModel.importFromLibrary(source, kind)
                                    Toast.makeText(context, crossResult, Toast.LENGTH_SHORT).show()
                                }) { Text(stringResource(R.string.engage_texts_import_cross_do)) }
                            }
                        }
                        if (crossResult.isNotEmpty()) {
                            Text(crossResult, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            // ---- 分类筛选 + 显示已停用 ----
            item {
                WcmCard {
                    Column {
                        if (categories.isNotEmpty()) {
                            Text(
                                stringResource(R.string.engage_texts_filter_title),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                FilterChip(
                                    selected = filterCategory.isEmpty(),
                                    onClick = { filterCategory = "" },
                                    label = {
                                        Text(
                                            stringResource(R.string.engage_texts_filter_all) +
                                                " ${visible.size}"
                                        )
                                    },
                                )
                                categories.forEach { name ->
                                    FilterChip(
                                        selected = filterCategory == name,
                                        onClick = {
                                            // 再点一次已选中的分类 = 取消筛选，省得回头点「全部」
                                            filterCategory = if (filterCategory == name) "" else name
                                        },
                                        label = {
                                            val n = visible.count {
                                                EngageTextPool.displayCategory(it.category) == name
                                            }
                                            Text("$name $n")
                                        },
                                    )
                                }
                            }
                        }
                        // 没有分类可筛时也要给「显示已停用」一个入口，
                        // 否则停用的条目再也找不回来（软删没有别的地方可以恢复）
                        if (deletedCount > 0) {
                            WcmTextButton(onClick = { showDeleted = !showDeleted }) {
                                Text(
                                    if (showDeleted) {
                                        stringResource(R.string.engage_texts_hide_deleted)
                                    } else {
                                        stringResource(R.string.engage_texts_show_deleted, deletedCount)
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // ---- 列表 ----
            item {
                Text(
                    stringResource(R.string.engage_texts_of_kind, kind.label, filtered.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (filtered.isEmpty()) {
                item {
                    WcmEmptyState(
                        icon = R.drawable.ic_nav_tasks,
                        title = if (filterCategory.isEmpty()) {
                            stringResource(R.string.engage_texts_empty)
                        } else {
                            stringResource(R.string.engage_texts_filter_none)
                        },
                    )
                }
            }
            items(filtered, key = { it.id }) { text ->
                EngageTextCard(
                    text = text,
                    limit = limit,
                    onEdit = { editing = text },
                    onToggle = {
                        if (text.deleted) {
                            viewModel.restoreText(kind, text.id)
                        } else {
                            viewModel.deleteText(kind, text.id)
                            Toast.makeText(context, R.string.engage_texts_deleted, Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
        }
    }

    editing?.let { target ->
        EngageTextEditDialog(
            text = target,
            limit = limit,
            onDismiss = { editing = null },
            onSave = { body, category, project ->
                viewModel.updateText(kind, target.id, body, category, project)
            },
        )
    }
}

/** 单条文案卡片。抽出来是为了让 `items(...)` 里的 lambda 保持短小（detekt 的 LongMethod 门禁）。 */
@Composable
private fun EngageTextCard(
    text: EngageText,
    limit: Int,
    onEdit: () -> Unit,
    onToggle: () -> Unit,
) {
    val tagLine = listOf(
        text.category.takeIf { it.isNotEmpty() },
        text.project.takeIf { it.isNotEmpty() },
    ).filterNotNull().joinToString(" · ")

    WcmCard {
        Column {
            if (tagLine.isNotEmpty()) {
                Text(
                    text = tagLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // 空白条目没有正文，直接渲染空串会剩一张「什么都看不到」的卡；
            // 用一句说明代替，用户才知道它是「空转发」而不是坏数据。
            Text(
                text = if (text.blank) {
                    stringResource(R.string.engage_texts_blank_item)
                } else {
                    text.body
                },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (text.deleted) 1 else 4,
                overflow = TextOverflow.Ellipsis,
                color = if (text.deleted || text.blank) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.engage_texts_used, text.usedCount) +
                        if (text.blank) "" else " · ${text.body.length} / $limit",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                if (text.deleted) {
                    WcmTextButton(onClick = onToggle) {
                        Text(stringResource(R.string.engage_texts_restore))
                    }
                } else {
                    WcmTextButton(onClick = onEdit) {
                        Text(stringResource(R.string.engage_texts_edit))
                    }
                    WcmTextButton(onClick = onToggle) {
                        Text(stringResource(R.string.engage_texts_delete))
                    }
                }
            }
        }
    }
}

/**
 * 编辑对话框。
 *
 * [onSave] 返回空串表示已保存并关闭；返回非空串是拦下的原因，就地显示、不关窗——
 * 关掉再弹 Toast 会让用户丢掉刚改的内容，还得重新点开重填。
 */
@Composable
private fun EngageTextEditDialog(
    text: EngageText,
    limit: Int,
    onDismiss: () -> Unit,
    onSave: (body: String, category: String, project: String) -> String,
) {
    var body by remember(text.id) { mutableStateOf(text.body) }
    var category by remember(text.id) { mutableStateOf(text.category) }
    var project by remember(text.id) { mutableStateOf(text.project) }
    var error by remember(text.id) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.engage_texts_edit_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = body,
                    onValueChange = {
                        body = it.take(limit)
                        error = ""
                    },
                    label = { Text(stringResource(R.string.engage_texts_body)) },
                    supportingText = { Text("${body.length} / $limit") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = category,
                    onValueChange = { category = it.take(20) },
                    label = { Text(stringResource(R.string.engage_texts_edit_category)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = project,
                    onValueChange = { project = it.take(40) },
                    label = { Text(stringResource(R.string.engage_texts_edit_project)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error.isNotEmpty()) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            WcmTextButton(onClick = {
                val message = onSave(body, category, project)
                if (message.isEmpty()) onDismiss() else error = message
            }) { Text(stringResource(R.string.engage_texts_edit_save)) }
        },
        dismissButton = {
            WcmTextButton(onClick = onDismiss) {
                Text(stringResource(R.string.engage_texts_edit_cancel))
            }
        },
    )
}
