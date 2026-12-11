package io.github.keigotakishima.handyslicer.feature.slice

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.keigotakishima.handyslicer.core.ui.Hint
import io.github.keigotakishima.handyslicer.core.ui.SmallButton
import io.github.keigotakishima.handyslicer.core.ui.Tool
import io.github.keigotakishima.handyslicer.core.ui.ToolBar
import io.github.keigotakishima.handyslicer.core.ui.TopBar
import io.github.keigotakishima.handyslicer.core.ui.TopIconButton
import io.github.keigotakishima.handyslicer.core.ui.TopPill
import io.github.keigotakishima.handyslicer.core.ui.TopTitle
import io.github.keigotakishima.handyslicer.engine.OptionDef
import io.github.keigotakishima.handyslicer.engine.SettingsPage
import io.github.keigotakishima.handyslicer.engine.SettingsSchema
import io.github.keigotakishima.handyslicer.engine.SlicerProfiles

/** Icon and short tile name of each Bambu Studio settings page. */
private val PAGE_TILES = mapOf(
    "Quality" to ("quality" to "品質"),
    "Strength" to ("strength" to "強度"),
    "Speed" to ("speed" to "速度"),
    "Support" to ("support" to "サポート"),
    "Others" to ("others" to "その他"),
    "Filament" to ("filament" to "フィラメント"),
    "Cooling" to ("cooling" to "冷却"),
    "Setting Overrides" to ("override" to "上書き"),
    "Advanced" to ("gcode" to "G-code"),
    "Notes" to ("notes" to "メモ"),
    "Multi Filament" to ("multi" to "多色"),
)

private const val BASIC = "basic"

/**
 * Full-screen slice settings, laid out like PocketCAD: pages as tiles at the bottom, the page's settings above.
 * 基本 picks the preset / profiles / plate; the other pages are Bambu Studio's process and filament pages, every setting.
 */
