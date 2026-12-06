package dev.acaballero.limitchime

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
internal fun OverlaySettings(drive: DriveState, place: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { OverlayPrefs(context) }
    val painter = remember(context) { OverlayFace(context) }
    val screen = LocalConfiguration.current
    val maxWidth = screen.screenWidthDp.coerceIn(OverlayStyle.MIN_WIDTH,OverlayStyle.MAX_WIDTH)
    val maxHeight = screen.screenHeightDp.coerceIn(OverlayStyle.MIN_HEIGHT,OverlayStyle.MAX_HEIGHT)
    var style by remember { mutableStateOf(prefs.load()) }
    var log by remember { mutableStateOf<String?>(null) }
    var missing by remember { mutableStateOf(false) }
    val enabled = !drive.active
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    fun update(next: OverlayStyle, save: Boolean = true) {
        style = next.safe()
        if (save) prefs.save(style)
    }
    fun fit(next: OverlayStyle) = next.copy(widthDp = next.widthDp.coerceAtMost(maxWidth),heightDp=next.heightDp.coerceAtMost(maxHeight))
    Column(Modifier.fillMaxWidth().padding(top=15.dp,bottom=26.dp)) {
        Text("Vista previa",fontSize=22.sp,fontWeight=FontWeight.SemiBold)
        Text("46 km/h de ejemplo. No activa el GPS ni pide permisos.",color=quiet)
        Canvas(Modifier.padding(top=10.dp).fillMaxWidth().height(210.dp)
            .background(Color(0xFF48504D))
            .semantics { contentDescription = "Vista previa del flotante: velocidad 46 km/h, " + if (missing) "límite desconocido" else "límite 50 km/h" }) {
            // Fixed schematic lines behind the popup make transparency easy to judge.
            for (i in -3..7) {
                val x=i*size.width/5f
                drawLine(Color(0xFF5C6662),Offset(x,0f),Offset(x-98.dp.toPx(),size.height),2.dp.toPx())
            }
            drawLine(Color(0xFF657D74),Offset(0f,size.height*.73f),Offset(size.width,size.height*.29f),6.dp.toPx())
            val s=fit(style)
            val requestedW=s.widthDp.dp.toPx();val requestedH=s.heightDp.dp.toPx()
            val scale=min(1f,minOf((size.width-18.dp.toPx()).coerceAtLeast(1f)/requestedW,
                (size.height-18.dp.toPx()).coerceAtLeast(1f)/requestedH))
            val w=requestedW*scale;val h=requestedH*scale
            val x=(size.width-w)/2f;val y=(size.height-h)/2f
            val c=drawContext.canvas.nativeCanvas
            c.save()
            c.translate(x,y)
            val alpha=c.saveLayerAlpha(0f,0f,w,h,(s.opacity*2.55f).roundToInt())
            painter.draw(c,w,h,scale*requestedW/s.widthDp,s,DriveState(speedKmh=46,limitKmh=if (missing) null else 50))
            c.restoreToCount(alpha)
            c.restore()
        }
        ToggleOverlay("Simular límite desconocido",missing,true) { missing=it }
        if (drive.overlayVisible) {
            Row(Modifier.fillMaxWidth().padding(bottom=6.dp),verticalAlignment=Alignment.CenterVertically) {
                Text("Mueve o estira el flotante con el vehículo parado.",Modifier.weight(1f),color=quiet)
                TextButton(onClick=place) { Text(if (drive.overlayEditing) "Guardar posición" else "Colocar") }
            }
        }
        if (!enabled) Text("Para cambiar el diseño, finaliza el trayecto.",color=quiet)
        HorizontalDivider(Modifier.padding(vertical=11.dp))
        OverlaySelector("Preajuste","Elegir preajuste",OverlayPreset.entries.map { it to it.title },enabled) {
            log=null; update(fit(it.model))
        }
        OverlaySelector("Diseño",style.layout.title,OverlayLayout.entries.map { it to it.title },enabled) {
            log=null
            val suggested=if (it==OverlayLayout.TOWER && style.heightDp<97) 146 else style.heightDp
            update(fit(style.copy(layout=it,heightDp=suggested)))
        }
        OverlaySelector("Tipografía",style.font.title,OverlayNumberFont.entries.map { it to it.title },enabled) {
            update(style.copy(font=it))
        }
        if (style.layout.fit(fit(style).widthDp.toFloat(),fit(style).heightDp.toFloat())!=style.layout)
            Text("El diseño se adapta al formato horizontal a este tamaño.",color=quiet)
        if (fit(style).widthDp<115 || fit(style).heightDp<54)
            Text("A este tamaño se ocultan las etiquetas secundarias.",color=quiet)
        HorizontalDivider(Modifier.padding(vertical=11.dp))
        Text("Tamaño y posición",fontWeight=FontWeight.SemiBold,fontSize=18.sp)
        OverlayScale("Ancho",fit(style).widthDp,OverlayStyle.MIN_WIDTH,maxWidth,"dp",enabled,
            { update(style.copy(widthDp=it),save=false) },{ prefs.save(style) })
        OverlayScale("Alto",fit(style).heightDp,OverlayStyle.MIN_HEIGHT,maxHeight,"dp",enabled,
            { update(style.copy(heightDp=it),save=false) },{ prefs.save(style) })
        ExactSize(style,maxWidth,maxHeight,enabled) { w,h -> update(style.copy(widthDp=w,heightDp=h)) }
        Text("Si prefieres usar el gesto, arrastra desde abajo a la derecha para ajustar ancho y alto por separado.",color=quiet)
        HorizontalDivider(Modifier.padding(vertical=11.dp))
        Text("Apariencia",fontWeight=FontWeight.SemiBold,fontSize=18.sp)
        OverlayScale("Opacidad",style.opacity,20,100,"%",enabled,
            { update(style.copy(opacity=it),save=false) },{ prefs.save(style) })
        Text("En marcha Android limita la opacidad para dejar pasar los toques. Con poca opacidad cuesta más leerlo.",color=quiet)
        OverlayScale("Relleno",style.insetDp,0,14,"dp",enabled,
            { update(style.copy(insetDp=it),save=false) },{ prefs.save(style) })
        ColorSettings(style,enabled) { bg,fg ->
            val next=style.withColors(bg,fg)
            log=if (next.foreground!=fg) "Ajusté el texto al blanco o negro para mantener el contraste." else null
            update(next)
        }
        log?.let { Text(it,color=quiet) }
        HorizontalDivider(Modifier.padding(vertical=11.dp))
        Text("Elementos",fontWeight=FontWeight.SemiBold,fontSize=18.sp)
        ToggleOverlay("Mostrar velocidad",style.showSpeed,enabled && (style.showLimit || !style.showSpeed)) {
            update(style.copy(showSpeed=it))
        }
        ToggleOverlay("Mostrar límite",style.showLimit,enabled && (style.showSpeed || !style.showLimit)) {
            update(style.copy(showLimit=it))
        }
        ToggleOverlay("Mostrar km/h",style.showUnit,enabled && style.showSpeed) { update(style.copy(showUnit=it)) }
        ToggleOverlay("Mostrar etiqueta LÍMITE",style.showLimitLabel,enabled && style.showLimit) { update(style.copy(showLimitLabel=it)) }
        ToggleOverlay("Mostrar fuente offline",style.showSource,enabled && style.showLimit && style.showLimitLabel) { update(style.copy(showSource=it)) }
        ToggleOverlay("Mostrar separador",style.showDivider,enabled && style.showSpeed && style.showLimit) { update(style.copy(showDivider=it)) }
        ToggleOverlay("Mostrar borde",style.showBorder,enabled) { update(style.copy(showBorder=it)) }
        Text("Se muestra como mínimo velocidad o límite. Un límite desconocido nunca se dibuja como una señal.",color=quiet)
        TextButton(onClick={ prefs.reset();style=prefs.load();log="Flotante restablecido." },enabled=enabled) {
            Text("Restablecer flotante")
        }
    }
}

