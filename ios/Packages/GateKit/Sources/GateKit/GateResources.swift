import Foundation
import GuideCore

/// The files in `Resources/` (copied from shared/data by scripts/native/ios-sync-resources.mjs; never edited by hand).
/// The Unicode class tables and the confusables come from GuideCore's own resources.
public struct GateResourceError: Error, CustomStringConvertible, Equatable {
    public let description: String
}

public enum GateResources {
    public static func data(_ relativePath: String) throws -> [UInt8] {
        let parts = relativePath.split(separator: "/").map(String.init)
        guard let name = parts.last else { throw GateResourceError(description: "empty resource path") }
        let dir = (["Resources"] + parts.dropLast()).joined(separator: "/")
        let base = (name as NSString).deletingPathExtension
        let ext = (name as NSString).pathExtension
        guard let url = Bundle.module.url(forResource: base, withExtension: ext, subdirectory: dir) else {
            throw GateResourceError(description: "resource \(relativePath) not found in the GateKit bundle")
        }
        return Array(try Data(contentsOf: url))
    }

    public static func json(_ relativePath: String) throws -> JSONValue {
        try JSONParser.parse(try data(relativePath)).value
    }

    /// For data that must be there: a build without it fails at the first use, never silently.
    static func require(_ relativePath: String) -> JSONValue {
        do { return try json(relativePath) } catch { preconditionFailure("GateKit resource \(relativePath): \(error)") }
    }
}
