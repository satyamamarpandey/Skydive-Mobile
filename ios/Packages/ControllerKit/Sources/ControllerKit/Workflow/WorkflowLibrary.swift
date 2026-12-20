import Foundation
import GuideCore
import GateKit

// The person's workflows (docs/NATIVE-APPS-SPEC.md 4.11): "stored as one JSON file per workflow in app-private storage, at most 30". The files are
// behind `WorkflowFiles`; the app's implementation uses the Application Support folder, the tests use memory. A file that does not validate when it
// is read is ignored and never repaired: a damaged or edited file cannot turn into a workflow that runs.

public protocol WorkflowFiles: AnyObject, Sendable {
    /// File names (the id, without extension).
    func names() -> [String]
    func read(_ id: String) -> String?
    func write(_ id: String, _ text: String)
    func remove(_ id: String)
}

public final class MemoryWorkflowFiles: WorkflowFiles, @unchecked Sendable {
    private let lock = NSLock()
    private var files: [String: String] = [:]
    public init() {}
    public func names() -> [String] { lock.lock(); defer { lock.unlock() }; return files.keys.sorted() }
    public func read(_ id: String) -> String? { lock.lock(); defer { lock.unlock() }; return files[id] }
    public func write(_ id: String, _ text: String) { lock.lock(); files[id] = text; lock.unlock() }
    public func remove(_ id: String) { lock.lock(); files[id] = nil; lock.unlock() }
}

public final class WorkflowLibrary: @unchecked Sendable {
    private let files: WorkflowFiles
    private let clock: ControllerClock
    private let newId: @Sendable () -> String
    private let wallMs: @Sendable () -> Int
    private let lock = NSLock()

    public init(files: WorkflowFiles, clock: ControllerClock = SystemControllerClock(), newId: @escaping @Sendable () -> String = { UUID().uuidString.lowercased() },
                wallMs: @escaping @Sendable () -> Int = { Int(Date().timeIntervalSince1970 * 1000) }) {
        self.files = files; self.clock = clock; self.newId = newId; self.wallMs = wallMs
    }

    /// Every workflow that reads back clean, oldest first. The file name must be the workflow's own id.
    public func list() -> [Workflow] {
        lock.lock(); defer { lock.unlock() }
        return all().sorted { ($0.createdAt, $0.id) < ($1.createdAt, $1.id) }
    }

    private func all() -> [Workflow] {
        var out: [Workflow] = []
        for n in files.names().prefix(WorkflowLimits.maxStored * 2) {
            guard let t = files.read(n), case .success(let w) = WorkflowCodec.decodeStored(t), w.id == n else { continue }
            out.append(w)
        }
        return Array(out.prefix(WorkflowLimits.maxStored))
    }

    public func workflow(_ id: String) -> Workflow? { list().first { $0.id == id } }

    /// A new workflow of the person's own (recorded or edited in the app). The id is made here.
    @discardableResult
    public func add(name: String, inputs: [WorkflowInput], steps: [WorkflowStep], platform: WorkflowPlatform = .ios) -> Result<Workflow, WorkflowError> {
        lock.lock(); defer { lock.unlock() }
        guard all().count < WorkflowLimits.maxStored else { return .failure(.libraryFull) }
        return store(Workflow(id: newId(), name: name, createdAt: wallMs(), imported: false, platform: platform, inputs: inputs, steps: steps))
    }

    /// Replaces an existing workflow of the person's (an edit). Its imported mark stays: editing an imported file does not make it the person's.
    public func update(_ w: Workflow) -> Result<Workflow, WorkflowError> {
        lock.lock(); defer { lock.unlock() }
        guard let old = all().first(where: { $0.id == w.id }) else { return .failure(.notFound) }
        var n = w; n.imported = old.imported; n.createdAt = old.createdAt
        return store(n)
    }

    private func store(_ w: Workflow) -> Result<Workflow, WorkflowError> {
        switch WorkflowCodec.validate(w) {
        case .failure(let e): return .failure(e)
        case .success(let v): files.write(v.id, WorkflowCodec.encode(v)); return .success(v)
        }
    }

    public func delete(_ id: String) { lock.lock(); files.remove(id); lock.unlock() }

    public func rename(_ id: String, to name: String) -> Result<Workflow, WorkflowError> {
        guard var w = workflow(id) else { return .failure(.notFound) }
        w.name = name
        return update(w)
    }

    /// The canonical file for sharing. Imported workflows export as they are (still marked imported).
    public func export(_ id: String) -> String? { workflow(id).map(WorkflowCodec.encode) }

    /// A file the person chose. It is validated, marked imported and given a new id; it never replaces anything.
    @discardableResult
    public func importFile(_ text: String) -> Result<Workflow, WorkflowError> {
        lock.lock(); defer { lock.unlock() }
        guard all().count < WorkflowLimits.maxStored else { return .failure(.libraryFull) }
        switch WorkflowCodec.decodeImport(text, newId: newId(), nowMs: wallMs()) {
        case .failure(let e): return .failure(e)
        case .success(let w): return store(w)
        }
    }
}
