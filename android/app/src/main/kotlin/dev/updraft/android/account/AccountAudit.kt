package dev.updraft.android.account

import dev.updraft.core.account.AccountEvents
import dev.updraft.core.audit.AuditEntry

/**
 * What the activity log gets of an account event (docs/ACCOUNTS-SPEC.md 4.2): the event's name and one fixed phrase from the catalogue. Never an address, an
 * id, a method, a token or anything the person typed: the entry has no field to put one in.
 */
object AccountAudit {
    fun phraseKey(event: String): String = when (event) {
        AccountEvents.SIGN_IN -> "n.account.audit.signin"
        AccountEvents.SIGN_OUT -> "n.account.audit.signout"
        AccountEvents.DELETED -> "n.account.audit.deleted"
        else -> "n.account.audit.link"
    }

    fun entry(nowMs: Long, event: String, phrase: (String) -> String): AuditEntry =
        AuditEntry(nowMs, kind = "account", outcome = event, desc = phrase(phraseKey(event)))
}
