package app.organicmaps.crashhandler

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.organicmaps.R
import app.organicmaps.SplashActivity
import app.organicmaps.ui.theme.CoMapsTheme

class CrashHandlerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { CoMapsTheme { CrashHandler() } }
    }

    @Composable
    private fun CrashHandler() {
        Scaffold { innerPadding ->
            Column(
                modifier = Modifier
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    painterResource(R.drawable.warning_icon),
                    null,
                    modifier = Modifier.widthIn(max = 192.dp).fillMaxWidth(0.7f).aspectRatio(1.0f),
                    tint = LocalContentColor.current.copy(alpha = 0.5f),
                )
                Text(
                    text = stringResource(R.string.es_crash_title),
                    style = MaterialTheme.typography.headlineMedium,
                )
                Text(stringResource(R.string.es_crash_local_explainer))
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { CrashReportClipboard.copyReports(this@CrashHandlerActivity) },
                ) {
                    Text(stringResource(R.string.es_copy_crash_report))
                }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = ::restart,
                ) {
                    Text(stringResource(R.string.es_restart_discard_report))
                }
            }
        }
    }

    private fun restart() {
        CrashReportClipboard.findReports(this).forEach { it.delete() }
        val intent = Intent(this, SplashActivity::class.java)
        intent.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        startActivity(intent)
        finish()
    }
}
