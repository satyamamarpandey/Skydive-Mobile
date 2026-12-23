package dev.updraft.android.ui

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.updraft.android.model.AcctMsg
import dev.updraft.android.model.AcctNext
import dev.updraft.android.model.AcctScreen
import dev.updraft.android.model.AccountController
import dev.updraft.android.model.AppController
import dev.updraft.core.account.AccountStatus
import dev.updraft.core.account.GoogleIntent

/*
 * The account screens (docs/ACCOUNTS-SPEC.md 3, 10.3, 7). Every control goes through Controls.kt; nothing here is reachable from an intent, a link, a tile, a
 * notification or a voice command (section 5 rule 4): they open from a touch on Settings or on the wall, and nowhere else.
 *
 * While one of them is composed the AuthLatch is held (the controller takes it in `enter`, after the whole agent went through the Stop path, and gives it
 * back in `leave`), the window is FLAG_SECURE and filters touches that another window covers, so no picture of it reaches a model, a recording or the recents
 * list (AC12). Typed passwords stay in the composition and are never logged, spoken, kept in a label or sent anywhere but to the sign-in service.
 */

/** FLAG_SECURE and "filter touches when obscured" for as long as an account screen is composed. */
@Composable
fun AccountSecureWindow() {
    val activity = LocalActivity.current
    DisposableEffect(activity) {
        val decor = activity?.window?.decorView
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val before = decor?.filterTouchesWhenObscured ?: false
        decor?.filterTouchesWhenObscured = true
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            decor?.filterTouchesWhenObscured = before
        }
    }
}

/** The Account screen of Settings (Dest.Account). Absent in a build with no configuration: nothing leads here. */
@Composable
fun AccountScreen(c: AppController) {
    val a = c.account ?: return
    AccountFlow(c, a, onboarding = false, onDone = { c.back() })
}

/** The last step of onboarding (7): *Continue with Google*, *Use email*, *Continue without an account*, of equal weight. */
@Composable
fun AccountOnboardingScreen(c: AppController) {
    val a = c.account ?: return
    AccountFlow(c, a, onboarding = true, onDone = { c.onboardingNext() })
}

@Composable
private fun AccountFlow(c: AppController, a: AccountController, onboarding: Boolean, onDone: () -> Unit) {
    AccountSecureWindow()
    DisposableEffect(a) {
        a.enter(if (onboarding) AcctScreen.CHOICE else null)
        onDispose { a.leave() }
    }
    val st = a.state
    // Signed in during onboarding: on to the next step.
    LaunchedEffect(st.status, onboarding) { if (onboarding && st.status == AccountStatus.SIGNED_IN) onDone() }
    ScreenFrame(c, c.t("account.title"), leading = if (onboarding) null else ({ BackButton(c) })) {
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp)) { UBody(c.t("account.about")) } }
        when (a.screen) {
            AcctScreen.CHOICE -> ChoiceScreen(c, a, onDone)
            AcctScreen.SIGN_IN -> SignInScreen(c, a)
            AcctScreen.SIGN_UP -> SignUpScreen(c, a)
            AcctScreen.RESET -> ResetScreen(c, a)
            AcctScreen.PENDING -> PendingScreen(c, a)
            AcctScreen.ACCOUNT -> AccountHome(c, a)
            AcctScreen.REAUTH -> ReauthScreen(c, a)
            AcctScreen.DELETE -> DeleteScreen(c, a)
            AcctScreen.CHANGE_PASSWORD -> NewPasswordScreen(c, a, change = true)
            AcctScreen.ADD_PASSWORD -> NewPasswordScreen(c, a, change = false)
        }
        // Onboarding with an optional sign-in: an address that is not verified yet does not hold the person at this step (it counts as signed in only once verified, 3.1).
        if (onboarding && !a.requireSignIn && a.screen == AcctScreen.PENDING) UButton(c.t("n.continue"), onClick = onDone, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
        MessageLines(c, a)
        if (a.busy) ULiveLine(c.t("account.working"))
    }
}

private fun AppController.msg(m: AcctMsg): String = t(m.key, *m.params.map { it.key to it.value }.toTypedArray())

@Composable
private fun MessageLines(c: AppController, a: AccountController) {
    a.message?.let { ULiveLine(c.msg(it)) }
    a.info?.let { ULiveLine(c.msg(it)) }
}

@Composable
private fun GoogleButton(c: AppController, a: AccountController, kind: GoogleIntent = GoogleIntent.SIGN_IN) {
    // The one real touch that opens the Google sheet (a touch another window covers never reaches this activity). Not offered where there is no sheet.
    if (a.googleOffered) UButton(c.t("account.continueGoogle"), onClick = { a.google(kind) }, modifier = Modifier.fillMaxWidth(), enabled = !a.busy)
}

