package com.usemagpie.app.ui.log

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogScreen(nav: NavController, vm: LogViewModel = viewModel()) {
    val lines by vm.lines.collectAsStateWithLifecycle()
    var paused by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val hScroll = rememberScrollState()

    LaunchedEffect(lines.size, paused) {
        if (!paused && lines.isNotEmpty()) listState.animateScrollToItem(lines.size - 1)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("日志 (${lines.size})") },
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
                actions = {
                    IconButton(onClick = { paused = !paused; vm.setPaused(paused) }) {
                        Icon(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause, if (paused) "继续" else "暂停")
                    }
                    IconButton(onClick = { vm.clear() }) { Icon(Icons.Default.Delete, "清空") }
                },
            )
        },
    ) { pad ->
        val bg = Color(0xFF0D0F13)
        Box(Modifier.padding(pad).fillMaxSize().background(bg)) {
            if (lines.isEmpty()) {
                Text("暂无日志，启动网关后这里会实时显示输出", color = Color(0xFF6B7280), modifier = Modifier.padding(16.dp))
            } else {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(8.dp)) {
                    itemsIndexed(lines) { _, line ->
                        val color = when {
                            line.contains("[app]") -> Color(0xFF9ECBFF)
                            line.contains("error", true) || line.contains("fail", true) -> Color(0xFFFF8A80)
                            else -> Color(0xFFC9D1D9)
                        }
                        Text(
                            text = line,
                            color = color,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            modifier = Modifier.horizontalScroll(hScroll).padding(vertical = 1.dp),
                        )
                    }
                }
            }
        }
    }
}
