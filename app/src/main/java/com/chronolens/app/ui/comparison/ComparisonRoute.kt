package com.chronolens.app.ui.comparison
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.chronolens.app.domain.model.ComparisonMode

@Composable
fun ComparisonRoute() {
    var mode by remember { mutableStateOf(ComparisonMode.OVERLAY) }
    Scaffold(
        topBar = {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth().statusBarsPadding()
            ) {
                ComparisonMode.entries.forEachIndexed { idx, item ->
                    SegmentedButton(
                        selected = mode == item,
                        onClick = { mode = item },
                        shape = SegmentedButtonDefaults.itemShape(idx, ComparisonMode.entries.size)
                    ) { Text(item.title, maxLines = 1) }
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
            Text("Режим: ${mode.title}")
        }
    }
}
