package dev.updraft.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.contentType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/*
 * Every control of the app goes through this file (TalkBack, docs/NATIVE-APPS-SPEC.md A6). Each one takes a label that is not
 * optional and writes it as the content description; a switch also writes its state in words, never in colour alone. A source
 * scan (ControlsScanTest) fails when a screen uses a raw Button, Switch, clickable or text field instead of these.
 */

/** A control without a label cannot be used with TalkBack, so it cannot be built. */
internal fun requireLabel(label: String, what: String) {
    require(label.isNotBlank()) { "$what needs a label" }
}

enum class ButtonKind { PRIMARY, TONAL, TEXT }

@Composable
fun UButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, kind: ButtonKind = ButtonKind.PRIMARY) {
    requireLabel(label, "a button")
    val m = modifier.heightIn(min = 48.dp).semantics { contentDescription = label }
    when (kind) {
        ButtonKind.PRIMARY -> Button(onClick = onClick, modifier = m, enabled = enabled) { Text(label) }
        ButtonKind.TONAL -> OutlinedButton(onClick = onClick, modifier = m, enabled = enabled) { Text(label) }
        ButtonKind.TEXT -> TextButton(onClick = onClick, modifier = m, enabled = enabled) { Text(label) }
    }
}

/**
 * A switch with its label and an optional detail line. The state is spoken as [onWord] or [offWord] and shown as that word too.
 * [description] is what TalkBack reads for the whole row; it defaults to the label.
 */
@Composable
fun USwitchRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    onWord: String,
    offWord: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    detail: String? = null,
    description: String = label,
) {
    requireLabel(description, "a switch")
    val stateWord = if (checked) onWord else offWord
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .clearAndSetSemantics {
                contentDescription = description
                stateDescription = stateWord
                role = Role.Switch
            }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(stateWord, style = MaterialTheme.typography.labelMedium)
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** An expander ("the drop-down" of the panel): its own button, separate from the switch beside it. */
@Composable
fun UExpander(label: String, expanded: Boolean, onToggle: () -> Unit, expandedWord: String, collapsedWord: String, modifier: Modifier = Modifier) {
    requireLabel(label, "an expander")
    TextButton(
        onClick = onToggle,
        modifier = modifier.heightIn(min = 48.dp).semantics {
            contentDescription = label
            stateDescription = if (expanded) expandedWord else collapsedWord
        },
    ) { Text(if (expanded) "\u25BE" else "\u25B8") }
}

@Composable
fun UChoice(label: String, selected: Boolean, onSelect: () -> Unit, modifier: Modifier = Modifier, detail: String? = null, enabled: Boolean = true) {
    requireLabel(label, "a choice")
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .clearAndSetSemantics {
                contentDescription = if (detail != null) "$label. $detail" else label
                this.selected = selected
                role = Role.RadioButton
            }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun UTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    secret: Boolean = false,
    error: String? = null,
    hint: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    enabled: Boolean = true,
    /** The autofill hint of a field the system's password manager may fill (ACCOUNTS-SPEC 10.3): an address, never a key. */
    autofill: ContentType? = null,
) {
    requireLabel(label, "a text field")
    val support: (@Composable () -> Unit)? = (error ?: hint)?.let { msg -> { Text(msg) } }
    val m = modifier.fillMaxWidth().semantics {
        contentDescription = label
        if (secret) password()
        if (autofill != null) contentType = autofill
    }
    if (secret) {
        // A key: masked, no suggestions, no reveal button (a Material one would carry an English label of its own).
        val state = rememberTextFieldState(value)
        LaunchedEffect(state) {
            var last = value
            snapshotFlow { state.text.toString() }.collect { now ->
                if (now != last) {
                    last = now
                    onValueChange(now)
                }
            }
        }
        OutlinedSecureTextField(
            state = state, modifier = m, enabled = enabled, label = { Text(label) }, isError = error != null, supportingText = support,
            trailingIcon = null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None),
        )
    } else {
        OutlinedTextField(
            value = value, onValueChange = onValueChange, label = { Text(label) }, modifier = m, enabled = enabled, singleLine = true,
            isError = error != null, supportingText = support,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType, autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None),
        )
    }
}

/**
 * A password field with its show/hide control (ACCOUNTS-SPEC 3.1, 10.3). The system's password manager may fill it (autofill hint [autofill]); this app has
 * no clipboard code of its own, never speaks the value and never puts it in a label. [shown] is the screen's own state: false masks the text.
 */
@Composable
fun UPasswordField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    shown: Boolean,
    onToggleShown: () -> Unit,
    showLabel: String,
    hideLabel: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    hint: String? = null,
    autofill: ContentType = ContentType.Password,
    enabled: Boolean = true,
) {
    requireLabel(label, "a password field")
    val support: (@Composable () -> Unit)? = (error ?: hint)?.let { msg -> { Text(msg) } }
    val state = rememberTextFieldState(value)
    LaunchedEffect(state) {
        var last = value
        snapshotFlow { state.text.toString() }.collect { now ->
            if (now != last) {
                last = now
                onValueChange(now)
            }
        }
    }
    Column(modifier.fillMaxWidth()) {
        OutlinedSecureTextField(
            state = state,
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = label
                if (!shown) password()
                contentType = autofill
            },
            enabled = enabled, label = { Text(label) }, isError = error != null, supportingText = support, trailingIcon = null,
            textObfuscationMode = if (shown) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None),
        )
        UButton(if (shown) hideLabel else showLabel, onClick = onToggleShown, kind = ButtonKind.TEXT)
    }
}

@Composable
fun UHeading(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

@Composable
fun USubheading(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}

/** A status line that TalkBack announces when it changes (`aria-live="polite"` of the panel). Nothing is drawn while it is empty. */
@Composable
fun ULiveLine(text: String, modifier: Modifier = Modifier) {
    if (text.isEmpty()) return
    Text(text, modifier = modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
}

/** Body text that comes from the app's own catalogs. */
@Composable
fun UBody(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, style = MaterialTheme.typography.bodyMedium)
}
