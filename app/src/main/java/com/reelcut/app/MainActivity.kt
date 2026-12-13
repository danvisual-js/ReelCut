package com.reelcut.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.media3.common.util.UnstableApi
import com.reelcut.app.ui.AddMediaScreen
import com.reelcut.app.ui.C
import com.reelcut.app.ui.EditorScreen
import com.reelcut.app.ui.ExportScreen
import com.reelcut.app.ui.HomeScreen
import com.reelcut.app.ui.ReelCutTheme
import com.reelcut.app.ui.RenderScreen
import com.reelcut.app.ui.SettingsScreen

@UnstableApi
class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        // Draw behind the system bars; the root pads for bars and the keyboard,
        // so typing never hides the field you're in.
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        setContent {
            ReelCutTheme {
                Box(Modifier.fillMaxSize().background(C.Bg).safeDrawingPadding()) {
                    BackHandler(enabled = vm.stack.size > 1) { vm.back() }
                    when (val s = vm.screen) {
                        Screen.Home -> HomeScreen(vm)
                        is Screen.AddMedia -> AddMediaScreen(vm, s.projectId, s.adding)
                        is Screen.Editor -> EditorScreen(vm, vm.editorFor(s.projectId))
                        is Screen.Export -> ExportScreen(vm, s.projectId)
                        is Screen.Render -> RenderScreen(vm, s.projectId)
                        Screen.Settings -> SettingsScreen(vm)
                    }
                    vm.message?.let { msg ->
                        AlertDialog(
                            onDismissRequest = { vm.message = null },
                            confirmButton = { TextButton(onClick = { vm.message = null }) { Text("OK") } },
                            text = { Text(msg) },
                            containerColor = C.Raised,
                        )
                    }
                }
            }
        }
    }
}
