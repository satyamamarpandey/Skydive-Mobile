package dev.updraft.android.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import dev.updraft.android.FakeStatus
import dev.updraft.android.FakeVoicePort
import dev.updraft.android.FakeWorkflowFiles
import dev.updraft.android.MemoryTextStore
import dev.updraft.android.Rig
import dev.updraft.android.model.Dest
import dev.updraft.android.overlay.ConfirmPillView
import dev.updraft.core.audit.AuditEntry
import dev.updraft.core.confirm.ConfirmView
import dev.updraft.core.i18n.I18n
import dev.updraft.core.policy.AndroidCategory
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.InstalledApp
import dev.updraft.core.workflow.MemoryWorkflowFiles
import dev.updraft.core.workflow.WorkflowLibrary
import dev.updraft.core.i18n.NativeStrings
import androidx.compose.ui.semantics.SemanticsActions
import dev.updraft.core.workflow.WorkflowStep
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Store screenshots: the real Compose screens of the app, drawn with Robolectric's native graphics and seeded with invented apps and
 * workflows. Writes PNGs only when the environment variable UPDRAFT_STORE_SHOTS names an output folder, so a normal test run writes nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class StoreScreenshotsTest {
    private val out: File? = System.getenv("UPDRAFT_STORE_SHOTS")?.takeIf { it.isNotBlank() }?.let { File(it) }

    private val notes = InstalledApp("com.example.pocketnotes", "Pocket Notes", AndroidCategory.PRODUCTIVITY)
    private val maps = InstalledApp("com.example.trailmaps", "Trail Maps", AndroidCategory.MAPS)
    private val music = InstalledApp("com.example.tunebox", "Tunebox", AndroidCategory.AUDIO)
    private val chat = InstalledApp("com.example.chatterly", "Chatterly", AndroidCategory.SOCIAL)
    private val calendar = InstalledApp("com.example.plancalendar", "Plan Calendar", AndroidCategory.PRODUCTIVITY)
    private val photos = InstalledApp("com.example.photoroll", "Photo Roll", AndroidCategory.IMAGE)
    private val news = InstalledApp("com.example.dailyread", "Daily Read", AndroidCategory.NEWS)
    private val puzzle = InstalledApp("com.example.puzzlepark", "Puzzle Park", AndroidCategory.GAME)
    private val clock = InstalledApp("com.example.wakeclock", "Wake Clock")
    private val bank = InstalledApp("com.bigbank.mobile", "Northside Bank")
    private val apps = listOf(notes, maps, music, chat, calendar, photos, news, puzzle, clock, bank)

    private var n = 0
    private val lib = WorkflowLibrary(MemoryWorkflowFiles(), { "id-${++n}" }, { 1_700_000_000_000L })

    private fun rig(): Rig {
        val r = Rig(
            apps = apps, scope = TestScope(UnconfinedTestDispatcher()),
            settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true,"theme":"dark","disclosureVersion":1}"""),
            status = FakeStatus(accessibility = true, mic = true), voice = FakeVoicePort(), modelPlannedDrive = false, now = System.currentTimeMillis(),
            workflows = lib, workflowFiles = FakeWorkflowFiles(),
        )
        r.controller.scan(silent = true)
        for (a in listOf(notes, maps, music, calendar, chat, clock)) r.controller.toggleApp(a.pkg, true)
        for (a in listOf(notes, maps, music, calendar, chat, clock)) r.controller.toggleCap(a.pkg, Cap.READ, true)
        for (a in listOf(notes, music, calendar, chat, clock)) r.controller.toggleCap(a.pkg, Cap.ACT, true)
        r.controller.toggleCap(chat.pkg, Cap.SEND, true)
        r.controller.announce("") // a fresh start of the app shows no status line from the set-up above
        return r
    }

    private fun seedWorkflows() {
        lib.add("Good morning", emptyList(), listOf(WorkflowStep("home", "launch Wake Clock"), WorkflowStep("home", "launch Plan Calendar"), WorkflowStep("home", "launch Tunebox")))
        lib.add("Leave for the trail", emptyList(), listOf(WorkflowStep("home", "launch Trail Maps"), WorkflowStep("home", "launch Tunebox")))
    }

    /** Lines in the words the app itself writes to the log (`auditDescribe`, `apps.log.*`, the workflow runner), with invented app names. */
    private fun seedActivity(r: Rig) {
        val t = r.now
        r.audit.clear()
        val rows = listOf(
            AuditEntry(t - 40_000L, app = notes.pkg, verb = "open", desc = "Open Pocket Notes"),
            AuditEntry(t - 90_000L, app = news.pkg, verb = "scroll", desc = "Scroll"),
            AuditEntry(t - 150_000L, app = music.pkg, verb = "tap", desc = "Tap button \"Play\""),
            AuditEntry(t - 400_000L, kind = "perm", app = maps.pkg, outcome = "granted", desc = "Trail Maps turned on"),
            AuditEntry(t - 800_000L, app = bank.pkg, verb = "open", outcome = "refused", code = "perm:app", desc = "Open Northside Bank"),
            AuditEntry(t - 3_600_000L, kind = "run", code = "workflow:start", desc = "Workflow started (voice)"),
            AuditEntry(t - 5_400_000L, app = calendar.pkg, verb = "tap", desc = "Tap button \"Add event\""),
            AuditEntry(t - 5_460_000L, kind = "perm", app = photos.pkg, outcome = "revoked", desc = "Photo Roll turned off"),
        )
        for (e in rows.reversed()) r.audit.record(e)
    }

    private fun scrollBy(h: ComposeHarness, px: Float) {
        val n = h.nodes().first { it.config.contains(SemanticsActions.ScrollBy) }
        check(n.config[SemanticsActions.ScrollBy].action!!.invoke(0f, px))
        h.idle()
    }

    private fun shot(name: String, dir: String, r: Rig, dest: Dest?, w: Int, h: Int, prep: (ComposeHarness) -> Unit = {}, after: (Bitmap, ComposeHarness) -> Unit = { _, _ -> }) {
        assumeTrue(out != null)
        dest?.let { r.controller.navigate(it) }
        val harness = ComposeHarness { UpdraftApp(r.controller) }
        harness.activity.actionBar?.hide()
        harness.idle()
        val root = harness.activity.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        // The system bars of a phone, as insets: the app draws edge to edge and keeps its content clear of them.
        val bars = android.view.WindowInsets.Builder()
            .setInsets(android.view.WindowInsets.Type.statusBars(), android.graphics.Insets.of(0, w / 15, 0, 0))
            .setInsets(android.view.WindowInsets.Type.navigationBars(), android.graphics.Insets.of(0, 0, 0, w / 22))
            .build()
        root.dispatchApplyWindowInsets(bars)
        harness.idle()
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        harness.idle()
        prep(harness)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(0x10, 0x14, 0x18))
        harness.activity.window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.rgb(0x10, 0x14, 0x18)))
        root.draw(c)
        after(bmp, harness)
        File(out, dir).mkdirs()
        File(out, "$dir/$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun phone(name: String, r: Rig, dest: Dest?, prep: (ComposeHarness) -> Unit = {}, after: (Bitmap, ComposeHarness) -> Unit = { _, _ -> }) = shot(name, "phone", r, dest, 1080, 2400, prep, after)

    private fun chatLabel(suffix: String) = "\u2068Chatterly\u2069$suffix"

    /** The real confirmation pill view (the overlay of 6.4), laid over a real screen of the app at the bottom, where the overlay window sits. */
    private fun pill(bmp: Bitmap, h: ComposeHarness) {
        val v = ConfirmPillView(h.activity, NativeStrings.create().also { it.setLocale("en") }) { null }
        v.bind(ConfirmView(
            id = 1, what = "Send a message in Chatterly", typedText = null, preview = "To: Trail group. Message: Running ten minutes late, start without me.", draft = null,
            reason = "this sends a message to another person", modelWritten = false, voiceNumber = 47, touchOnly = false, timeoutMs = 30_000, armDelayMs = 700,
        ))
        v.armed(1)
        val w = bmp.width
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(bmp.height, View.MeasureSpec.AT_MOST))
        v.layout(0, 0, w, v.measuredHeight)
        val c = Canvas(bmp)
        c.translate(0f, (bmp.height - v.measuredHeight - 48).toFloat())
        v.draw(c)
    }

    @Test @Config(qualifiers = "w360dp-h800dp-xxhdpi") fun home() = phone("01-home", rig().also { seedActivity(it); it.controller.editAsk("open Trail Maps and scroll down") }, null)
    @Test @Config(qualifiers = "w360dp-h800dp-xxhdpi") fun apps() = phone("02-apps", rig(), Dest.Apps(), prep = { scrollBy(it, 1075f) })
    @Test @Config(qualifiers = "w360dp-h800dp-xxhdpi") fun appExpanded() = phone("03-app-permissions", rig(), Dest.Apps(), prep = { it.click(chatLabel(" permissions")); scrollBy(it, 2545f) })
    @Test @Config(qualifiers = "w360dp-h800dp-xxhdpi") fun workflows() = phone("04-workflows", rig().also { seedWorkflows(); it.controller.workflows.refresh() }, Dest.Workflows)
    @Test @Config(qualifiers = "w360dp-h800dp-xxhdpi") fun confirmation() = phone("05-confirmation", rig(), Dest.Apps(), prep = { scrollBy(it, 1885f) }, after = ::pill)
    @Test @Config(qualifiers = "w360dp-h800dp-xxhdpi") fun activity() = phone("06-activity", rig().also { seedActivity(it) }, Dest.Activity)
    @Test @Config(qualifiers = "w360dp-h800dp-xxhdpi") fun languages() = phone("07-languages", rig(), Dest.Language)
    @Test @Config(qualifiers = "w360dp-h800dp-xxhdpi") fun safety() = phone("08-safety", rig(), Dest.Settings, prep = { scrollBy(it, 760f) })

    private fun tablet(dir: String, w: Int, h: Int) {
        shot("01-apps", dir, rig(), Dest.Apps(), w, h)
        shot("02-activity", dir, rig().also { seedActivity(it) }, Dest.Activity, w, h)
        shot("03-workflows", dir, rig().also { seedWorkflows(); it.controller.workflows.refresh() }, Dest.Workflows, w, h)
        shot("04-settings", dir, rig(), Dest.Settings, w, h)
    }
    @Test @Config(qualifiers = "w600dp-h960dp-xhdpi") fun sevenInch() = tablet("seven", 1200, 1920)
    @Test @Config(qualifiers = "w800dp-h1280dp-xhdpi") fun tenInch() = tablet("ten", 1600, 2560)
}