@Composable
private fun <T> OverlaySelector(title: String, current: String, options: List<Pair<T,String>>, enabled: Boolean, change: (T)->Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical=2.dp),verticalAlignment=Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
        Box {
            OutlinedButton(onClick={open=true},enabled=enabled) { Text(current) }
            DropdownMenu(expanded=open,onDismissRequest={open=false}) {
                options.forEach { (value,label) ->
                    DropdownMenuItem(text={Text(label)},onClick={open=false;change(value)})
                }
            }
        }
    }
}

@Composable
private fun OverlayScale(title: String, value: Int, min: Int, max: Int, unit: String, enabled: Boolean,
                         change: (Int)->Unit, finish: ()->Unit) {
    Text("$title: $value $unit",Modifier.padding(top=8.dp),fontWeight=FontWeight.SemiBold)
    if (max>min) Slider(value=value.toFloat(),onValueChange={change(it.roundToInt())},
        onValueChangeFinished=finish,valueRange=min.toFloat()..max.toFloat(),enabled=enabled,
        modifier=Modifier.semantics { contentDescription=title })
}

@Composable
private fun ExactSize(style: OverlayStyle, maxWidth: Int, maxHeight: Int, enabled: Boolean, apply: (Int,Int)->Unit) {
    var opened by remember { mutableStateOf(false) }
    TextButton(onClick={opened=!opened},enabled=enabled) { Text(if (opened) "Cerrar medidas" else "Escribir medidas") }
    if (!opened) return
    var w by remember(style.widthDp) { mutableStateOf(style.widthDp.coerceAtMost(maxWidth).toString()) }
    var h by remember(style.heightDp) { mutableStateOf(style.heightDp.coerceAtMost(maxHeight).toString()) }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(w,{w=it.filter(Char::isDigit).take(4)},Modifier.weight(1f),label={Text("Ancho en dp")},
            enabled=enabled,singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
        OutlinedTextField(h,{h=it.filter(Char::isDigit).take(4)},Modifier.weight(1f),label={Text("Alto en dp")},
            enabled=enabled,singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
    }
    val ww=w.toIntOrNull();val hh=h.toIntOrNull()
    TextButton(onClick={ if (ww!=null && hh!=null) apply(ww,hh) },
        enabled=enabled && ww!=null && ww in OverlayStyle.MIN_WIDTH..maxWidth && hh!=null && hh in OverlayStyle.MIN_HEIGHT..maxHeight) {
        Text("Aplicar medidas")
    }
}

@Composable
private fun ColorSettings(style: OverlayStyle, enabled: Boolean, apply: (Int,Int)->Unit) {
    var opened by remember { mutableStateOf(false) }
    TextButton(onClick={opened=!opened},enabled=enabled) { Text(if (opened) "Cerrar colores" else "Colores personalizados") }
    if (!opened) return
    fun hex(value: Int)=String.format(Locale.ROOT,"%06X",value and 0xffffff)
    var bg by remember(style.background) { mutableStateOf(hex(style.background)) }
    var fg by remember(style.foreground) { mutableStateOf(hex(style.foreground)) }
    OverlaySelector("Fondo rápido", "Elegir", listOf(
        OverlayStyle.GRAPHITE to "Grafito", 0xFFF9EFD9.toInt() to "Crema",
        0xFF141E2C.toInt() to "Azul noche", 0xFF142925.toInt() to "Verde oscuro",
        0xFF391D27.toInt() to "Vino",
    ), enabled) { apply(it,style.foreground) }
    OverlaySelector("Texto rápido", "Elegir", listOf(
        OverlayStyle.WHITE_PHOSPHOR to "Blanco fósforo", 0xFFFFCB80.toInt() to "Ámbar",
        0xFFC9EDFA.toInt() to "Azul hielo", 0xFFD8F3DE.toInt() to "Verde claro",
        0xFF2D2924.toInt() to "Negro cálido",
    ), enabled) { apply(style.background,it) }
    fun clean(value: String) = value.uppercase(Locale.ROOT).filter { it in "0123456789ABCDEF" }.take(6)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(bg,{bg=clean(it)},Modifier.weight(1f),label={Text("Fondo #RRGGBB")},enabled=enabled,singleLine=true)
        OutlinedTextField(fg,{fg=clean(it)},Modifier.weight(1f),label={Text("Texto #RRGGBB")},enabled=enabled,singleLine=true)
    }
    val a=bg.takeIf { it.length==6 }?.toIntOrNull(16)
    val b=fg.takeIf { it.length==6 }?.toIntOrNull(16)
    TextButton(onClick={ if (a!=null && b!=null) apply(a or 0xff000000.toInt(),b or 0xff000000.toInt()) },
        enabled=enabled && a!=null && b!=null) { Text("Aplicar colores") }
}

@Composable
private fun ToggleOverlay(text: String, checked: Boolean, enabled: Boolean, change: (Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=49.dp),verticalAlignment=Alignment.CenterVertically) {
        Text(text,Modifier.weight(1f))
        Switch(checked=checked,onCheckedChange=change,enabled=enabled,modifier=Modifier.semantics { contentDescription=text })
    }
}
