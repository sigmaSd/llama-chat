package io.github.sigmasd.llamachat

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.launch

/** What's left to do before the model can use Termux, a step at a time, and a try of it. In Settings → Tools, once it's on. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TermuxSetup() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf(Termux.installed(context)) }
    var granted by remember { mutableStateOf(Termux.granted(context)) }
    var trying by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf<String?>(null) }
    var refused by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        installed = Termux.installed(context)
        granted = Termux.granted(context)
        onPauseOrDispose { }
    }
    val permit = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it; refused = !it }
    fun open(i: Intent?) = try {
        context.startActivity(i ?: throw ActivityNotFoundException())
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "It can't be opened from here", Toast.LENGTH_SHORT).show()
    }
    Column(Modifier.padding(top = 4.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val small = MaterialTheme.typography.bodySmall
        when {
            !installed -> {
                Text("Install Termux from F-Droid, then open it once so it can set itself up.", style = small)
                Pill("Get Termux", filled = true) { open(Intent(Intent.ACTION_VIEW, Uri.parse(Termux.SITE))) }
            }
            !granted -> {
                Text(if (refused) "Android said no. Allow “Run commands in Termux environment” in Llama Chat's permissions." else "Let Llama Chat run commands in Termux.", style = small)
                if (refused) Pill("Open its settings", filled = true) { open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
                else Pill("Allow", filled = true) { permit.launch(Termux.PERMISSION) }
            }
            else -> {
                Text("Once, paste this in Termux, so it takes commands from other apps. That's any app you also give Android's permission for it.", style = small)
                SelectionContainer { Text(Termux.ALLOW, style = small, fontFamily = FontFamily.Monospace) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Copy and open Termux") {
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Termux", Termux.ALLOW))
                        open(context.packageManager.getLaunchIntentForPackage(Termux.PACKAGE))
                    }
                    Pill(if (trying) "Trying…" else "Try it", filled = true, enabled = !trying) {
                        trying = true
                        said = null
                        scope.launch {
                            said = try {
                                Termux.run(context.applicationContext, "echo It works", 10, Termux.Session()).let { if ("It works" in it) "It works: the model can use Termux." else it }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                e.message ?: e.toString()
                            } finally {
                                trying = false
                            }
                        }
                    }
                }
                said?.let { Text(it, style = small, color = MaterialTheme.colorScheme.primary) }
            }
        }
        Text(
            "You see each command before it runs, unless you tap “Run all in this chat”, or “Run all for this agent” on an agent's. Commands can't reach Llama Chat's chats and files, but can change or send anything Termux has.",
            style = small, color = MaterialTheme.colorScheme.outline,
        )
    }
}
