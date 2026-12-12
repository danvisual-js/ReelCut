package com.reelcut.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.media3.common.util.UnstableApi
import com.reelcut.app.ui.CaptionReviewScreen
import com.reelcut.app.ui.DoneScreen
import com.reelcut.app.ui.EditorScreen
import com.reelcut.app.ui.FailedScreen
import com.reelcut.app.ui.WorkingScreen

val Accent = Color(0xFFFF4D6D)

@UnstableApi
class MainActivity : ComponentActivity() {
    private val vm: EditorViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Accent,
                    onPrimary = Color.White,
                    secondary = Color(0xFFFFB3C1),
                    background = Color(0xFF0E0E12),
                    surface = Color(0xFF0E0E12),
                    surfaceVariant = Color(0xFF1C1C24),
                    surfaceContainer = Color(0xFF17171E),
                    surfaceContainerHigh = Color(0xFF1F1F28),
                ),
            ) {
                val stage = vm.stage
                // Rendering stops if the screen locks and Android pauses the app, so keep it awake.
                LaunchedEffect(stage is Stage.Working) {
                    if (stage is Stage.Working) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                BackHandler(enabled = stage !is Stage.Editing) {
                    if (stage is Stage.Working) vm.cancel() else vm.backToEditing()
                }
                when (stage) {
                    Stage.Editing -> EditorScreen(vm)
                    is Stage.Working -> WorkingScreen(stage, onCancel = vm::cancel)
                    is Stage.ReviewCaptions -> CaptionReviewScreen(
                        initial = stage.captions,
                        onRender = vm::finish,
                        onSkip = { vm.finish(emptyList()) },
                    )
                    is Stage.Done -> DoneScreen(stage, onEditAgain = vm::backToEditing, onNew = vm::startOver)
                    is Stage.Failed -> FailedScreen(stage.message, onBack = vm::backToEditing)
                }
            }
        }
    }
}
