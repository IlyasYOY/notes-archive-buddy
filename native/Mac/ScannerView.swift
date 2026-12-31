@preconcurrency import AVFoundation
import SwiftUI

// Keep the mobile guide vocabulary. Labels are for VoiceOver only.
private enum Cue: String {
    case edges, dark, contrast, blocked, blur
    case hold, confirming, manual, processing, saved, duplicate

    @MainActor var label: String {
        switch self {
        case .edges: tr("Покажи лист целиком")
        case .dark: tr("Добавь света")
        case .contrast: tr("Положи лист на контрастный фон")
        case .blocked: tr("Убери то, что закрывает лист")
        case .blur: tr("Дождись резкости")
        case .hold: tr("Удерживай тетрадь неподвижно")
        case .confirming: tr("Страница найдена. Проверяю кадр")
        case .manual: tr("Снять страницу")
        case .processing: tr("Обрабатываю снимок")
        case .saved: tr("Сохранено. Можно перелистывать")
        case .duplicate: tr("Уже снято. Перелистни страницу")
        }
    }

    var color: Color {
        switch self {
        case .saved, .duplicate: Color(red: 0.07, green: 0.42, blue: 0.32)
        case .edges, .hold, .confirming, .manual, .processing: badgeColor
        default: Color(red: 0.46, green: 0.29, blue: 0.09)
        }
    }

    @ViewBuilder var symbol: some View {
        switch self {
        case .hold:
            Image(systemName: "pause.fill").font(.system(size: 10))
                .frame(width: 13, height: 19)
                .overlay(RoundedRectangle(cornerRadius: 3).stroke(lineWidth: 2))
        case .dark: Image(systemName: "sun.max")
        case .contrast: Image(systemName: "circle.lefthalf.filled")
        case .blocked: Image(systemName: "rectangle.slash")
        case .blur, .confirming:
            Image(systemName: "viewfinder").overlay(Circle().stroke(lineWidth: 1.8).frame(width: 9, height: 9))
        case .manual: Image(systemName: "camera")
        case .processing: Image(systemName: "hourglass")
        case .saved: Image(systemName: "checkmark")
        case .duplicate: Image(systemName: "chevron.forward.2")
        case .edges:
            Image(systemName: "viewfinder").overlay(Rectangle().stroke(lineWidth: 1.8).frame(width: 8, height: 11))
        }
    }
}

private let badgeColor = Color(red: 0.09, green: 0.14, blue: 0.12).opacity(0.94)

struct ScannerView: View {
    let scanner: Scanner
    @ViewState private var original = false

    var body: some View {
        ZStack {
            Color.black
            switch scanner.phase {
            case .live:
                if let data = scanner.reviewRaw {
                    review(data)
                } else {
                    VStack(spacing: 0) {
                        ZStack {
                            if let session = scanner.source.preview {
                                CameraPreview(session: session)
                            }
                            #if NAB_TESTS
                            if let data = scanner.testFrame, let image = NSImage(data: data) {
                                Image(nsImage: image).resizable().scaledToFit()
                            }
                            #endif
                            ScanOverlay(guide: scanner.guide, pages: scanner.report?.pages ?? 0, recent: scanner.recent)
                        }.frame(maxWidth: .infinity, maxHeight: .infinity)
                        controls
                    }
                }
            case .choose:
                VStack(spacing: 14) {
                    Text(tr("Выбери камеру")).font(.title2.weight(.semibold))
                    ForEach(scanner.choices) { choice in
                        Button(choice.name) { scanner.begin(choice.id) }.controlSize(.large)
                    }
                }
            case .stopping, .starting, .requesting:
                ProgressView()
                    .accessibilityLabel(scanner.phase == .stopping ? tr("Завершаем запись") : tr("Подключаем камеру"))
            }
        }
        .overlay(alignment: .topTrailing) {
            Button { Task { await scanner.stop() } } label: {
                Image(systemName: "xmark").font(.system(size: 17, weight: .medium))
                    .frame(width: 44, height: 44)
                    .background(badgeColor, in: Circle())
            }
            .accessibilityLabel(tr("Завершить сканирование"))
            .buttonStyle(.plain).disabled(scanner.phase == .stopping)
            .padding(.top, 34).padding(.trailing, 16)
        }
        .environment(\.colorScheme, .dark)
        .foregroundStyle(.white)
    }

    private var controls: some View {
        HStack(spacing: 12) {
            Toggle(tr("Автосъёмка"), isOn: Binding(
                get: { scanner.automatic },
                set: { scanner.setAutomatic($0) }
            ))
            .toggleStyle(.switch)
            Button {
                scanner.captureManual()
            } label: {
                Label(tr("Снять страницу"), systemImage: "camera")
            }.buttonStyle(.borderedProminent).controlSize(.large)
            #if NAB_TESTS
            .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { NativeTests.captureButton = $0 }
            #endif
        }
        .disabled(scanner.committing || scanner.manualArmed)
        .padding(12).frame(maxWidth: .infinity).background(badgeColor)
    }