@Composable
internal fun SliceSettingsScreen(
    printerId: String,
    printerName: String,
    profiles: SlicerProfiles?,
    schema: SettingsSchema?,
    schemaError: String?,
    initial: Pair<String, String>,
    initialOverrides: Map<String, String>,
    presets: PresetStore,
    onDismiss: () -> Unit,
    onStart: (process: String, filament: String, overrides: Map<String, String>) -> Unit,
) {
    var process by remember { mutableStateOf(initial.first.ifEmpty { profiles?.defaultProcess.orEmpty() }) }
    var filament by remember { mutableStateOf(initial.second.ifEmpty { profiles?.defaultFilament.orEmpty() }) }
    var overrides by remember { mutableStateOf(initialOverrides) }
    var userPresets by remember { mutableStateOf(presets.all(printerId)) }
    // the My preset in use (picked or saved here; or the one the settings match when the screen opens)
    var currentPreset by remember {
        mutableStateOf(
            userPresets.firstOrNull { it.process == process && it.filament == filament && it.overrides == overrides }?.name,
        )
    }
    val preset = userPresets.firstOrNull { it.name == currentPreset }
    // changed since the preset was picked or saved
    val presetChanged = preset != null && (preset.process != process || preset.filament != filament || preset.overrides != overrides)
    var saving by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(BASIC) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var changedOnly by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(true) }
    var info by remember { mutableStateOf<OptionDef?>(null) }
    // open groups (all folded at first), kept between sessions
    val uiPrefs = LocalContext.current.getSharedPreferences("settings_ui", 0)
    var expanded by remember { mutableStateOf(uiPrefs.getStringSet("expanded", emptySet()).orEmpty().toSet()) }
    fun setExpanded(s: Set<String>) { expanded = s; uiPrefs.edit().putStringSet("expanded", s).apply() }
    val listState = rememberLazyListState()
    LaunchedEffect(page) { listState.scrollToItem(0) }

    fun base(def: OptionDef): String =
        BASE_OVERRIDES[def.key] ?: profiles?.valueOf(process, filament, def.key) ?: def.default
    val values = SettingValues(::base, overrides) { key, v -> overrides = if (v == null) overrides - key else overrides + (key to v) }
    // keys with a change that the editor knows (the plate is on 基本)
    val pages: List<SettingsPage> = schema?.let { it.processPages + it.filamentPages }.orEmpty()
    val pageKey = { p: SettingsPage, i: Int -> if (i < (schema?.processPages?.size ?: 0)) "p:${p.id}" else "f:${p.id}" }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        BackHandler { if (searching) { searching = false; query = "" } else onDismiss() }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                TopBar {
                    TopIconButton("‹", "戻る", onDismiss)
                    TopTitle("スライス設定", printerName + if (overrides.isNotEmpty()) " ・ 変更 ${overrides.size} 件" else "")
                    TopIconButton("⌕", "設定を検索", { searching = !searching; if (!searching) query = "" })
                    TopPill("保存", { saving = true })
                    TopPill("スライス", { onStart(process, filament, overrides) }, primary = true)
                }
                if (searching) {
                    OutlinedTextField(
                        query, { query = it },
                        placeholder = { Text("設定名で検索（例: 壁、温度、retract）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
                if (page != BASIC || searching) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SmallButton("変更のみ", { changedOnly = !changedOnly }, selected = changedOnly)
                        SmallButton("詳細項目も表示", { showAdvanced = !showAdvanced }, selected = showAdvanced)
                        if (!(searching && query.isNotBlank())) {
                            val keys = pages.filterIndexed { i, p -> pageKey(p, i) == page }
                                .flatMap { p -> p.groups.map { groupKey(p, it.title) } }
                            val allFolded = keys.none { it in expanded }
                            SmallButton(if (allFolded) "すべて開く" else "すべてたたむ", {
                                setExpanded(if (allFolded) expanded + keys else expanded - keys.toSet())
                            })
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        schema == null && schemaError == null && (page != BASIC || searching) ->
                            CircularProgressIndicator(Modifier.align(Alignment.Center))
                        page == BASIC && !searching -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                            item {
                                BasicPage(
                                    profiles, schema, process, filament, userPresets, currentPreset, presetChanged, values, overrides, schemaError,
                                    onProcess = { process = it }, onFilament = { filament = it },
                                    onPreset = { p -> process = p.process; filament = p.filament; overrides = p.overrides; currentPreset = p.name },
                                    onOverwrite = {
                                        preset?.let { cur ->
                                            presets.save(UserPreset(cur.name, printerId, process, filament, overrides))
                                            userPresets = presets.all(printerId)
                                        }
                                    },
                                    onResetAll = { overrides = emptyMap() },
                                    onInfo = { info = it },
                                )
                            }
                        }
                        else -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                            val shown = if (searching && query.isNotBlank()) pages
                            else pages.filterIndexed { i, p -> pageKey(p, i) == page }
                            settingItems(
                                shown, values, query, changedOnly, showAdvanced, showPageTitles = searching && query.isNotBlank(),
                                expanded = expanded,
                                onToggleGroup = { k -> setExpanded(if (k in expanded) expanded - k else expanded + k) },
                            ) { info = it }
                            item { Box(Modifier.padding(24.dp)) }
                        }
                    }
                }
                val tiles = buildList {
                    add(Tool("preset", "基本", selected = page == BASIC) { page = BASIC; searching = false })
                    pages.forEachIndexed { i, p ->
                        val key = pageKey(p, i)
                        val (icon, label) = PAGE_TILES[p.id] ?: ("others" to p.title)
                        val changed = p.groups.any { g -> g.options.any { it.key in overrides } }
                        add(Tool(key, label + if (changed) "•" else "", selected = page == key, icon = icon) { page = key; searching = false; query = "" })
                    }
                }
                ToolBar(tiles)
            }
        }
    }

    info?.let { SettingInfoDialog(it) { info = null } }

    if (saving) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { saving = false },
            title = { Text("プリセットとして保存") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("品質・フィラメント・変更した ${overrides.size} 件の設定を保存します。", fontSize = 13.sp)
                    preset?.let { cur ->
                        // the usual case: keep the picked preset up to date
                        Button(onClick = {
                            presets.save(UserPreset(cur.name, printerId, process, filament, overrides))
                            userPresets = presets.all(printerId)
                            saving = false
                        }, modifier = Modifier.fillMaxWidth()) { Text("「${cur.name}」に上書き保存") }
                        Text("または新しい名前で保存", fontSize = 12.sp, color = Hint)
                    }
                    OutlinedTextField(name, { name = it }, label = { Text("名前") }, singleLine = true)
                    if (userPresets.isNotEmpty()) Text("同じ名前のプリセットは上書きされます。", fontSize = 12.sp, color = Hint)
                    userPresets.forEach { p ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(p.name, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                presets.delete(printerId, p.name); userPresets = presets.all(printerId)
                                if (p.name == currentPreset) currentPreset = null
                            }) {
                                Text("削除", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    presets.save(UserPreset(name.trim(), printerId, process, filament, overrides))
                    userPresets = presets.all(printerId)
                    currentPreset = name.trim()
                    saving = false
                }) { Text(if (preset != null) "新しい名前で保存" else "保存") }
            },
            dismissButton = { TextButton(onClick = { saving = false }) { Text("キャンセル") } },
        )
    }
}

