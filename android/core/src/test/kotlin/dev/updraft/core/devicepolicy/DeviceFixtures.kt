package dev.updraft.core.devicepolicy

import dev.updraft.core.policy.AndroidCategory
import dev.updraft.core.policy.DevicePolicy
import dev.updraft.core.policy.DeviceRegistry
import dev.updraft.core.policy.InstalledApp
import dev.updraft.core.policy.Permissions
import dev.updraft.core.policy.SensitiveRules

object DeviceFixtures {
    const val OWN = "dev.updraft.android"
    val rules: SensitiveRules by lazy { SensitiveRules.load() }

    val music = InstalledApp("com.example.music", "Music", AndroidCategory.AUDIO)
    val video = InstalledApp("com.example.video", "Video", AndroidCategory.VIDEO)
    val photos = InstalledApp("com.example.photos", "Photos", AndroidCategory.IMAGE)
    val maps = InstalledApp("com.example.maps", "Maps", AndroidCategory.MAPS)
    val news = InstalledApp("com.example.news", "News", AndroidCategory.NEWS)
    val clock = InstalledApp("com.google.android.deskclock", "Clock")
    val calculator = InstalledApp("com.google.android.calculator", "Calculator")
    val chat = InstalledApp("com.example.chat", "Chat", AndroidCategory.SOCIAL)
    val notes = InstalledApp("com.example.notes", "Notes", AndroidCategory.PRODUCTIVITY)
    val game = InstalledApp("com.example.game", "Game", AndroidCategory.GAME)
    val other = InstalledApp("com.example.thing", "Thing")
    val bank = InstalledApp("com.bigbank.mobile", "Big Bank")
    val settings = InstalledApp("com.android.settings", "Settings")
    val auth = InstalledApp("com.azure.authenticator", "Authenticator")
    val permissionController = InstalledApp("com.google.android.permissioncontroller", "Permission controller")
    val installer = InstalledApp("com.android.packageinstaller", "Package installer")
    val vpn = InstalledApp("com.android.vpndialogs", "VPN dialogs")
    val updraft = InstalledApp(OWN, "Updraft")

    val all = listOf(music, video, photos, maps, news, clock, calculator, chat, notes, game, other, bank, settings, auth, permissionController, installer, vpn, updraft)

    fun registry(apps: List<InstalledApp> = all, userSensitive: Set<String> = emptySet()) = DeviceRegistry(apps, rules, OWN, userSensitive)

    fun policy(apps: List<InstalledApp> = all, userSensitive: Set<String> = emptySet()) = DevicePolicy(registry(apps, userSensitive))

    /** The state after the first scan: every listed app off. */
    fun scanned(p: DevicePolicy = policy(), now: Long = 1_000L): Permissions = p.reconcile(Permissions(), now)
}
