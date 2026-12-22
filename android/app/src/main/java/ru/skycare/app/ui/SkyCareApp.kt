package ru.skycare.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import ru.skycare.app.ui.common.BoardingPassScannerScreen
import ru.skycare.app.ui.scan.PassengerScreen
import ru.skycare.app.ui.scan.PassengerViewModel

enum class Page(val label: String, val title: String, val icon: ImageVector) {
    HOME("Главная", "Мой рейс", Icons.Default.Home),
    SERVICES("Услуги", "Мои услуги", Icons.AutoMirrored.Filled.List),
    INBOX("Уведомления", "Уведомления", Icons.Default.Notifications),
    PROFILE("Профиль", "Профиль", Icons.Default.Person),
}

@Composable
fun SkyCareApp(viewModel: PassengerViewModel = viewModel()) {
    var camera by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(false) }
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val unread = state.notices.count { it.unread }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, state.case?.id, state.case?.status) {
        if (state.case?.status == "active") {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    delay(60_000)
                    if (!viewModel.state.value.loading) viewModel.refresh()
                }
            }
        }
    }
    if (camera) {
        BoardingPassScannerScreen(
            onBarcode = { raw ->
                camera = false
                manual = false
                viewModel.scanRaw(raw)
            },
            onClose = { camera = false },
            onManual = { camera = false; manual = true },
        )
    } else {
        BackHandler(page != Page.HOME) { page = Page.HOME }
        Scaffold(bottomBar = {
            NavigationBar {
                Page.entries.forEach { item ->
                    NavigationBarItem(
                        selected = page == item,
                        onClick = { page = item },
                        icon = {
                            BadgedBox(badge = {
                                if (item == Page.INBOX && unread > 0) Badge { Text(unread.toString()) }
                            }) { Icon(item.icon, contentDescription = item.title) }
                        },
                        label = { Text(item.label, fontSize = 10.sp, letterSpacing = 0.sp) },
                    )
                }
            }
        }) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                key(page) {
                    PassengerScreen(viewModel, manual, { manual = it }, { camera = true }, page, { page = it })
                }
            }
        }
    }
}
