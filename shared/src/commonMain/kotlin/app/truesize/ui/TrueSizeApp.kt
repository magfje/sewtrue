package app.truesize.ui

import app.truesize.i18n.tr
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.truesize.app.AppController
import app.truesize.app.Step

/** Root of the app UI, shared across platforms. [onPickFile] opens the platform file picker. */
@Composable
fun TrueSizeApp(controller: AppController, onPickFile: () -> Unit) {
    val s by controller.state.collectAsState()
    TrueSizeTheme(useMaterialYou = s.prefs.useMaterialYou) {
      // Re-create the whole tree when the language changes so every tr() is evaluated again.
      androidx.compose.runtime.key(s.prefs.language) {
        AnimatedContent(s.step, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "step") { step ->
            when (step) {
                Step.ONBOARDING -> OnboardingScreen(controller, s)
                Step.HOME -> HomeScreen(controller, s, onPickFile)
                Step.IMAGE_SIZE -> ImageSizeScreen(controller, s)
                Step.LAYERS -> LayersScreen(controller, s)
                Step.PRINTER -> PrinterScreen(controller, s)
                Step.TEST_PRINT -> TestPrintScreen(controller, s)
                Step.MEASURE -> MeasureScreen(controller, s)
                Step.ADJUST -> AdjustScreen(controller, s)
                Step.RESULT -> ResultScreen(controller, s)
                Step.PRINT_ALL -> PrintAllScreen(controller, s)
                Step.DONE -> DoneScreen(controller, s)
                Step.SETTINGS -> SettingsScreen(controller, s)
                Step.ADVANCED -> AdvancedScreen(controller, s)
            }
        }
        SuspiciousDialog(controller, s)
        s.busy?.let { busy ->
            AlertDialog(
                onDismissRequest = {},
                properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
                title = { Text(busy.title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        if (busy.progress != null) {
                            LinearProgressIndicator(progress = { busy.progress }, modifier = Modifier.fillMaxWidth())
                        } else {
                            CircularProgressIndicator(Modifier.size(40.dp))
                        }
                        busy.detail?.let { Text(it, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center) }
                    }
                },
                confirmButton = {
                    if (busy.cancellable) TextButton(onClick = controller::cancelJob, modifier = Modifier.heightIn(min = 48.dp)) { Text(tr("Cancel")) }
                },
            )
        }
        s.message?.let { msg ->
            AlertDialog(
                onDismissRequest = controller::dismissMessage,
                title = { Text(msg.title) },
                text = { Text(msg.text, style = MaterialTheme.typography.bodyLarge) },
                confirmButton = {
                    if (msg.actionLabel != null && msg.action != null) {
                        TextButton(onClick = { controller.dismissMessage(); msg.action.invoke() }, modifier = Modifier.heightIn(min = 48.dp)) { Text(msg.actionLabel) }
                    } else {
                        TextButton(onClick = controller::dismissMessage, modifier = Modifier.heightIn(min = 48.dp)) { Text(tr("OK")) }
                    }
                },
                dismissButton = if (msg.actionLabel != null) ({
                    TextButton(onClick = controller::dismissMessage, modifier = Modifier.heightIn(min = 48.dp)) { Text(tr("Not now")) }
                }) else null,
            )
        }
      }
    }
}
