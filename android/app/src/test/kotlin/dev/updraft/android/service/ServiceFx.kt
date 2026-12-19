package dev.updraft.android.service

import dev.updraft.core.policy.AndroidCategory
import dev.updraft.core.policy.DevicePolicy
import dev.updraft.core.policy.DeviceRegistry
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.policy.InstalledApp
import dev.updraft.core.policy.Permissions
import dev.updraft.core.policy.SensitiveRules

/** A small phone for the service tests: three launcher apps, one of them off, a bank (sensitive) and the permission controller (protected). */
object ServiceFx {
    const val OWN = "dev.updraft.android"
    const val LAUNCHER = "com.example.launcher"
    val chat = InstalledApp("com.example.chat", "Chat", AndroidCategory.SOCIAL)
    val mail = InstalledApp("com.example.mail", "Mail")
    val thing = InstalledApp("com.example.thing", "Thing")
    val bank = InstalledApp("com.bigbank.mobile", "Big Bank")
    val perm = InstalledApp("com.google.android.permissioncontroller", "Permission controller")
    val own = InstalledApp(OWN, "Updraft")
    val apps = listOf(chat, mail, thing, bank, perm, own)

    fun world(enabled: List<String> = listOf(chat.pkg, mail.pkg), launchers: Set<String> = setOf(LAUNCHER)): DeviceWorld {
        val reg = DeviceRegistry(apps, SensitiveRules.load(), OWN)
        val pol = DevicePolicy(reg)
        var p = pol.reconcile(Permissions(), 1L)
        for (e in enabled) p = pol.setApp(p, e, true, credentialOk = true)
        return DeviceWorld(reg, p, launchers)
    }

    fun feed(w: DeviceWorld? = world(), launchers: Set<String> = setOf(LAUNCHER)): WorldFeed {
        val f = WorldFeed(OWN, SensitiveRules.load(), { launchers }, consented = { true })
        if (w != null) f.publish(w.registry, w.permissions)
        return f
    }
}