    private func review(_ raw: Data) -> some View {
        VStack(spacing: 10) {
            Text(scanner.reviewImage == nil ? tr("Не удалось подтвердить один лист") : tr("Проверь снимок"))
                .font(.headline)
            if let scan = scanner.reviewImage {
                Picker(tr("Вид"), selection: $original) {
                    Text(tr("Скан")).tag(false)
                    Text(tr("Оригинал")).tag(true)
                }.pickerStyle(.segmented).labelsHidden().frame(width: 200)
                if let image = NSImage(data: original ? raw : scan) {
                    Image(nsImage: image).resizable().scaledToFit()
                }
            } else if let image = NSImage(data: raw) {
                Image(nsImage: image).resizable().scaledToFit()
            }
            HStack(spacing: 12) {
                Button(tr("Повторить")) { original = false; Task { await scanner.retryReview() } }
                Button(tr("Разметить вручную")) { Task { await scanner.adjustReview() } }
                if scanner.reviewImage != nil {
                    Button(tr("Сохранить")) { original = false; Task { await scanner.saveReview() } }
                        .buttonStyle(.borderedProminent)
                }
            }.controlSize(.large).disabled(scanner.committing)
        }.padding(26)
    }
}

private struct ScanOverlay: View {
    let guide: ScanReport?
    let pages: Int
    let recent: [Data]
    private var cue: Cue { Cue(rawValue: guide?.status ?? "") ?? .edges }
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ViewState private var amount = 0.0
    @ViewState private var displayed = Cue.edges

    var body: some View {
        GeometryReader { proxy in
            if let points = guide?.outline, points.count == 4, points.allSatisfy({ $0.count == 2 }),
                let aspect = guide?.aspect, aspect > 0
            {
                // Both the preview and the detector see the same unmirrored,
                // uncropped buffer. Recompute aspect-fit padding on every resize.
                let rect = AVMakeRect(aspectRatio: CGSize(width: aspect, height: 1),
                                      insideRect: CGRect(origin: .zero, size: proxy.size))
                let path = Path { p in
                    p.addLines(points.map {
                        CGPoint(x: rect.minX + $0[0] * rect.width, y: rect.minY + $0[1] * rect.height)
                    })
                    p.closeSubpath()
                }
                let tint = cue == .hold || cue == .confirming || cue == .manual ? Color(red: 0.72, green: 0.97, blue: 0.73)
                    : Color(red: 1, green: 0.84, blue: 0.57)
                path.fill(tint.opacity(0.04))
                path.stroke(tint,
                            style: StrokeStyle(lineWidth: 3, lineJoin: .round))
            }
            displayed.symbol.font(.system(size: 21, weight: .medium))
                .frame(width: 44, height: 44)
                .background(displayed.color, in: Circle())
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(displayed.label)
                .padding(.top, 34).padding(.leading, 16)
        }
        .overlay(alignment: .bottomLeading) {
            HStack(spacing: 7) {
                if let data = recent.last, let image = NSImage(data: data) {
                    Image(nsImage: image).resizable().scaledToFit().frame(width: 32, height: 42)
                } else {
                    Image(systemName: "square.stack").font(.title3)
                }
                Text(String(pages)).monospacedDigit()
            }
            .padding(10).background(badgeColor, in: RoundedRectangle(cornerRadius: 12))
            .accessibilityElement(children: .ignore).accessibilityLabel(leafCount(pages))
            .padding(16)
        }
        .overlay(alignment: .bottom) {
            GeometryReader { proxy in
                Color(red: 0.56, green: 0.89, blue: 0.60).frame(width: proxy.size.width * amount)
            }
            .frame(height: 4).background(.black.opacity(0.35))
            .accessibilityHidden(true)
        }
        .task(id: cue) {
            // Ignore a one-frame warning. Geometry and capture readiness
            // always use the latest measurement, even during this delay.
            if cue != .hold && cue != .confirming && cue != .processing && cue != .saved {
                do { try await Task.sleep(for: .milliseconds(180)) } catch { return }
            }
            displayed = cue
        }
        .onChange(of: guide?.progress ?? 0, initial: true) { _, next in
            withAnimation(!reduceMotion && next > amount ? .linear(duration: 0.14) : nil) {
                amount = next
            }
        }
    }
}

private struct CameraPreview: NSViewRepresentable {
    let session: AVCaptureSession
    func makeNSView(context: Context) -> VideoView { VideoView(session: session) }
    func updateNSView(_ view: VideoView, context: Context) {}
    static func dismantleNSView(_ view: VideoView, coordinator: ()) { view.preview.session = nil }
}

private final class VideoView: NSView {
    let preview: AVCaptureVideoPreviewLayer

    init(session: AVCaptureSession) {
        preview = AVCaptureVideoPreviewLayer(session: session)
        super.init(frame: .zero)
        wantsLayer = true
        preview.videoGravity = .resizeAspect
        if let connection = preview.connection, connection.isVideoMirroringSupported {
            connection.automaticallyAdjustsVideoMirroring = false
            connection.isVideoMirrored = false
        }
        layer?.addSublayer(preview)
    }

    required init?(coder: NSCoder) { nil }

    override func layout() {
        super.layout()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        preview.frame = bounds
        CATransaction.commit()
    }
}
