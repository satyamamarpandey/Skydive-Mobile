import Foundation
import GuideCore

/// The mutators and summaries of js/permissions.js for the practice apps. Every function is pure: it returns a new `Permissions`
/// with `rev + 1`, or the same value when nothing changes. They are called from the settings screens only (D6): no run, intent, share,
/// notification, workflow or model output reaches them. Time is a parameter so a test can pin it.
public struct PracticePolicy: Sendable {
    public let registry: PracticeRegistry
    public init(registry: PracticeRegistry = .shared) { self.registry = registry }

    private var ids: [String] { registry.ids }
    private static let maxReal = 60

    public func defaultPermissions() -> Permissions { Permissions() }

    /// Test helper: everything on.
    public func allowAll() -> Permissions {
        var p = Permissions()
        for id in ids {
            var caps = OrderedMap<Bool>()
            for c in registry.appCaps[id] ?? [] { caps[c.rawValue] = true }
            p.apps[id] = AppGrant(enabled: true, caps: caps)
        }
        return p
    }

    public func normalize(_ raw: JSONValue?) -> Permissions { Permissions.normalized(raw, registry: registry) }
    private func clone(_ p: Permissions) -> Permissions { normalize(p.json) }
    public func enabledIds(_ p: Permissions) -> [String] { p.enabledIds(ids) }

    // MARK: mutators

    /// After a scan of the installed apps: new ones appear off (and marked new after the first scan), vanished ones go.
    public func reconcile(_ p: Permissions, scannedIds: [String], nowMs: Double) -> Permissions {
        let first = (p.scannedAt ?? "").isEmpty
        var q = clone(p)
        let seen = ids.filter { scannedIds.contains($0) }
        for id in seen where q.apps[id] == nil {
            var caps = OrderedMap<Bool>()
            for c in registry.appCaps[id] ?? [] { caps[c.rawValue] = false }
            q.apps[id] = AppGrant(enabled: false, caps: caps, isNew: !first)
        }
        for id in q.apps.keys where !seen.contains(id) { q.apps[id] = nil }
        q.scannedAt = isoString(nowMs)
        q.rev = p.rev + 1
        return q
    }

    /// Switching an app on turns on what `DEFAULT_ON` lists; switching it off clears every capability.
    public func setApp(_ p: Permissions, _ id: String, _ enabled: Bool) -> Permissions {
        guard let offered = registry.appCaps[id] else { return p }
        var q = clone(p)
        var caps = OrderedMap<Bool>()
        for c in offered { caps[c.rawValue] = false }
        if enabled { for c in registry.defaultOn[id] ?? [] { caps[c.rawValue] = true } }
        q.apps[id] = AppGrant(enabled: enabled, caps: caps)
        q.rev = p.rev + 1
        return q
    }

    public func setCap(_ p: Permissions, _ id: String, _ cap: Cap, _ on: Bool) -> Permissions {
        guard p.appEnabled(id), registry.offers(id, cap) else { return p }
        var q = clone(p)
        q.apps[id]?.caps[cap.rawValue] = on
        q.apps[id]?.isNew = false
        q.rev = p.rev + 1
        return q
    }

    public func applyRecommended(_ p: Permissions, nowMs: Double) -> Permissions {
        var q = p
        if !ids.allSatisfy({ q.apps[$0] != nil }) { q = reconcile(q, scannedIds: ids, nowMs: nowMs) }
        for id in ids { q = setApp(q, id, true) }
        return q
    }

    public func addRealApp(_ p: Permissions, name: String?, catalogId: String?, nowMs: Double) -> Permissions {
        let clean = cleanAppName(name)
        if clean.isEmpty { return p }
        if p.real.count >= Self.maxReal { return p }
        let cat = (catalogId ?? "").isEmpty ? nil : registry.realCatalog.first(where: { $0.id == catalogId })
        if let cat, p.real.contains(cat.id) { return p }
        // The PWA looks the key up on a plain object, where "constructor" always exists.
        func taken(_ k: String) -> Bool { p.real.contains(k) || k == "constructor" }
        var key = PracticeRegistry.slug(clean)
        if let cat { key = cat.id } else if taken(key) {
            var i = 2
            let stem = String(key.prefix(36))
            while taken("\(stem)-\(i)") { i += 1 }
            key = "\(stem)-\(i)"
        }
        var q = clone(p)
        q.real[key] = RealApp(name: clean, catalogId: cat?.id, enabled: true, speak: !(cat?.sensitive == true), addedAt: nowMs)
        q.rev = p.rev + 1
        return q
    }

    public func removeRealApp(_ p: Permissions, _ key: String) -> Permissions {
        guard p.real.contains(key) else { return p }
        var q = clone(p)
        q.real[key] = nil
        q.rev = p.rev + 1
        return q
    }

    public func setRealApp(_ p: Permissions, _ key: String, _ enabled: Bool) -> Permissions {
        guard p.real.contains(key) else { return p }
        var q = clone(p)
        guard var r = q.real[key] else { return p }
        let cat = registry.realCatalog.first(where: { $0.id == r.catalogId })
        r.enabled = enabled
        r.speak = enabled && !(cat?.sensitive == true)
        q.real[key] = r
        q.rev = p.rev + 1
        return q
    }

    public func setRealCap(_ p: Permissions, _ key: String, _ cap: String, _ on: Bool) -> Permissions {
        guard p.real[key]?.enabled == true, cap == "speak" else { return p }
        var q = clone(p)
        q.real[key]?.speak = on
        q.rev = p.rev + 1
        return q
    }

