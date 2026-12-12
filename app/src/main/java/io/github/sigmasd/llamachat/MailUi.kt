package io.github.sigmasd.llamachat

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Settings' Email: adding the Gmail the model may read, with an app password, or removing it. */
@Composable
fun MailSettings() {
    val s by Prefs.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var connecting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var connected by remember { mutableStateOf<Int?>(null) }

    if (s.mailAddress.isNotBlank() && s.mailPassword.isNotBlank()) {
        Text(
            "The model can search and read ${s.mailAddress}: it never sends, deletes, moves or marks a mail. " +
                "Once a chat read email, what reaches the web waits for your tap." +
                (connected?.let { " Connected: ${"%,d".format(it)} mails." } ?: ""),
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(onClick = {
            Prefs.update { it.copy(mailAddress = "", mailPassword = "") }
            connected = null
        }) { Text("Remove") }
        return
    }

    Text(
        "Let the model search and read your Gmail (it never sends, deletes or marks anything). It signs in with an " +
            "app password you make for Llama Chat in your Google account, which needs 2-Step Verification on.",
        style = MaterialTheme.typography.bodyMedium,
    )
    OutlinedButton(onClick = {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Mail.APP_PASSWORDS)))
        } catch (_: ActivityNotFoundException) {
            error = "No browser to open ${Mail.APP_PASSWORDS}"
        }
    }) { Text("Make an app password") }
    Text(
        "Name it Llama Chat and tap Create, then copy the 16 letters Google shows.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.outline,
    )
    var address by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(
        address, { address = it; error = null }, Modifier.fillMaxWidth(), label = { Text("Gmail address") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
    )
    OutlinedTextField(
        password, { password = it; error = null }, Modifier.fillMaxWidth(), label = { Text("App password") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(
            enabled = !connecting && '@' in address && password.isNotBlank(),
            onClick = {
                connecting = true
                error = null
                // Gmail addresses without the domain are common to type: add it.
                val a = address.trim().let { if ('@' in it) it else "$it@gmail.com" }
                val p = password.replace(" ", "").trim()
                scope.launch {
                    try {
                        connected = Mail.check(a, p)
                        Prefs.update { it.copy(mailAddress = a, mailPassword = p) }
                        password = ""
                    } catch (e: Exception) {
                        error = e.message ?: e.toString()
                    } finally {
                        connecting = false
                    }
                }
            },
        ) { Text("Connect") }
        if (connecting) Text("Connecting…")
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}
