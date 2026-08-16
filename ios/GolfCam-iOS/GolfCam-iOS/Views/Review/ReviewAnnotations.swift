import SwiftUI

enum AnnotationKind: String, CaseIterable, Identifiable, Sendable {
    case freehand = "Pen"
    case line = "Line"
    case circle = "Circle"
    var id: Self { self }
}

struct AnnotationPoint: Equatable, Sendable {
    let x: CGFloat
    let y: CGFloat
}

struct VideoAnnotation: Identifiable, Equatable, Sendable {
    let id = UUID()
    let role: CameraRole
    let kind: AnnotationKind
    let color: RGBAColor
    var points: [AnnotationPoint]
}

struct RGBAColor: Equatable, Sendable {
    let red: CGFloat
    let green: CGFloat
    let blue: CGFloat
    let alpha: CGFloat
    var swiftUIColor: Color { Color(red: red, green: green, blue: blue, opacity: alpha) }

    static let yellow = RGBAColor(red: 1, green: 0.85, blue: 0, alpha: 1)
    static let redColor = RGBAColor(red: 1, green: 0.18, blue: 0.16, alpha: 1)
    static let greenColor = RGBAColor(red: 0.2, green: 0.9, blue: 0.35, alpha: 1)
    static let cyan = RGBAColor(red: 0.1, green: 0.85, blue: 1, alpha: 1)
    static let white = RGBAColor(red: 1, green: 1, blue: 1, alpha: 1)
    static let choices: [RGBAColor] = [.yellow, .redColor, .greenColor, .cyan, .white]
}

struct VideoAnnotationLayer: View {
    let role: CameraRole
    let zoom: CGFloat
    let pan: CGSize
    let annotations: [VideoAnnotation]
    let tool: AnnotationKind?
    let color: RGBAColor
    let onAdded: (VideoAnnotation) -> Void
    @State private var draft: VideoAnnotation?

    var body: some View {
        GeometryReader { geometry in
            Canvas { context, _ in
                for annotation in annotations.filter({ $0.role == role }) + [draft].compactMap({ $0 }) {
                    draw(annotation, in: &context, size: geometry.size)
                }
            }
            .contentShape(Rectangle())
            .gesture(tool.map { drawingGesture($0, size: geometry.size) })
            .allowsHitTesting(tool != nil)
        }
    }

    private func drawingGesture(_ kind: AnnotationKind, size: CGSize) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { value in
                guard let point = normalized(value.location, size: size) else { return }
                if draft == nil {
                    draft = VideoAnnotation(role: role, kind: kind, color: color, points: [point])
                } else if kind == .freehand {
                    draft?.points.append(point)
                } else if let first = draft?.points.first {
                    draft?.points = [first, point]
                }
            }
            .onEnded { _ in
                if let draft, isVisible(draft) { onAdded(draft) }
                draft = nil
            }
    }

    private func videoBounds(_ size: CGSize) -> CGRect {
        let aspect: CGFloat = 9 / 16
        let width = min(size.width, size.height * aspect)
        let height = width / aspect
        return CGRect(x: (size.width - width) / 2, y: (size.height - height) / 2, width: width, height: height)
    }

    private func normalized(_ location: CGPoint, size: CGSize) -> AnnotationPoint? {
        let bounds = videoBounds(size)
        let center = CGPoint(x: bounds.midX, y: bounds.midY)
        let x = center.x + (location.x - center.x - pan.width) / zoom
        let y = center.y + (location.y - center.y - pan.height) / zoom
        let nx = (x - bounds.minX) / bounds.width
        let ny = (y - bounds.minY) / bounds.height
        guard (0...1).contains(nx), (0...1).contains(ny) else { return nil }
        return AnnotationPoint(x: nx, y: ny)
    }

    private func mapped(_ point: AnnotationPoint, size: CGSize) -> CGPoint {
        let bounds = videoBounds(size)
        let base = CGPoint(x: bounds.minX + point.x * bounds.width, y: bounds.minY + point.y * bounds.height)
        return CGPoint(x: bounds.midX + (base.x - bounds.midX) * zoom + pan.width,
                       y: bounds.midY + (base.y - bounds.midY) * zoom + pan.height)
    }

    private func draw(_ annotation: VideoAnnotation, in context: inout GraphicsContext, size: CGSize) {
        guard !annotation.points.isEmpty else { return }
        var path = Path()
        let points = annotation.points.map { mapped($0, size: size) }
        switch annotation.kind {
        case .freehand:
            path.move(to: points[0]); points.dropFirst().forEach { path.addLine(to: $0) }
        case .line:
            guard let last = points.last else { return }; path.move(to: points[0]); path.addLine(to: last)
        case .circle:
            guard let last = points.last else { return }
            let radius = hypot(last.x - points[0].x, last.y - points[0].y)
            path.addEllipse(in: CGRect(x: points[0].x - radius, y: points[0].y - radius, width: radius * 2, height: radius * 2))
        }
        context.stroke(path, with: .color(annotation.color.swiftUIColor), style: StrokeStyle(lineWidth: 4, lineCap: .round, lineJoin: .round))
    }

    private func isVisible(_ annotation: VideoAnnotation) -> Bool {
        guard annotation.points.count > 1, let first = annotation.points.first, let last = annotation.points.last else { return false }
        return annotation.kind == .freehand || abs(first.x - last.x) > 0.005 || abs(first.y - last.y) > 0.005
    }
}

struct AnnotationToolbar: View {
    @Binding var tool: AnnotationKind?
    @Binding var color: RGBAColor
    let hasAnnotations: Bool
    let onUndo: () -> Void
    let onClear: () -> Void
    let onResetZoom: () -> Void

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 7) {
                toolButton("Navigate", value: nil)
                ForEach(AnnotationKind.allCases) { item in toolButton(item.rawValue, value: item) }
                Divider().frame(height: 28)
                ForEach(Array(RGBAColor.choices.enumerated()), id: \.offset) { _, choice in
                    Button { color = choice } label: {
                        Circle().fill(choice.swiftUIColor).frame(width: 27, height: 27)
                            .overlay(Circle().stroke(color == choice ? GolfCamStyle.green : .gray, lineWidth: color == choice ? 3 : 1))
                    }
                }
                Button("Undo", action: onUndo).disabled(!hasAnnotations)
                Button("Clear", action: onClear).disabled(!hasAnnotations)
                Button("Reset zoom", action: onResetZoom)
            }.padding(.horizontal, 8)
        }.padding(.vertical, 5).background(.ultraThinMaterial)
    }

    private func toolButton(_ title: String, value: AnnotationKind?) -> some View {
        Button(title) { tool = value }.buttonStyle(.bordered).tint(tool == value ? GolfCamStyle.green : .gray)
    }
}
