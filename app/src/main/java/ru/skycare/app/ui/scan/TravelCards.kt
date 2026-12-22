package ru.skycare.app.ui.scan

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import ru.skycare.app.R
import ru.skycare.app.core.ServiceType
import ru.skycare.app.ui.common.SectionCard

@Composable
internal fun SkyPanel(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(
        Brush.linearGradient(listOf(Color(0xFF102E69), Color(0xFF1256BC), Color(0xFF00799D))))) {
        Canvas(Modifier.matchParentSize()) {
            val center = Offset(size.width * .94f, size.height * .03f)
            for (i in 1..4) drawCircle(Color.White.copy(alpha = .085f), size.width * i * .15f,
                center, style = Stroke(1.dp.toPx()))
        }
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
                content = content)
        }
    }
}

@Composable
internal fun AirRoute(origin: String, destination: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(origin, style = MaterialTheme.typography.headlineMedium)
        Box(Modifier.weight(1f).height(42.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height
                val arc = Path().apply {
                    moveTo(0f, .8f*h)
                    quadraticBezierTo(w/2, -.25f*h, w, .8f*h)
                }
                drawPath(arc, Color.White.copy(alpha = .68f), style = Stroke(1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))))
                for (x in listOf(0f,w)) drawCircle(Color(0xFF7EF2DF), 3.dp.toPx(), Offset(x,h*.8f))
            }
            Icon(painterResource(R.drawable.ic_plane), null, Modifier.offset(y = (-8).dp).size(27.dp).rotate(90f))
        }
        Text(destination, style = MaterialTheme.typography.headlineMedium)
    }
}

@Composable
internal fun ServiceLine(type: ServiceType, subtitle: String) {
    val (icon, color) = when (type) {
        ServiceType.HOTEL -> R.drawable.ic_hotel to Color(0xFF245BCB)
        ServiceType.TRANSFER -> R.drawable.ic_transfer to Color(0xFF00796C)
        ServiceType.BAGGAGE -> R.drawable.ic_baggage to Color(0xFF7246BE)
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(46.dp).background(color, RoundedCornerShape(15.dp)), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), null, tint = Color.White)
        }
        Column {
            Text(type.title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun LoginCard(loading: Boolean, login: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    SectionCard("Доступ к проверке талона") {
        Text("Сервер запросил вход. Используйте только тестовый аккаунт пассажирского терминала. Соединение HTTP не зашифровано.")
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Логин") })
        OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Пароль") }, visualTransformation = PasswordVisualTransformation())
        Button({ login(name, password); password = "" }, Modifier.fillMaxWidth(),
            enabled = !loading && name.isNotBlank() && password.isNotBlank()) { Text("Проверить талон") }
    }
}
