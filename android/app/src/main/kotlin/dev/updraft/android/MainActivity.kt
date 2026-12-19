package dev.updraft.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** Empty shell. The onboarding, disclosure and settings screens are phase A6. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(modifier = Modifier.padding(24.dp)) {
                        Text(text = stringResource(R.string.skeleton_title), style = MaterialTheme.typography.headlineMedium)
                        Text(text = stringResource(R.string.skeleton_body), style = MaterialTheme.typography.bodyLarge)
                        Text(text = "dist: ${Flavor.NAME}", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
