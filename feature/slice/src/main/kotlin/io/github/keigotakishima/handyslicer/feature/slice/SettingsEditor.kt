package io.github.keigotakishima.handyslicer.feature.slice

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.keigotakishima.handyslicer.core.ui.RepeatButton
import io.github.keigotakishima.handyslicer.engine.OptionDef
import io.github.keigotakishima.handyslicer.engine.OptionType
import io.github.keigotakishima.handyslicer.engine.SettingsPage

/** Value of a setting before the user's change, and the user's changes. */
internal class SettingValues(
    val base: (OptionDef) -> String,
    val overrides: Map<String, String>,
    val onChange: (String, String?) -> Unit,
) {
    fun value(def: OptionDef): String = overrides[def.key] ?: base(def)
    fun changed(def: OptionDef): Boolean = def.key in overrides

    /** Sets [v]; going back to the profile value drops the change. */
    fun set(def: OptionDef, v: String) = onChange(def.key, if (v == base(def)) null else v)
    fun reset(def: OptionDef) = onChange(def.key, null)
}

/** Rows of [pages] (one page or all, when searching) as lazy list items. */
internal fun LazyListScope.settingItems(
    pages: List<SettingsPage>,
    values: SettingValues,
    query: String,
    changedOnly: Boolean,
    showAdvanced: Boolean,
    showPageTitles: Boolean,
    /** Open groups ([groupKey]); the others are folded. While searching every group is open. */
    expanded: Set<String> = emptySet(),
    onToggleGroup: ((String) -> Unit)? = null,
    onInfo: (OptionDef) -> Unit,
) {
    val q = query.trim().lowercase()
    val folding = onToggleGroup != null && q.isEmpty()
    for (page in pages) {
        val groups = page.groups.map { g ->
            g to g.options.filter { def ->
                (showAdvanced || def.mode == 0 || values.changed(def)) &&
                    (!changedOnly || values.changed(def)) &&
                    (q.isEmpty() || def.label.lowercase().contains(q) || def.key.contains(q) || def.tooltip.lowercase().contains(q))
            }
        }.filter { it.second.isNotEmpty() }
        if (groups.isEmpty()) continue
        if (showPageTitles) {
            item(key = "page:${page.title}") {
                Text(page.title, Modifier.padding(start = 16.dp, top = 16.dp), style = MaterialTheme.typography.titleMedium)
            }
        }
        for ((group, defs) in groups) {
            val gk = groupKey(page, group.title)
            val folded = folding && gk !in expanded
            item(key = "group:${page.title}:${group.title}") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .then(if (folding) Modifier.clickable { onToggleGroup?.invoke(gk) } else Modifier)
                        .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (folding) {
                        Text(if (folded) "▸" else "▾", Modifier.width(20.dp), color = MaterialTheme.colorScheme.primary)
                    }
                    Text(
                        group.title,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (folded) {
                        // what is inside, so a folded group with changes is not missed
                        val changed = defs.count { values.changed(it) }
                        Text(
                            "${defs.size} 項目" + if (changed > 0) " ・ 変更 $changed" else "",
                            fontSize = 12.sp,
                            color = if (changed > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (!folded) items(defs, key = { it.key }) { def -> SettingRow(def, values, onInfo) }
        }
    }
}

/** Key of a settings group, for folding it. */
internal fun groupKey(page: SettingsPage, groupTitle: String) = "${page.id}/$groupTitle"

@Composable
internal fun SettingRow(def: OptionDef, values: SettingValues, onInfo: (OptionDef) -> Unit, compact: Boolean = true) {
    if (compact) {
        // dense list (基本 page): no 48dp touch-target padding, short fields
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalMinimumInteractiveComponentSize provides androidx.compose.ui.unit.Dp.Unspecified,
        ) { SettingRowContent(def, values, onInfo, true) }
    } else {
        SettingRowContent(def, values, onInfo, false)
    }
}

@Composable
private fun SettingRowContent(def: OptionDef, values: SettingValues, onInfo: (OptionDef) -> Unit, compact: Boolean) {
    val value = values.value(def)
    val changed = values.changed(def)
    val isNil = def.nullable && (value == "nil" || value.isEmpty())
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 40.dp else 52.dp)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Changed marker
        Box(
            Modifier
                .size(6.dp)
                .background(if (changed) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent, CircleShape),
        )
        Spacer(Modifier.width(8.dp))
        Column(
            Modifier
                .weight(1f)
                .clickable { onInfo(def) }
                .padding(vertical = if (compact) 2.dp else 6.dp),
        ) {
            Text(
                def.label,
                fontSize = 14.sp,
                fontWeight = if (changed) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (def.nullable) {
            // Filament overrides of printer settings: off = use the printer's value.
            Checkbox(checked = !isNil, onCheckedChange = { on ->
                values.set(def, if (on) def.default.takeIf { it != "nil" && it.isNotEmpty() } ?: "0" else "nil")
            })
        }
        if (!isNil) ValueEditor(def, value, compact) { values.set(def, it) }
        if (changed) {
            TextButton(
                onClick = { values.reset(def) },
                modifier = Modifier.width(44.dp),
                contentPadding = if (compact) androidx.compose.foundation.layout.PaddingValues(0.dp) else androidx.compose.material3.ButtonDefaults.TextButtonContentPadding,
            ) { Text("↺", fontSize = 18.sp) }
        } else {
            Spacer(Modifier.width(44.dp))
        }
    }
}

@Composable
private fun ValueEditor(def: OptionDef, value: String, compact: Boolean, onChange: (String) -> Unit) {
    when {
        def.type == OptionType.BOOL -> Switch(
            checked = value == "1" || value == "true",
            onCheckedChange = { onChange(if (it) "1" else "0") },
            modifier = if (compact) Modifier.graphicsLayer(scaleX = 0.8f, scaleY = 0.8f) else Modifier,
        )
        def.choices.isNotEmpty() && !def.openChoices -> ChoiceButton(def, value, onChange)
        def.type == OptionType.STRING && (def.multiline || value.length > 40 || value.contains('\n')) -> TextEditButton(def, value, onChange)
        compact && def.type != OptionType.STRING -> CompactNumberField(def, value, onChange)
        else -> NumberField(def, value, onChange)
    }
}

@Composable
private fun ChoiceButton(def: OptionDef, value: String, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.width(150.dp)) {
            Text(
                def.choices.firstOrNull { it.first == value }?.second ?: value,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 14.sp,
            )
            Text(" ▾", fontSize = 12.sp)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            def.choices.forEach { (v, label) ->
                DropdownMenuItem(
                    text = { Text(label, fontWeight = if (v == value) FontWeight.Bold else FontWeight.Normal) },
                    onClick = { onChange(v); open = false },
                )
            }
        }
    }
}

@Composable
private fun NumberField(def: OptionDef, value: String, onChange: (String) -> Unit) {
    val numeric = def.type != OptionType.STRING
    val invalid = numeric && value.isNotEmpty() && !isValidNumber(def, value)
    // the latest value for the repeating −/+ (a held button keeps calling with fresh state)
    val current by androidx.compose.runtime.rememberUpdatedState(value)
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (numeric) {
            RepeatButton("−", "${def.label} を減らす", { stepValue(def, current, -1)?.let(onChange) }, Modifier.size(36.dp))
            Spacer(Modifier.width(4.dp))
        }
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            isError = invalid,
            suffix = if (def.unit.isNotEmpty() && def.unit.length <= 8) ({ Text(def.unit, fontSize = 11.sp) }) else null,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (numeric && def.type != OptionType.FLOAT_OR_PERCENT && def.type != OptionType.PERCENT) KeyboardType.Decimal else KeyboardType.Text,
            ),
            textStyle = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.width(if (numeric) 104.dp else 170.dp),
        )
        if (numeric) {
            Spacer(Modifier.width(4.dp))
            RepeatButton("+", "${def.label} を増やす", { stepValue(def, current, 1)?.let(onChange) }, Modifier.size(36.dp))
        }
    }
}

