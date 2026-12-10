package io.github.sigmasd.llamachat

import android.app.NotificationManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A ringing reminder, full screen over the lock screen: dismiss it, or hear it again in 5 minutes. */
class AlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        val text = intent.getStringExtra("text").orEmpty()
        val id = intent.getIntExtra("notification", 0)
        fun stop() {
            getSystemService(NotificationManager::class.java).cancel(id) // the sound stops with it
            finish()
        }
        setContent {
            AppTheme {
                androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.background) {
                Column(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(32.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Ic(R.drawable.ic_alarm, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(
                        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()),
                        style = MaterialTheme.typography.displayLarge.copy(fontFamily = FontFamily.Serif),
                    )
                    Text(text, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = {
                            Schedules.remind(text, System.currentTimeMillis() + 5 * 60_000, alarm = true)
                            stop()
                        }) { Text("In 5 minutes") }
                        Button(onClick = { stop() }) { Text("Dismiss") }
                    }
                }
                }
            }
        }
    }
}