@Composable
private fun BasicPage(
    profiles: SlicerProfiles?,
    schema: SettingsSchema?,
    process: String,
    filament: String,
    userPresets: List<UserPreset>,
    currentPreset: String?,
    presetChanged: Boolean,
    values: SettingValues,
    overrides: Map<String, String>,
    schemaError: String?,
    onProcess: (String) -> Unit,
    onFilament: (String) -> Unit,
    onPreset: (UserPreset) -> Unit,
    onOverwrite: () -> Unit,
    onResetAll: () -> Unit,
    onInfo: (OptionDef) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        if (userPresets.isNotEmpty()) {
            ChoiceRow(
                "マイプリセット" + if (presetChanged) " •" else "",
                currentPreset?.let { if (presetChanged) "$it（変更あり）" else it } ?: "選ぶ",
                userPresets.map { it.name to it.name },
            ) { name ->
                userPresets.firstOrNull { it.name == name }?.let(onPreset)
            }
            if (currentPreset != null && presetChanged) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("プリセットを選んだ後に変更しています", Modifier.weight(1f), fontSize = 12.sp, color = Hint)
                    SmallButton("上書き保存", onOverwrite)
                }
            }
        }
        if (profiles == null) {
            Text(
                "このプリンターの Bambu プロファイルはまだ同梱していません。汎用設定（0.2mm / PLA 相当）をもとにスライスします。",
                Modifier.padding(16.dp), fontSize = 13.sp,
            )
        } else {
            ChoiceRow("品質", SlicerProfiles.shortName(process), profiles.processes.map { it to SlicerProfiles.shortName(it) }, onProcess)
            ChoiceRow("フィラメント", SlicerProfiles.shortName(filament), profiles.filaments.map { it to SlicerProfiles.shortName(it) }, onFilament)
        }
        val plate = PLATE_SETTING
        val plateValue = values.overrides[plate.key] ?: BASE_OVERRIDES.getValue(plate.key)
        ChoiceRow(
            "ビルドプレート" + if (plate.key in overrides) " •" else "",
            plate.choices!!.firstOrNull { it.first == plateValue }?.second ?: plateValue,
            plate.choices,
        ) { v -> values.onChange(plate.key, if (v == BASE_OVERRIDES[plate.key]) null else v) }
        Text(
            if (overrides.isEmpty()) "下のタイルから各ページの設定を変更できます（Bambu Studio と同じ項目）。項目名をタップすると説明が出ます。"
            else "変更した設定: ${overrides.size} 件（各ページで • の付いた項目）",
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp), fontSize = 13.sp, color = Hint,
        )
        if (overrides.isNotEmpty()) {
            Box(Modifier.padding(horizontal = 16.dp)) { SmallButton("すべての変更を戻す", onResetAll) }
        }
        // the settings changed most often, here without looking through the pages
        listOf("基本パラメータ" to BASIC_KEYS, "継ぎ目を目立たなくする（Handy Slicer 独自）" to HS_SEAM_KEYS, "継ぎ目（シーム）" to SEAM_KEYS).forEach { (title, keys) ->
            val defs = schema?.let { s -> keys.mapNotNull { s.options[it] } }.orEmpty()
            if (defs.isNotEmpty()) {
                Text(
                    title,
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 2.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                defs.forEach { SettingRow(it, values, onInfo, compact = true) }
            }
        }
        if (schemaError != null) {
            Text("設定一覧を読み込めませんでした: $schemaError", Modifier.padding(16.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
        }
    }
}

/** Settings shown on 基本 as well as on their pages. */
private val BASIC_KEYS = listOf(
    "layer_height",
    "wall_loops",
    "top_shell_layers",
    "bottom_shell_layers",
    "sparse_infill_density",
    "sparse_infill_pattern",
    "enable_support",
    "support_type",
    "nozzle_temperature",
)

/** Handy Slicer's own seam hiding (its own group on the 品質 page too). */
private val HS_SEAM_KEYS = listOf(
    "seam_lead_in",
    "seam_lead_in_length",
    "seam_lead_in_overlap",
    "seam_tuck",
    "seam_tuck_length",
    "seam_tuck_max_percent",
    "staggered_inner_seams",
    "staggered_seam_offset",
    // inner_seam_meets_outer / inner_outer_transition_length / inner_outer_transition_flow: masked (the engine ignores them)
    "retract_inner_to_outer_wall",
    "inner_outer_retract_extra",
    "inner_outer_unretract",
)

/** The other seam settings (the "Seam" group of the 品質 page). */
private val SEAM_KEYS = listOf(
    "seam_position",
    "seam_placement_away_from_overhangs",
    "seam_embedded_headroom",
    "seam_gap",
    "seam_slope_conditional",
    "scarf_angle_threshold",
    "seam_slope_entire_loop",
    "seam_slope_steps",
    "seam_slope_inner_walls",
    "override_filament_scarf_seam_setting",
    "seam_slope_type",
    "seam_slope_start_height",
    "seam_slope_gap",
    "seam_slope_min_length",
    "wipe_speed",
    "role_base_wipe_speed",
)

/** "label  value ▾" row with a menu of (value, label) choices. */
@Composable
private fun ChoiceRow(label: String, shown: String, choices: List<Pair<String, String>>, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(0.4f), fontSize = 14.sp, color = Hint)
        Box(Modifier.weight(0.6f)) {
            TextButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Text(shown, Modifier.weight(1f), fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(" ▾")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                choices.forEach { (v, l) -> DropdownMenuItem(text = { Text(l) }, onClick = { onSelect(v); open = false }) }
            }
        }
    }
}
