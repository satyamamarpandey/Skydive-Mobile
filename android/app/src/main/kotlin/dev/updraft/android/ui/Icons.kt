package dev.updraft.android.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Loads an app's launcher icon. Off the main thread; null when there is none. */
fun interface IconLoader {
    fun load(pkg: String): ImageBitmap?
}

val LocalIconLoader = compositionLocalOf<IconLoader?> { null }

/** The icon of an app, drawn for the eye only: the row's text carries the name, so the image has no description of its own. */
@Composable
fun AppIcon(pkg: String, label: String, modifier: Modifier = Modifier) {
    val loader = LocalIconLoader.current
    val bmp by produceState<ImageBitmap?>(null, pkg, loader) { value = loader?.let { withContext(Dispatchers.Default) { it.load(pkg) } } }
    val shown = bmp
    if (shown != null) {
        Image(bitmap = shown, contentDescription = null, modifier = modifier.size(40.dp))
    } else {
        Box(modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondary), contentAlignment = Alignment.Center) {
            Text(label.firstOrNull()?.uppercaseChar()?.toString() ?: "?", color = MaterialTheme.colorScheme.onSecondary)
        }
    }
}
