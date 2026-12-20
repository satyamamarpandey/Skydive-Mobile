import BridgeKit
import SwiftUI

/// The board screen (docs/NATIVE-APPS-SPEC.md 10.4 item 5 and 12.4): firmware version and build hash, profile and state, the link, and the
/// pairing steps. Not shown anywhere yet: it joins the app's settings in phase I14. Every Text is verbatim and every control title a
/// String value (the guide app's source rule, kept here so the file can move into `App/` unchanged).
struct BoardInfoView: View {
    @ObservedObject var controller: BridgeController
    @State private var code = ""

    private func profileName(_ info: BoardInfo) -> String {
        guard let p = info.profile else { return "unknown (\(info.profileNumber)): no usable output" }
        switch p {
        case .composite: return "USB: mouse, keyboard, media keys"
        case .keyboardOnly: return "USB: keyboard and media keys"
        case .pointerOnly: return "USB: mouse"
        case .bleHid: return "Bluetooth: mouse, keyboard, media keys"
        case .bleKeyboardOnly: return "Bluetooth: keyboard and media keys"
        case .blePointerOnly: return "Bluetooth: mouse"
        }
    }

    private var awaitingCode: Bool { if case .pairing(.awaitingCode) = controller.linkState { return true }; return false }

    var body: some View {
        let pairLabel = "Pair"
        let armLabel = "Arm"
        let forgetLabel = "Forget this board"
        let cancelLabel = "Cancel pairing"
        let scanAgainLabel = "Scan again"
        let codeLabel = "Code"
        let sendLabel = "Send code"
        let firmwareLabel = "Firmware"
        let buildLabel = "Build"
        let outputLabel = "Output"
        List {
            Section {
                Text(verbatim: BridgeStatusText.text(for: controller.linkState))
            }
            if let info = controller.info {
                Section {
                    LabeledContent(firmwareLabel) { Text(verbatim: info.firmwareString) }
                    LabeledContent(buildLabel) { Text(verbatim: info.buildHashHex).font(.system(.footnote, design: .monospaced)) }
                    LabeledContent(outputLabel) { Text(verbatim: profileName(info)) }
                }
            }
            if controller.choosingBoard {
                Section {
                    Text(verbatim: controller.scanFinished ? "Tap your board. If more than one is listed, unplug the others or compare signal strength: the closest board is usually the strongest." : "Looking for boards...")
                    ForEach(controller.candidates, id: \.id) { c in
                        Button(c.label) { controller.chooseBoard(c) }
                    }
                    if controller.scanFinished && controller.candidates.isEmpty { Text(verbatim: "No board found. Hold the board's button for 5 seconds and scan again.") }
                    if controller.scanFinished { Button(scanAgainLabel) { controller.beginPairing() } }
                    Button(cancelLabel, role: .cancel) { controller.cancelBoardChoice() }
                }
            } else if awaitingCode {
                Section {
                    TextField(codeLabel, text: $code).keyboardType(.numberPad).textContentType(.oneTimeCode)
                    Button(sendLabel) { controller.submitCode(code) }
                    if let p = controller.codeProblem { Text(verbatim: p) }
                    Button(cancelLabel, role: .cancel) { controller.cancelPairing() }
                }
            } else {
                Section {
                    Button(pairLabel) { code = ""; controller.beginPairing() }
                    if controller.linkState == .stopped { Button(armLabel) { controller.arm() } }
                    Button(forgetLabel, role: .destructive) { controller.forgetBoard() }
                }
            }
        }
    }
}
