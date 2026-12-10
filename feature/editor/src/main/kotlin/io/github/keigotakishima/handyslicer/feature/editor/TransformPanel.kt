package io.github.keigotakishima.handyslicer.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.keigotakishima.handyslicer.core.ui.ActionPill
import io.github.keigotakishima.handyslicer.core.ui.Hint
import io.github.keigotakishima.handyslicer.core.ui.NumberDialog
import io.github.keigotakishima.handyslicer.core.ui.SmallButton
import io.github.keigotakishima.handyslicer.core.ui.ToolActions
import io.github.keigotakishima.handyslicer.core.ui.ValueRow
import java.util.Locale

/** Bottom of a tool screen: the value being changed, the tool's shortcuts, and ✕ / mode ▾ / ✓. */
@Composable
internal fun ToolPanel(state: EditorUiState, vm: EditorViewModel, tool: EditTool) {
    var menu by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    val p = state.param
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(top = 4.dp)) {
        if (tool == EditTool.LAY_ON_FACE) {
            Text(
                "下にしたい面を 3D ビューでタップしてください（何度でも選び直せます）",
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                fontSize = 13.sp, color = Hint,
            )
        } else if (state.selected != null) {
            ValueRow(
                label = p.label,
                valueText = format(vm.valueOf(p)) + " " + p.unit,
                onStep = { vm.nudge(p, it) },
                onType = { typing = true },
                onDialStart = { vm.beginDial(p) },
                onDialSteps = { vm.dialTo(p, it) },
                onDialEnd = vm::endDial,
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                when (tool) {
                    EditTool.MOVE -> SmallButton("中央へ", vm::centerSelected)
                    EditTool.ROTATE -> {
                        val axis = when (p) { ToolParam.RX -> 0; ToolParam.RY -> 1; else -> 2 }
                        SmallButton("−90°", { vm.rotateBy(axis, -90f) })
                        SmallButton("+90°", { vm.rotateBy(axis, 90f) })
                        SmallButton("リセット", vm::resetRotation)
                    }
                    EditTool.SCALE -> {
                        SmallButton("縦横比を固定", { vm.setUniformScale(!state.uniformScale) }, selected = state.uniformScale)
                        SmallButton("100%", vm::resetScale)
                    }
                    EditTool.LAY_ON_FACE -> Unit
                }
            }
        }
        ToolActions(onCancel = vm::cancelTool, onApply = vm::applyTool) {
            if (tool != EditTool.LAY_ON_FACE) {
                Box {
                    ActionPill(p.label, format(vm.valueOf(p)) + " " + p.unit) { menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        for (q in ToolParam.of(tool)) {
                            DropdownMenuItem(
                                text = { Text("${q.label}   ${format(vm.valueOf(q))} ${q.unit}") },
                                onClick = { vm.setParam(q); menu = false },
                            )
                        }
                    }
                }
            } else {
                Text(tool.label, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    if (typing) {
        NumberDialog(p.label + "（${p.unit}）", format(vm.valueOf(p)), onDismiss = { typing = false }) {
            vm.setValue(p, it.toFloat()); typing = false
        }
    }
}

internal fun format(v: Float): String =
    String.format(Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.').let { if (it == "-0") "0" else it }