@Composable
private fun ChoiceScreen(c: AppController, a: AccountController, onDone: () -> Unit) {
    GoogleButton(c, a)
    UButton(c.t("account.useEmail"), onClick = { a.show(AcctScreen.SIGN_IN) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL, enabled = !a.busy)
    if (!a.requireSignIn) UButton(c.t("account.skip"), onClick = { a.skip(); onDone() }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
    UBody(c.t("account.phishing"))
}

@Composable
private fun SignInScreen(c: AppController, a: AccountController) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    USubheading(c.t("account.signIn"))
    UTextField(c.t("account.email"), email, { email = it }, keyboardType = KeyboardType.Email, autofill = ContentType.EmailAddress, enabled = !a.busy)
    UPasswordField(c.t("account.password"), password, { password = it }, shown, { shown = !shown }, c.t("account.show"), c.t("account.hide"), autofill = ContentType.Password, enabled = !a.busy)
    UButton(c.t("account.signIn"), onClick = { a.signIn(email, password) }, modifier = Modifier.fillMaxWidth(), enabled = !a.busy && email.isNotBlank() && password.isNotEmpty())
    UButton(c.t("account.forgot"), onClick = { a.show(AcctScreen.RESET) }, kind = ButtonKind.TEXT, enabled = !a.busy)
    UButton(c.t("account.signUp"), onClick = { a.show(AcctScreen.SIGN_UP) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL, enabled = !a.busy)
    GoogleButton(c, a)
    UBody(c.t("account.phishing"))
}

@Composable
private fun SignUpScreen(c: AppController, a: AccountController) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(a) { a.loadPolicy() }
    USubheading(c.t("account.signUp"))
    UTextField(c.t("account.email"), email, { email = it }, keyboardType = KeyboardType.Email, autofill = ContentType.EmailAddress, enabled = !a.busy)
    UPasswordField(
        c.t("account.password"), password, { password = it }, shown, { shown = !shown }, c.t("account.show"), c.t("account.hide"),
        hint = c.t("account.minLength", "count" to a.state.passwordMin) + " " + c.t("account.advice"), autofill = ContentType.NewPassword, enabled = !a.busy,
    )
    UButton(c.t("account.signUp"), onClick = { a.signUp(email, password) }, modifier = Modifier.fillMaxWidth(), enabled = !a.busy && email.isNotBlank() && password.isNotEmpty())
    UButton(c.t("account.signIn"), onClick = { a.show(AcctScreen.SIGN_IN) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL, enabled = !a.busy)
    UBody(c.t("account.phishing"))
}

@Composable
private fun ResetScreen(c: AppController, a: AccountController) {
    var email by remember { mutableStateOf("") }
    USubheading(c.t("account.reset.title"))
    UBody(c.t("account.reset.hint"))
    UTextField(c.t("account.email"), email, { email = it }, keyboardType = KeyboardType.Email, autofill = ContentType.EmailAddress, enabled = !a.busy)
    UButton(c.t("account.reset.send"), onClick = { a.sendReset(email) }, modifier = Modifier.fillMaxWidth(), enabled = !a.busy && email.isNotBlank())
    UButton(c.t("account.signIn"), onClick = { a.show(AcctScreen.SIGN_IN) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
}

@Composable
private fun PendingScreen(c: AppController, a: AccountController) {
    USubheading(c.t("account.pending.title"))
    UBody(c.t("account.pending.body", "email" to a.state.email))
    UButton(c.t("account.pending.verified"), onClick = { a.iHaveVerified() }, modifier = Modifier.fillMaxWidth(), enabled = !a.busy)
    UButton(c.t("account.pending.resend"), onClick = { a.resend() }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL, enabled = !a.busy)
    UButton(c.t("account.pending.another"), onClick = { a.useAnotherAddress() }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL, enabled = !a.busy)
    UButton(c.t("account.signOut"), onClick = { a.signOut() }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TEXT)
}

private fun methodKey(id: String): String = when (id) {
    "password" -> "account.method.password"
    "google.com" -> "account.method.google"
    "apple.com" -> "account.method.apple"
    else -> "n.account.method.other" // the service's own word for a method is never drawn
}

@Composable
private fun AccountHome(c: AppController, a: AccountController) {
    val st = a.state
    USubheading(c.t("account.signedInAs", "email" to st.email))
    if (!st.emailVerified) UBody(c.t("account.notVerified"))
    st.existing?.let { notice ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                USubheading(c.t("account.notice.title"))
                UBody(c.t("account.notice.body", "date" to (notice.createdAt?.let { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it)) } ?: "")))
                UBody(c.t("account.notice.methods"))
                for (p in st.providers) {
                    val label = c.t(methodKey(p))
                    UBody(if (p in notice.used) label else c.t("account.method.notSet", "method" to label))
                }
                if (st.providers.any { it !in notice.used }) UBody(c.t("account.notice.unknown"))
                UButton(c.t("account.notice.mine"), onClick = { a.itIsMine() }, modifier = Modifier.fillMaxWidth(), enabled = !a.busy)
                UButton(c.t("account.notice.reset"), onClick = { a.sendResetToOwnAddress() }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL, enabled = !a.busy)
                UButton(c.t("account.notice.fresh"), onClick = { a.requireFresh(AcctNext.FRESH_START) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL, enabled = !a.busy)
                UBody(c.t("account.notice.freshHint"))
            }
        }
    }
    USubheading(c.t("account.methods"))
    for (p in st.providers) {
        UBody(c.t(methodKey(p)))
        UButton(c.t("account.remove"), onClick = { a.remove(p) }, kind = ButtonKind.TEXT, enabled = !a.busy && st.providers.size > 1 && (p == "password" || p == "google.com"))
    }
    if (st.hasPassword) {
        UButton(c.t("account.changePassword"), onClick = { a.requireFresh(AcctNext.CHANGE_PASSWORD) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL, enabled = !a.busy)
    } else {
        UBody(c.t("account.noPasswordNote"))
        if (st.emailVerified) UButton(c.t("account.addPassword"), onClick = { a.requireFresh(AcctNext.ADD_PASSWORD) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL, enabled = !a.busy)
    }
    if ("google.com" !in st.providers && a.googleOffered) {
        UButton(c.t("account.addGoogle"), onClick = { a.requireFresh(AcctNext.ADD_GOOGLE) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL, enabled = !a.busy)
    }
    UButton(c.t("account.signOut"), onClick = { a.signOut() }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
    UButton(c.t("account.delete.title"), onClick = { a.requireFresh(AcctNext.DELETE) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TEXT, enabled = !a.busy)
}

@Composable
private fun ReauthScreen(c: AppController, a: AccountController) {
    var password by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    val st = a.state
    USubheading(c.t("account.reauth.title"))
    UBody(c.t("account.reauth.body"))
    if (st.hasPassword) {
        UPasswordField(c.t("account.password"), password, { password = it }, shown, { shown = !shown }, c.t("account.show"), c.t("account.hide"), autofill = ContentType.Password, enabled = !a.busy)
        UButton(c.t("n.account.confirm"), onClick = { a.reauthPassword(password) }, modifier = Modifier.fillMaxWidth(), enabled = !a.busy && password.isNotEmpty())
    }
    if ("google.com" in st.providers) GoogleButton(c, a, GoogleIntent.REAUTH)
    UButton(c.t("n.back"), onClick = { a.show(if (st.status == AccountStatus.SIGNED_IN) AcctScreen.ACCOUNT else AcctScreen.PENDING) }, kind = ButtonKind.TEXT)
}

@Composable
private fun DeleteScreen(c: AppController, a: AccountController) {
    USubheading(c.t("account.delete.title"))
    UBody(c.t("account.delete.body"))
    UButton(c.t("account.delete.confirm"), onClick = { a.confirmDelete() }, modifier = Modifier.fillMaxWidth(), enabled = !a.busy)
    UButton(c.t("n.back"), onClick = { a.show(AcctScreen.ACCOUNT) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
}

@Composable
private fun NewPasswordScreen(c: AppController, a: AccountController, change: Boolean) {
    var password by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(a) { a.loadPolicy() }
    USubheading(c.t(if (change) "account.changePassword" else "account.addPassword"))
    UPasswordField(
        c.t("n.account.newPassword"), password, { password = it }, shown, { shown = !shown }, c.t("account.show"), c.t("account.hide"),
        hint = c.t("account.minLength", "count" to a.state.passwordMin) + " " + c.t("account.advice"), autofill = ContentType.NewPassword, enabled = !a.busy,
    )
    UButton(c.t("n.account.confirm"), onClick = { if (change) a.changePassword(password) else a.addPassword(password) }, modifier = Modifier.fillMaxWidth(), enabled = !a.busy && password.isNotEmpty())
    UButton(c.t("n.back"), onClick = { a.show(AcctScreen.ACCOUNT) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
}

/**
 * The wall of 7.1: one card in place of the task input when `requireSignIn` is set and nothing verified is signed in. It has no control that starts listening
 * or a run (no `StartPermit` is made here); its two buttons open the account screens. Stop, settings, the activity log and the data stay available around it.
 */
@Composable
fun AccountWall(c: AppController) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            USubheading(c.t("account.wall.title"))
            UBody(c.t("account.wall.body"))
            UBody(c.t("account.wall.note"))
            UButton(c.t("account.signIn"), onClick = { c.navigate(dev.updraft.android.model.Dest.Account) }, modifier = Modifier.fillMaxWidth())
        }
    }
}