/** [NumberField] at the height of one text line, for the dense 基本 list. */
@Composable
private fun CompactNumberField(def: OptionDef, value: String, onChange: (String) -> Unit) {
    val invalid = value.isNotEmpty() && !isValidNumber(def, value)
    val current by androidx.compose.runtime.rememberUpdatedState(value)
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        RepeatButton("−", "${def.label} を減らす", { stepValue(def, current, -1)?.let(onChange) }, Modifier.size(32.dp))
        Spacer(Modifier.width(4.dp))
        androidx.compose.foundation.text.BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (def.type != OptionType.FLOAT_OR_PERCENT && def.type != OptionType.PERCENT) KeyboardType.Decimal else KeyboardType.Text,
            ),
            modifier = Modifier.width(104.dp),
            decorationBox = { inner ->
                Row(
                    Modifier
                        .heightIn(min = 34.dp)
                        .border(1.dp, if (invalid) colors.error else colors.outline, androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) { inner() }
                    if (def.unit.isNotEmpty() && def.unit.length <= 8) Text(def.unit, fontSize = 11.sp, color = colors.onSurfaceVariant)
                }
            },
        )
        Spacer(Modifier.width(4.dp))
        RepeatButton("+", "${def.label} を増やす", { stepValue(def, current, 1)?.let(onChange) }, Modifier.size(32.dp))
    }
}

