import Foundation
import GuideCore

// The permission model of js/permissions.js: plain data, no storage, deny by default. A permission never replaces a confirmation
// (D4) and nothing here is changed from inside a run (D6): the mutators live in PracticePolicy and DeclaredPolicy and are called by
// the settings screens only.

/// What the user switched on for one app. `caps` holds only the capabilities the app offers; a missing one is off.
public struct AppGrant: Equatable, Sendable {
    public var enabled: Bool
    public var caps: OrderedMap<Bool>
    public var isNew: Bool
    public init(enabled: Bool, caps: OrderedMap<Bool> = OrderedMap(), isNew: Bool = false) { self.enabled = enabled; self.caps = caps; self.isNew = isNew }
}

/// An app the user told Guide about (a screenshot source), with the one capability it has: speaking replies aloud.
public struct RealApp: Equatable, Sendable {
    public var name: String
    public var catalogId: String?
    public var enabled: Bool
    public var speak: Bool
    public var addedAt: Double
}

/// The device switches. The microphone and the camera start on; the live camera and screen capture start off (I16).
public struct DeviceSwitches: Equatable, Sendable {
    public var microphone = true
    public var camera = true
    public var liveCamera = false
    public var screenCapture = false
}

/// The surfaces of the PWA that the gate and the speak rule tell apart. A device driver passes `.phone` or none.
public enum Surface: String, Sendable {
    case phone, photo, camera
    public static func of(_ id: String?) -> Surface? { id.flatMap { Surface(rawValue: $0) } }
}

/// The whole permission state. `apps` is `practice` in the JSON of the PWA and of the golden files: a practice-app id there, a
/// declared app key on iPhone. Anything not listed is off.
public struct Permissions: Equatable, Sendable {
    public var rev: Int = 0
    public var scannedAt: String?
    public var apps = OrderedMap<AppGrant>()
    public var real = OrderedMap<RealApp>()
    public var device = DeviceSwitches()
    public var allowUnlisted = false

    public init() {}

    /// `appEnabled`.
    public func appEnabled(_ id: String) -> Bool { apps[id]?.enabled == true }

    /// `can`: the app is on, offers `cap` (per `registry`) and the user switched `cap` on.
    public func can(_ registry: AppRegistry, _ id: String, _ cap: Cap) -> Bool {
        appEnabled(id) && registry.offers(id, cap) && apps[id]?.caps[cap.rawValue] == true
    }

    /// May Guide explain a screenshot the user says is from `key` (`other` = not in the list; `@camera` = the live camera)?
    public func canGuide(_ key: String?) -> Bool {
        if key == "@camera" { return device.liveCamera }
        if key == "other" { return allowUnlisted }
        guard let key, !key.isEmpty else { return false }
        return real[key]?.enabled == true
    }

    public func canSpeak(_ key: String?) -> Bool {
        guard let key else { return false }
        return canGuide(key) && key != "other" && real[key]?.speak == true
    }

    /// E21: may a reply be spoken aloud on this surface? The practice phone and the camera: yes. A screenshot: only if that app's
    /// "speak" permission is on.
    public func maySpeak(_ surface: Surface?, appKey: String = "") -> Bool {
        surface == .phone || surface == .camera || (surface == .photo && canSpeak(appKey))
    }

    public func enabledIds(_ ids: [String]) -> [String] { ids.filter { appEnabled($0) } }

