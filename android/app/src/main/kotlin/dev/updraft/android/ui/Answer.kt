package dev.updraft.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.updraft.android.model.AppController
import dev.updraft.android.model.isolate
import dev.updraft.core.answer.AnswerBlocks
import dev.updraft.core.answer.Block

/** The longest answer drawn, in characters. A longer one is cut (a model can send any amount). */
const val ANSWER_MAX_CHARS: Int = 8000

/**
 * A model's answer as plain-text blocks (the Markdown subset of the PWA, reduced further: no bold, no code face, no link). Each
 * line is one plain `Text`; the block kinds only decide spacing and whether TalkBack treats the line as a heading.
 */
@Composable
fun AnswerView(c: AppController, answer: String, modifier: Modifier = Modifier) {
    val blocks = remember(answer) { AnswerBlocks.parse(answer.take(ANSWER_MAX_CHARS)) }
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (b in blocks) {
                if (b is Block.Heading) {
                    Text(
                        isolate(b.lines.single()),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (line in b.lines) ModelText(line)
                    }
                }
            }
            UButton(c.t("ui.answer.close"), onClick = { c.closeAnswer() }, kind = ButtonKind.TEXT)
        }
    }
}