/** Step of the −/+ buttons for [def] at [v]: whole units for temperatures and counts, finer for small values. */
internal fun stepOf(def: OptionDef, v: Double, percent: Boolean): Double = when {
    def.type == OptionType.INT || percent -> 1.0
    def.unit.contains("°C") || def.unit.contains("℃") -> 1.0
    kotlin.math.abs(v) >= 1000 -> 100.0
    kotlin.math.abs(v) >= 100 -> 5.0
    kotlin.math.abs(v) >= 10 -> 1.0
    kotlin.math.abs(v) >= 1 -> 0.1
    else -> 0.01
}

/** [text] moved by [steps] steps, kept inside the option's range; null if it is not a number. */
internal fun stepValue(def: OptionDef, text: String, steps: Int): String? {
    val t = text.trim()
    val percent = t.endsWith("%")
    val v = t.removeSuffix("%").toDoubleOrNull() ?: return null
    val step = stepOf(def, v, percent)
    var n = Math.round((v + steps * step) / step) * step
    if (!percent || def.type == OptionType.PERCENT) {
        def.min?.let { n = maxOf(n, it) }
        def.max?.let { n = minOf(n, it) }
    }
    if (percent) n = maxOf(n, 0.0)
    val decimals = when {
        def.type == OptionType.INT || step >= 1 -> 0
        step >= 0.1 -> 1
        else -> 2
    }
    val s = if (decimals == 0) Math.round(n).toString() else String.format(java.util.Locale.ROOT, "%.${decimals}f", n)
    return if (percent) "$s%" else s
}

internal fun isValidNumber(def: OptionDef, text: String): Boolean {
    val t = text.trim()
    val number = when (def.type) {
        OptionType.PERCENT -> t.removeSuffix("%").toDoubleOrNull()
        OptionType.FLOAT_OR_PERCENT -> t.removeSuffix("%").toDoubleOrNull()
        OptionType.INT -> t.toIntOrNull()?.toDouble()
        OptionType.FLOAT -> t.toDoubleOrNull()
        else -> return true
    } ?: return def.openChoices && def.choices.any { it.first == t }
    if (t.endsWith("%") && def.type == OptionType.FLOAT_OR_PERCENT) return number >= 0
    return (def.min == null || number >= def.min!!) && (def.max == null || number <= def.max!!)
}

@Composable
private fun TextEditButton(def: OptionDef, value: String, onChange: (String) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    TextButton(onClick = { editing = true }) {
        Text(if (value.isBlank()) "（なし）" else "${value.lines().size} 行", fontSize = 14.sp)
        Text("  編集", fontSize = 12.sp)
    }
    if (editing) {
        var text by remember { mutableStateOf(value) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(def.label) },
            text = {
                OutlinedTextField(
                    text,
                    { text = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp, max = 420.dp),
                    textStyle = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = { TextButton(onClick = { onChange(text); editing = false }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("キャンセル") } },
        )
    }
}

/** Explanation of a setting (Bambu Studio's tooltip). */
@Composable
internal fun SettingInfoDialog(def: OptionDef, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(def.label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (def.tooltip.isNotBlank()) Text(def.tooltip, fontSize = 14.sp)
                val range = listOfNotNull(def.min?.let { "最小 ${fmt(it)}" }, def.max?.let { "最大 ${fmt(it)}" })
                if (range.isNotEmpty()) Text(range.joinToString(" / ") + " " + def.unit, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(def.key, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } },
    )
}

private fun fmt(d: Double): String = if (d == d.toLong().toDouble()) d.toLong().toString() else d.toString()