    /// The JSON the PWA stores: the same keys, so the golden files compare.
    public var json: JSONValue {
        .obj([
            "rev": .number(Double(rev)),
            "scannedAt": scannedAt.map { .string($0) } ?? .null,
            "practice": .object(apps.pairs.map { JSONMember(key: $0.key, value: .obj([
                "enabled": .bool($0.value.enabled),
                "caps": .object($0.value.caps.pairs.map { JSONMember(key: $0.key, value: .bool($0.value)) }),
                "isNew": .bool($0.value.isNew),
            ])) }),
            "real": .object(real.pairs.map { JSONMember(key: $0.key, value: .obj([
                "name": .string($0.value.name),
                "catalogId": $0.value.catalogId.map { .string($0) } ?? .null,
                "enabled": .bool($0.value.enabled),
                "caps": .obj(["speak": .bool($0.value.speak)]),
                "addedAt": .number($0.value.addedAt),
            ])) }),
            "device": .obj(["microphone": .bool(device.microphone), "camera": .bool(device.camera), "liveCamera": .bool(device.liveCamera), "screenCapture": .bool(device.screenCapture)]),
            "allowUnlisted": .bool(allowUnlisted),
        ])
    }

    /// A permission state read as it is, without cleaning: the gate asks what the stored object says (`appEnabled` of the PWA reads
    /// the object it is given). Not an object: nil, and the gate then refuses with `perm:policy`. An array is an object with nothing in it.
    public static func read(_ raw: JSONValue?) -> Permissions? {
        if case .array? = raw { return Permissions() }
        guard let raw, case .object = raw else { return nil }
        var p = Permissions()
        for m in raw["practice"]?.members ?? [] {
            guard case .object = m.value else { continue }
            var caps = OrderedMap<Bool>()
            for c in m.value["caps"]?.members ?? [] { if let b = c.value.boolValue { caps[c.key] = b } }
            p.apps[m.key] = AppGrant(enabled: m.value["enabled"]?.boolValue == true, caps: caps, isNew: m.value["isNew"]?.boolValue == true)
        }
        for m in raw["real"]?.members ?? [] {
            guard case .object = m.value else { continue }
            p.real[m.key] = RealApp(name: m.value["name"]?.stringValue ?? "", catalogId: m.value["catalogId"]?.stringValue, enabled: m.value["enabled"]?.boolValue == true,
                                    speak: m.value["caps"]?["speak"]?.boolValue == true, addedAt: finite(m.value["addedAt"]) ?? 0)
        }
        let d = raw["device"]
        p.rev = whole(raw["rev"]).flatMap { $0 >= 0 ? $0 : nil } ?? 0
        p.scannedAt = raw["scannedAt"]?.stringValue
        p.device = DeviceSwitches(microphone: d?["microphone"]?.boolValue != false, camera: d?["camera"]?.boolValue != false,
                                  liveCamera: d?["liveCamera"]?.boolValue == true, screenCapture: d?["screenCapture"]?.boolValue == true)
        p.allowUnlisted = raw["allowUnlisted"]?.boolValue == true
        return p
    }

    static func finite(_ v: JSONValue?) -> Double? { v?.numberValue.flatMap { $0.isFinite ? $0 : nil } }
    /// `Number.isInteger(v)` for a JSON number.
    static func whole(_ v: JSONValue?) -> Int? {
        guard let d = v?.numberValue, d == d.rounded(), abs(d) < 9.0e15 else { return nil }
        return Int(d)
    }
}

private let maxReal = 60
private let forbiddenKeys: Set<String> = ["__proto__", "constructor", "prototype"]

private func isSlugKey(_ k: String) -> Bool {
    let u = Array(k.unicodeScalars)
    if u.isEmpty || u.count > 40 { return false }
    func ok(_ c: Unicode.Scalar) -> Bool { (c.value >= 0x61 && c.value <= 0x7A) || (c.value >= 0x30 && c.value <= 0x39) }
    if !ok(u[0]) { return false }
    return u.allSatisfy { ok($0) || $0 == "-" }
}

