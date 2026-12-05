package dev.acaballero.limitchime

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun AlertSoundSettings(
    pattern: AlertPattern,
    canEdit: Boolean,
    alertsEnabled: Boolean,
    hasCustom: Boolean,
    customName: String?,
    onChange: (AlertPattern) -> Unit,
    onImport: () -> Unit,
    onRestore: () -> Unit,
    onTestError: () -> Unit,
) {
    val context = LocalContext.current
    val isTesting by DriveService.soundPreviewActive.collectAsStateWithLifecycle()
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    DisposableEffect(Unit) { onDispose { DriveService.stopSoundPreview() } }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp)) {
        Text("Sonido del aviso", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text(customName ?: if (hasCustom) "Audio personalizado" else "Tono de serie", color = secondary)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = {
                DriveService.stopSoundPreview()
                onImport()
            }, enabled = canEdit) { Text("Elegir audio") }
            if (hasCustom) TextButton(onClick = {
                DriveService.stopSoundPreview()
                onRestore()
            }, enabled = canEdit) { Text("Usar tono de serie") }
        }
        TextButton(onClick = {
            if (isTesting) DriveService.stopSoundPreview()
            else if (!DriveService.previewSound(context, maxClipMs = pattern.clipMs)) onTestError()
        }, enabled = canEdit || isTesting) { Text(if (isTesting) "Parar prueba" else "Probar sonido") }
        Text("La prueba reproduce el sonido una vez.", color = secondary, style = MaterialTheme.typography.bodySmall)
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text("Patrón del aviso", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        val enabled = canEdit
        if (!alertsEnabled) Text("Puedes configurar el patrón aunque el aviso esté apagado.",
            color = secondary, style = MaterialTheme.typography.bodySmall)
        Column(Modifier.selectableGroup()) {
            listOf(
                AlertMode.SINGLE to "Una vez por exceso",
                AlertMode.COUNTED to "Un número de veces",
                AlertMode.LOOP to "En bucle hasta bajar",
            ).forEach { (mode, label) ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 45.dp).selectable(
                        selected = pattern.mode == mode,
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { DriveService.stopSoundPreview(); onChange(pattern.copy(mode = mode)) },
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = pattern.mode == mode, onClick = null, enabled = enabled)
                    Text(label, Modifier.padding(start = 11.dp))
                }
            }
        }
        if (pattern.mode == AlertMode.SINGLE) {
            Text("Elige repeticiones o bucle para ajustar el intervalo.", color = secondary,
                style = MaterialTheme.typography.bodySmall)
        }
        if (pattern.mode != AlertMode.SINGLE) {
            var intervalInput by remember { mutableStateOf(AlertPattern.formatInterval(pattern.intervalMillis)) }
            val validInterval = AlertPattern.parseInterval(intervalInput)
            fun adjust(delta: Int) {
                val value = ((validInterval ?: pattern.intervalMillis) + delta)
                    .coerceIn(AlertPattern.MIN_INTERVAL_MS, AlertPattern.MAX_INTERVAL_MS)
                intervalInput = AlertPattern.formatInterval(value)
                DriveService.stopSoundPreview()
                onChange(pattern.copy(intervalMillis = value))
            }
            Text("Intervalo entre avisos", fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { adjust(-AlertPattern.STEP_MS) },
                    enabled = enabled && pattern.intervalMillis > AlertPattern.MIN_INTERVAL_MS,
                    modifier = Modifier.semantics { contentDescription = "Bajar intervalo" }) { Text("−0,1") }
                OutlinedTextField(
                    value = intervalInput,
                    onValueChange = { input ->
                        if (input.length <= 5 && input.all { it in '0'..'9' || it == ',' || it == '.' }) {
                            intervalInput = input
                            AlertPattern.parseInterval(input)?.let {
                                DriveService.stopSoundPreview()
                                onChange(pattern.copy(intervalMillis = it))
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    label = { Text("Segundos") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    enabled = enabled,
                    isError = validInterval == null,
                )
                OutlinedButton(onClick = { adjust(AlertPattern.STEP_MS) },
                    enabled = enabled && pattern.intervalMillis < AlertPattern.MAX_INTERVAL_MS,
                    modifier = Modifier.semantics { contentDescription = "Subir intervalo" }) { Text("+0,1") }
            }
            if (validInterval == null) {
                Text("Introduce de 0,5 a 120,0 s, con una décima como máximo. Sigue guardado: ${AlertPattern.formatInterval(pattern.intervalMillis)} s.",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (pattern.mode == AlertMode.COUNTED) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Veces: ${pattern.count}", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    OutlinedButton(
                        onClick = { onChange(pattern.copy(count = pattern.count - 1)) },
                        enabled = enabled && pattern.count > AlertPattern.MIN_COUNT,
                        modifier = Modifier.semantics { contentDescription = "Menos repeticiones" },
                    ) { Text("−") }
                    OutlinedButton(
                        onClick = { onChange(pattern.copy(count = pattern.count + 1)) },
                        enabled = enabled && pattern.count < AlertPattern.MAX_COUNT,
                        modifier = Modifier.padding(start = 8.dp).semantics { contentDescription = "Más repeticiones" },
                    ) { Text("+") }
                }
            }
            if (!isTesting) TextButton(onClick = {
                if (!DriveService.previewPattern(context, pattern)) onTestError()
            }, enabled = canEdit) { Text("Probar patrón (hasta 15 s)") }
            Text(
                "El sonido se corta al bajar del umbral. Si dura más que el intervalo, se recorta para no solaparlo.",
                Modifier.padding(top = 6.dp),
                color = secondary,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
