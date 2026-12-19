import Foundation
import GuideCore
import GateKit
@preconcurrency import BridgeKit

public enum CalibrationRunFailure: Error, Equatable, Sendable {
    case control(ControllerFailure)
    case pointerNotFound
    case tooFewUsableSizes(axis: String)
    case rejected(CalibrationError)
}

/// The calibration of 9.2: "measured once by moving known counts and observing the pointer". The pointer is homed to the corner, moved by
/// N counts along one axis with the board's default pacing (so acceleration is part of what is measured), and the distance it travelled in
/// the frame is recorded; sizes are tried from small to large and stop before the travel would leave the screen. The result goes through
/// `Calibration.fit`, which refuses a map that is too noisy or not increasing. The run moves the pointer only: no button, no key.
public final class CalibrationRunner {
    public static let sizes = [6, 12, 24, 48, 96, 192, 384, 768]
    let sender: Sender
    let planner: MovePlanner
    let sensor: PointerSensor
    let clock: ControllerClock
    let key: CalibrationKey
    let pointerRadius: Int
    let repeats: Int

    init(pointer: BridgePort, frames: FrameProvider, sensor: PointerSensor, confirmation: ConfirmationState, clock: ControllerClock, key: CalibrationKey, pointerRadius: Int, repeats: Int = 2) throws {
        let sender = Sender(pointer: pointer, keyboard: nil, confirmation: confirmation)
        // The planner here is only the carrier of homing, frame waits and sending; its calibration is the identity and is never used to plan.
        let unit = try Calibration.fit(key: key, x: [1, 2, 3].map { CalibrationSample(counts: $0, pixels: Double($0)) }, y: [1, 2, 3].map { CalibrationSample(counts: $0, pixels: Double($0)) }, pointerRadius: pointerRadius, measuredAtMs: 0)
        self.sender = sender; self.sensor = sensor; self.clock = clock; self.key = key; self.pointerRadius = pointerRadius; self.repeats = max(1, repeats)
        self.planner = MovePlanner(frames: frames, sender: sender, sensor: sensor, clock: clock, calibration: unit)
    }

    public convenience init(pointer: BridgePort, frames: FrameProvider, confirmation: ConfirmationState, clock: ControllerClock = SystemControllerClock(), key: CalibrationKey, pointerRadius: Int, repeats: Int = 2) throws {
        try self.init(pointer: pointer, frames: frames, sensor: TrackerSensor(radius: pointerRadius), confirmation: confirmation, clock: clock, key: key, pointerRadius: pointerRadius, repeats: repeats)
    }

    /// The pointer in a frame after the last motion; homes and re-acquires when it is not found.
    private func locate(scope: ActionScope, afterHoming: Bool) async -> Result<PointerObservation, CalibrationRunFailure> {
        var homed = afterHoming
        var tries = 0
        while tries < 8 {
            tries += 1
            guard let f = await planner.frameAfterLastMove() else { return .failure(.control(.noFreshFrame)) }
            if let o = sensor.read(f, predicted: planner.estimated) { return .success(o) }
            if !sensor.isTracking {
                if homed { continue }
                if let fail = await planner.home(scope: scope) { return .failure(.control(fail)) }
                homed = true
            }
        }
        return .failure(.pointerNotFound)
    }

    private func home(scope: ActionScope) async -> Result<PointerObservation, CalibrationRunFailure> {
        // Show the sensor a frame first: homing needs one younger than 500 ms.
        if let f = await planner.frameAfterLastMove() { _ = sensor.read(f, predicted: nil) }
        if let fail = await planner.home(scope: scope) { return .failure(.control(fail)) }
        return await locate(scope: scope, afterHoming: true)
    }

    public func run() async -> Result<Calibration, CalibrationRunFailure> {
        let scope = ActionScope()
        var axes: [[CalibrationSample]] = [[], []]
        for axis in 0..<2 {
            let span = axis == 0 ? planner.frames.newest()?.table.frameWidth ?? 0 : planner.frames.newest()?.table.frameHeight ?? 0
            var gain = 0.0   // pixels per count, from the sizes measured so far
            for size in Self.sizes {
                // stop before the pointer would run into the edge: it needs room for the travel the next size predicts
                if gain > 0, Double(size) * gain * 1.15 > span - 4 * Double(pointerRadius) { break }
                var travels: [Double] = []
                for _ in 0..<repeats {
                    switch await home(scope: scope) {
                    case .failure(let f): return .failure(f)
                    case .success(let before):
                        if let fail = await planner.sendMove(dx: axis == 0 ? size : 0, dy: axis == 1 ? size : 0, scope: scope) { return .failure(.control(fail)) }
                        switch await locate(scope: scope, afterHoming: false) {
                        case .failure(let f): return .failure(f)
                        case .success(let after):
                            let d = axis == 0 ? after.position.x - before.position.x : after.position.y - before.position.y
                            travels.append(d)
                        }
                    }
                }
                let mean = travels.reduce(0, +) / Double(travels.count)
                guard mean > 0 else { return .failure(.rejected(.noMovement)) }
                gain = mean / Double(size)
                axes[axis] += travels.map { CalibrationSample(counts: size, pixels: $0) }
            }
            if Set(axes[axis].map(\.counts)).count < 3 { return .failure(.tooFewUsableSizes(axis: axis == 0 ? "x" : "y")) }
        }
        do { return .success(try Calibration.fit(key: key, x: axes[0], y: axes[1], pointerRadius: pointerRadius, measuredAtMs: clock.nowMs)) }
        catch let e as CalibrationError { return .failure(.rejected(e)) }
        catch { return .failure(.rejected(.noMovement)) }
    }
}
