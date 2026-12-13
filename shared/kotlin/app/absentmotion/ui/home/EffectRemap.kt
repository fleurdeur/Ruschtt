package app.absentmotion.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.effects.EffectCatalog
import app.absentmotion.effects.EffectDefinition
import app.absentmotion.i18n.text
import app.absentmotion.library.ImportReport
import app.absentmotion.library.ProjectStore
import app.absentmotion.model.XmlNode
import app.absentmotion.platform.LocalContext
import app.absentmotion.ui.theme.Am

/** Finds the original property names (including keyframed ones) for replacement. */
private fun sourceProperties(store: ProjectStore, report: ImportReport, gap: app.absentmotion.compat.EffectMigration.Gap): List<String> {
    val xml = store.text(report.id) ?: return gap.properties
    val root = runCatching { XmlNode.parse(xml, XmlNode.IMPORT_NODES) }.getOrNull() ?: return gap.properties
    val saved = mutableListOf<String>()
    fun findEffects(node: XmlNode) {
        if (node.name == "effect" && (node["id"] == gap.id || node["importedFrom"] == gap.id)) {
            saved += node.children.filter { it.name == "property" }.mapNotNull { it["name"] }
        }
        node.children.forEach(::findEffects)
    }
    findEffects(root)
    return (gap.properties + saved).distinct()
}

/** Lets the user replace every effect that an imported project or link could not carry over. */
@Composable
internal fun EffectRemapDialog(store: ProjectStore, reports: List<ImportReport>, onDone: (Int) -> Unit, onDismiss: () -> Unit) {
    if (reports.isEmpty()) return
    val context = LocalContext.current
    val catalog = remember { EffectCatalog.read(context) }
    val definitions = remember(catalog) { catalog.definitions.associateBy { it.id } }
    val byKey = remember(catalog) { catalog.definitions.associateBy { it.key } }
    val migration = remember(catalog) { runCatching { app.absentmotion.compat.EffectMigration.read(context, catalog) }.getOrNull() }
    val gaps = remember(reports) {
        reports.flatMap { report ->
            report.gaps.filter { it.missing }.map { report to it.copy(properties = sourceProperties(store, report, it)) }
        }
    }
    fun key(report: ImportReport, gap: app.absentmotion.compat.EffectMigration.Gap) = report.id + "\u0000" + gap.id
    fun resolve(id: String?): EffectDefinition? = id?.let { definitions[it] ?: byKey[it] }
    fun options(gap: app.absentmotion.compat.EffectMigration.Gap): List<EffectDefinition> {
        val usable = catalog.definitions.filter { it.available }
        val suggested = gap.suggestions.mapNotNull { resolve(it) }.filter { it.available }
        val words = (gap.label + " " + gap.properties.joinToString(" ")).lowercase().split(Regex("[^a-z0-9]+")).filter { it.length > 2 }.toSet()
        val scored = usable.filter { it !in suggested }.map { effect ->
            val text = (effect.name + " " + effect.description + " " + effect.params.joinToString(" ") { it.label }).lowercase()
            effect to words.count { text.contains(it) }
        }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
        return (suggested + scored).distinctBy { it.id }.ifEmpty { usable.take(40) }
    }
    // The preview screen reports unsupported effects without suggestions. If
    // this starts empty the dialog's Replace button stays disabled forever,
    // which looked like the button did nothing. Preselect the best available
    // match so the user can always confirm, then change any row they want.
    var choices by remember(reports) {
        mutableStateOf(gaps.mapNotNull { (report, gap) ->
            val pick = gap.mappedTo ?: options(gap).firstOrNull()?.id
            resolve(pick)?.takeIf { it.available }?.let { key(report, gap) to it.id }
        }.toMap())
    }
    var picking by remember(reports) { mutableStateOf<Pair<ImportReport, app.absentmotion.compat.EffectMigration.Gap>?>(null) }
    val ready = gaps.isNotEmpty() && gaps.all { (report, gap) -> choices[key(report, gap)] != null }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(context.getString(app.absentmotion.R.string.effect_remap_title), color = Am.Navy) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(context.getString(app.absentmotion.R.string.effect_remap_hint), color = Am.HomeDim, fontSize = 13.sp, lineHeight = 18.sp)
                for ((report, gap) in gaps) {
                    val chosen = resolve(choices[key(report, gap)])?.name
                    Column(Modifier.fillMaxWidth().padding(top = 12.dp).clickable { picking = report to gap }) {
                        Text(gap.label.replaceFirstChar { it.uppercase() }, color = Am.Navy, fontSize = 15.sp)
                        Text(chosen ?: context.getString(app.absentmotion.R.string.effect_remap_choose), color = if (chosen != null) Am.Accent else Am.HomeDim, fontSize = 13.sp)
                        if (gap.properties.isNotEmpty()) Text(gap.properties.joinToString(", "), color = Am.HomeDim, fontSize = 11.sp, maxLines = 2)
                        if (reports.size > 1) Text(report.title, color = Am.HomeDim, fontSize = 10.sp, maxLines = 1)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = ready, onClick = {
                val changed = reports.sumOf { report ->
                    val picks = gaps.filter { it.first.id == report.id }.mapNotNull { (_, gap) ->
                        choices[key(report, gap)]?.let { gap.id to it }
                    }.toMap()
                    if (picks.isEmpty()) 0 else store.remapEffects(report.id, picks, definitions, migration)
                }
                onDone(changed)
            }) { Text(context.getString(app.absentmotion.R.string.done), color = if (ready) Am.Navy else Am.HomeDim) }
        },
        dismissButton = { TextButton(onDismiss) { Text(context.getString(app.absentmotion.R.string.cancel), color = Am.Navy) } },
        containerColor = Am.Card,
    )
    picking?.let { (_, gap) ->
        AlertDialog(
            onDismissRequest = { picking = null },
            title = { Text(gap.label.replaceFirstChar { it.uppercase() }, color = Am.Navy) },
            text = {
                Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                    for (effect in options(gap)) {
                        Text(effect.name, Modifier.fillMaxWidth().clickable {
                            val owner = picking?.first
                            if (owner != null) choices = choices + (key(owner, gap) to effect.id)
                            picking = null
                        }.padding(vertical = 11.dp), color = Am.Navy, fontSize = 15.sp)
                    }
                }
            },
            confirmButton = { TextButton({ picking = null }) { Text(context.getString(app.absentmotion.R.string.cancel), color = Am.Navy) } },
            containerColor = Am.Card,
        )
    }
}