/// `cleanName`: no control, zero-width or direction characters, single spaces, at most 40 UTF-16 units.
func cleanAppName(_ s: String?) -> String {
    var kept: [Unicode.Scalar] = []
    for u in (s ?? "").unicodeScalars {
        let c = u.value
        let drop = c <= 0x1F || (c >= 0x7F && c <= 0x9F) || (c >= 0x200B && c <= 0x200F) || (c >= 0x2028 && c <= 0x202E) || (c >= 0x2060 && c <= 0x206F) || c == 0xFEFF
        if !drop { kept.append(u) }
    }
    var collapsed: [Unicode.Scalar] = []
    var inSpace = false
    for u in kept {
        if JS.isSpace(u) { if !inSpace { collapsed.append(" ") }; inSpace = true } else { collapsed.append(u); inSpace = false }
    }
    let t = JS.trim(collapsed)
    return UTF16Text.prefix(JS.string(t), 40)
}

/// The order in which JavaScript lists the keys of an object: integer-like keys first, ascending, then the others as they were added.
private func jsKeyOrder(_ members: [JSONMember]) -> [JSONMember] {
    func index(_ k: String) -> UInt64? {
        guard !k.isEmpty, k.utf8.count <= 10, k.utf8.allSatisfy({ $0 >= 0x30 && $0 <= 0x39 }), k == "0" || k.utf8.first != 0x30, let v = UInt64(k), v < 4294967295 else { return nil }
        return v
    }
    let ints = members.filter { index($0.key) != nil }.sorted { index($0.key)! < index($1.key)! }
    return ints + members.filter { index($0.key) == nil }
}

extension Permissions {
    /// Builds a clean permission state from anything. Total: never throws. `registry` says which apps and capabilities exist;
    /// everything else is dropped (js/permissions.js `normalizePermissions`).
    public static func normalized(_ raw: JSONValue?, registry: PracticeRegistry) -> Permissions {
        guard let raw, case .object = raw else { return Permissions() }
        var out = Permissions()
        out.rev = whole(raw["rev"]).flatMap { $0 >= 0 ? $0 : nil } ?? 0
        out.scannedAt = raw["scannedAt"]?.stringValue.map { UTF16Text.prefix($0, 40) }
        let prac = raw["practice"]
        for id in registry.ids {
            guard let r = prac?[id], case .object = r else { continue }
            let enabled = r["enabled"]?.boolValue == true
            let rc = r["caps"]
            var caps = OrderedMap<Bool>()
            for c in registry.appCaps[id] ?? [] { caps[c.rawValue] = enabled && rc?[c.rawValue]?.boolValue == true }
            out.apps[id] = AppGrant(enabled: enabled, caps: caps, isNew: r["isNew"]?.boolValue == true)
        }
        var n = 0
        for m in jsKeyOrder(raw["real"]?.members ?? []) {
            if n >= maxReal { break }
            if forbiddenKeys.contains(m.key) || !isSlugKey(m.key) { continue }
            guard case .object = m.value else { continue }
            let name = cleanAppName(jsStringOf(m.value["name"]))
            if name.isEmpty { continue }
            let cat = m.value["catalogId"]?.stringValue.flatMap { id in registry.realCatalog.contains { $0.id == id } ? id : nil }
            let enabled = m.value["enabled"]?.boolValue == true
            out.real[m.key] = RealApp(name: name, catalogId: cat, enabled: enabled, speak: enabled && m.value["caps"]?["speak"]?.boolValue == true, addedAt: finite(m.value["addedAt"]) ?? 0)
            n += 1
        }
        let dev = raw["device"]
        out.device = DeviceSwitches(microphone: dev?["microphone"]?.boolValue != false, camera: dev?["camera"]?.boolValue != false,
                                    liveCamera: dev?["liveCamera"]?.boolValue == true, screenCapture: dev?["screenCapture"]?.boolValue == true)
        out.allowUnlisted = raw["allowUnlisted"]?.boolValue == true
        return out
    }
}

/// `String(v)` for a JSON value that is a string or a number; nil for anything else (`null`, `undefined`).
func jsStringOf(_ v: JSONValue?) -> String? {
    switch v {
    case .string(let s)?: return s
    case .number(let n)?: return jsNumberString(n)
    case .bool(let b)?: return b ? "true" : "false"
    default: return nil
    }
}
