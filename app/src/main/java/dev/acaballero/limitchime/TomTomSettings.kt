package dev.acaballero.limitchime

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TomTomSettings(context: Context, active: Boolean) {
    val app = context.applicationContext
    val credentials = remember(app) { TomTomPrefs(app) }
    var hasKey by remember { mutableStateOf(credentials.hasKey) }
    var online by remember { mutableStateOf(credentials.enabled) }
    var expanded by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(active) { if (active) { key = ""; editing = false } }
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("TomTom online", style = MaterialTheme.typography.titleLarge)
                Text(if (online) "Respaldo activado · experimental" else "Desactivado · OpenStreetMap offline",
                    style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick = { expanded = !expanded; if (!expanded) { key = ""; editing = false } }) {
                Text(if (expanded) "Ocultar" else "Configurar")
            }
        }
        if (expanded) {
            Text("Si OpenStreetMap no tiene límite, LimitChime envía puntos GPS a TomTom para identificar el tramo. Consume la cuota de tu clave. Configúralo en parado.", style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Usar TomTom si falta el límite", Modifier.weight(1f))
                Switch(checked = online, enabled = !active && hasKey && !pending, onCheckedChange = {
                    credentials.toggle(it)
                    online = credentials.enabled
                    status = null
                })
            }
            TextButton(onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://docs.tomtom.com/platform/documentation/my-tomtom/how-to-get-a-tomtom-api-key"))) }
            }, enabled = !active) { Text("Cómo crear mi propia clave") }
            if (!hasKey || editing) {
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it.take(160); status = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Clave API de TomTom") },
                    singleLine = true,
                    enabled = !active && !pending,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(),
                )
                TextButton(onClick = {
                    val candidate = key.trim()
                    if (!candidate.matches(Regex("[A-Za-z0-9._~-]{12,128}"))) {
                        status = "El formato de la clave no parece válido."
                        return@TextButton
                    }
                    key = ""
                    pending = true
                    scope.launch {
                        try {
                            val saved = withContext(Dispatchers.IO) { credentials.save(candidate) }
                            hasKey = credentials.hasKey
                            online = credentials.enabled
                            if (saved) {
                                editing = false
                                status = "Clave guardada. Comprueba la conexión antes de activar."
                            } else status = "No se pudo guardar la clave."
                        } finally { pending = false }
                    }
                }, enabled = !active && !pending && key.isNotBlank()) { Text("Guardar clave") }
            } else {
                Text("Clave guardada en este móvil.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { key = ""; editing = true; status = null }, enabled = !active && !pending) { Text("Cambiar clave") }
                TextButton(onClick = {
                    credentials.forget()
                    hasKey = credentials.hasKey
                    online = credentials.enabled
                    status = "Clave eliminada."
                }, enabled = !active && !pending) { Text("Borrar clave") }
                TextButton(onClick = {
                    pending = true
                    status = "Probando con un punto público, no con tu ubicación…"
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) { TomTomProvider.testConnection(app) }
                            status = if (result == TomTomStatus.OK) "Conexión comprobada. La prueba no verifica la cobertura de tu zona."
                                else result.label
                        }
                        finally { pending = false }
                    }
                }, enabled = !active && !pending) { Text("Comprobar conexión") }
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
    HorizontalDivider()
}
