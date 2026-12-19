import CoreGraphics
import Foundation
import GateKit
import Vision

/// The thin Vision call of the iPhone controller (docs/NATIVE-APPS-SPEC.md 9.2): `VNRecognizeTextRequest`, the fast level for tracking
/// frames and the accurate level for the frame that builds a table, in the languages `OcrLanguages` picked. Everything after the boxes
/// (merging, direction, tappable hints, the element table) is `GateKit.OcrLayout`, tested on Linux.
///
/// This file lives in the app, never in the broadcast extension: the extension's memory limit leaves no room for Vision (spec 9.2, and a
/// source rule in GateKitTests). It is compiled today as part of the test target only and joins the Updraft target in phase I14, so the
/// guide app stays submittable alone (scripts/native/ios-validate.mjs, check 6). Not compiled locally; verified only by the macOS workflow.
/// Likeliest first-compile slips: the optionality of `request.results`, and `supportedRecognitionLanguages()` (a method that throws, iOS 15+).
struct VisionOcrReader: Sendable {
    enum Level: Sendable { case fast, accurate }

    /// What the device can read at this level, for `OcrLanguages.plan`.
    func supportedLanguages(level: Level) -> [String] {
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = level == .fast ? .fast : .accurate
        return (try? request.supportedRecognitionLanguages()) ?? []
    }

    /// Reads the text of one frame. `languages` empty means "detect the language itself". Boxes come back in frame pixels, y down.
    func read(_ image: CGImage, level: Level, languages: [String]) throws -> [OcrBox] {
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = level == .fast ? .fast : .accurate
        request.usesLanguageCorrection = level == .accurate
        if languages.isEmpty { request.automaticallyDetectsLanguage = true } else { request.recognitionLanguages = languages }
        try VNImageRequestHandler(cgImage: image, options: [:]).perform([request])
        let w = Double(image.width), h = Double(image.height)
        return (request.results ?? []).compactMap { obs in
            guard let top = obs.topCandidates(1).first else { return nil }
            let b = obs.boundingBox
            return OcrBox.fromVision(text: top.string, confidence: Double(top.confidence), x: Double(b.minX), y: Double(b.minY), width: Double(b.width), height: Double(b.height), frameWidth: w, frameHeight: h)
        }
    }

    /// One frame to a table: the boxes of `read`, laid out by GateKit.
    func table(_ image: CGImage, level: Level, languages: [String]) throws -> OcrTable {
        OcrLayout.build(try read(image, level: level, languages: languages), frameWidth: Double(image.width), frameHeight: Double(image.height))
    }
}
