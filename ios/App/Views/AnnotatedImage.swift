import GuideCore
import SwiftUI
import UIKit

/// The picture with the guide's marks drawn on it (the in-app replay and the explain result). The labels are `Text(verbatim:)`.
struct AnnotatedImage: View {
    let frame: Frame
    let steps: [GuideStep]

    var body: some View {
        if let image = UIImage(data: Data(frame.jpeg)) {
            Image(uiImage: image)
                .resizable().scaledToFit()
                .overlay { GeometryReader { geo in markers(in: geo.size) } }
                .accessibilityHidden(true)
        }
    }

    private func markers(in size: CGSize) -> some View {
        ZStack(alignment: .topLeading) {
            ForEach(Array(steps.enumerated()), id: \.offset) { _, s in
                let m = s.marker
                let sx = size.width / max(1, m.imageWidth), sy = size.height / max(1, m.imageHeight)
                switch m.kind {
                case .box:
                    RoundedRectangle(cornerRadius: 6).stroke(.red, lineWidth: 3)
                        .frame(width: m.w * sx, height: m.h * sy).position(x: (m.x + m.w / 2) * sx, y: (m.y + m.h / 2) * sy)
                case .circle:
                    Circle().stroke(.red, lineWidth: 3).frame(width: m.r * 2 * sx, height: m.r * 2 * sx).position(x: m.x * sx, y: m.y * sy)
                case .arrow:
                    Path { p in p.move(to: CGPoint(x: m.x * sx, y: m.y * sy)); p.addLine(to: CGPoint(x: m.x2 * sx, y: m.y2 * sy)) }
                        .stroke(.red, style: StrokeStyle(lineWidth: 4, lineCap: .round))
                case .step, .point:
                    ZStack {
                        Circle().fill(.red).frame(width: 28, height: 28)
                        if m.kind == .step { Text(verbatim: String(m.number)).font(.footnote.bold()).foregroundStyle(.white) }
                    }.position(x: m.x * sx, y: m.y * sy)
                }
                if !m.label.isEmpty {
                    let a = m.anchorUnit
                    Text(verbatim: m.label).font(.caption.bold()).padding(3).background(.black.opacity(0.7)).foregroundStyle(.white)
                        .position(x: a.x * size.width, y: min(size.height - 12, a.y * size.height + 26))
                }
            }
        }
    }
}