    public func setDevice(_ p: Permissions, _ which: String, _ on: Bool) -> Permissions {
        var q = clone(p)
        switch which {
        case "microphone": q.device.microphone = on
        case "camera": q.device.camera = on
        case "liveCamera": q.device.liveCamera = on
        case "screenCapture": q.device.screenCapture = on
        default: return p
        }
        q.rev = p.rev + 1
        return q
    }

    public func setAllowUnlisted(_ p: Permissions, _ on: Bool) -> Permissions {
        var q = clone(p)
        q.allowUnlisted = on
        q.rev = p.rev + 1
        return q
    }

    /// "Revoke all": every app, every capability and every device switch off. Nothing is deleted from the list.
    public func revokeAll(_ p: Permissions) -> Permissions {
        var q = clone(p)
        for id in q.apps.keys {
            guard var g = q.apps[id] else { continue }
            g.enabled = false
            for c in g.caps.keys { g.caps[c] = false }
            g.isNew = false
            q.apps[id] = g
        }
        for k in q.real.keys { q.real[k]?.enabled = false; q.real[k]?.speak = false }
        q.device = DeviceSwitches(microphone: false, camera: false, liveCamera: false, screenCapture: false)
        q.allowUnlisted = false
        q.rev = p.rev + 1
        return q
    }

    // MARK: what the model sees

    /// The "access" block of the turn message (advisory; the gate is the control).
    public func accessSummary(_ p: Permissions) -> String {
        var on: [String] = [], off: [String] = []
        for id in ids {
            if p.appEnabled(id) {
                let caps = (registry.appCaps[id] ?? []).filter { p.can(registry, id, $0) }.map { JS.lowercase(Caps.label($0)) }
                on.append("\(registry.appName(id)) (\(caps.isEmpty ? "no actions" : caps.joined(separator: ", ")))")
            } else { off.append(registry.appName(id)) }
        }
        var lines: [String] = []
        lines.append(on.isEmpty ? "Apps you may use: none." : "Apps you may use: \(on.joined(separator: ", ")).")
        if !off.isEmpty { lines.append("Not permitted, do not open or use: \(off.joined(separator: ", ")).") }
        lines.append("If the task needs an app or an action that is not permitted, do not look for another way. Write say \"This needs <permission> for <App>.\" and then done \"blocked\".")
        return lines.joined(separator: "\n")
    }

    /// The model view of a raw screen (`viewScreen`). Pure. Element ids are not renumbered. An app that is off is blocked and shows no
    /// element; without `read` every `sens` row loses its name and value; the launcher shows only apps that are on.
    public func viewScreen(_ raw: JSONValue?, _ p: Permissions) -> JSONValue? {
        guard let raw, case .object(let members) = raw else { return raw }
        if raw["kind"]?.stringValue == "photo" { return raw }
        let front: String = { if let s = raw["appId"]?.stringValue, !s.isEmpty { return s }; return homeApp }()
        let els: [JSONValue] = raw["elements"]?.arrayValue ?? []
        func with(_ extra: [(String, JSONValue)]) -> JSONValue {
            var m = members
            for (k, v) in extra { if let i = m.firstIndex(where: { $0.key == k }) { m[i].value = v } else { m.append(JSONMember(key: k, value: v)) } }
            return .object(m)
        }
        func truthy(_ v: JSONValue?) -> Bool {
            switch v {
            case .string(let s)?: return !s.isEmpty
            case .bool(let b)?: return b
            case .number(let n)?: return n != 0 && !n.isNaN
            case .array?, .object?: return true
            default: return false
            }
        }
        if front != homeApp && !p.appEnabled(front) {
            return with([("app", .string(registry.appName(front))), ("blocked", .bool(true)), ("elements", .array([]))])
        }
        if front == homeApp {
            return with([("elements", .array(els.filter { e in !truthy(e["opens"]) || p.appEnabled(jsStringOf(e["opens"]) ?? "") }))])
        }
        if p.can(registry, front, .read) { return with([("elements", .array(els))]) }
        let hidden: [JSONValue] = els.map { e in
            guard case .object(let em) = e, truthy(e["sens"]) else { return e }
            var out = em.filter { $0.key != "value" }
            if let i = out.firstIndex(where: { $0.key == "name" }) { out[i].value = .string("[hidden]") } else { out.append(JSONMember(key: "name", value: .string("[hidden]"))) }
            out.append(JSONMember(key: "hidden", value: .bool(true)))
            return .object(out)
        }
        return with([("app", .string(registry.appName(front))), ("redacted", .bool(true)), ("elements", .array(hidden))])
    }
}

/// `new Date(ms).toISOString()`: always with milliseconds, always UTC.
func isoString(_ ms: Double) -> String {
    let totalMs = Int64(ms.rounded(.down))
    var days = Int64((Double(totalMs) / 86_400_000).rounded(.down))
    let msOfDay = totalMs - days * 86_400_000
    // civil from days (Howard Hinnant)
    days += 719_468
    let era = (days >= 0 ? days : days - 146_096) / 146_097
    let doe = days - era * 146_097
    let yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365
    var y = yoe + era * 400
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    let mp = (5 * doy + 2) / 153
    let d = doy - (153 * mp + 2) / 5 + 1
    let m = mp < 10 ? mp + 3 : mp - 9
    if m <= 2 { y += 1 }
    func p(_ n: Int64, _ w: Int) -> String { let s = String(n); return String(repeating: "0", count: max(0, w - s.count)) + s }
    return "\(p(y, 4))-\(p(m, 2))-\(p(d, 2))T\(p(msOfDay / 3_600_000, 2)):\(p(msOfDay / 60_000 % 60, 2)):\(p(msOfDay / 1000 % 60, 2)).\(p(msOfDay % 1000, 3))Z"
}
