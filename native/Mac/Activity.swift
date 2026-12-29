import SwiftUI

struct ActivityArc: View {
    @Environment(\.accessibilityReduceMotion) private var reduced
    var size: CGFloat = 16

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30, paused: reduced)) { clock in
            let phase = clock.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 1)
            Circle().trim(from: 0, to: 0.73)
                .stroke(style: StrokeStyle(lineWidth: size * 0.13, lineCap: .round))
                .rotationEffect(.degrees(reduced ? -60 : phase * 360))
        }
        .frame(width: size, height: size)
        .foregroundStyle(Color.pine)
    }
}

// Same 24-point strokes as the Android sheet indicators.
private struct TextMark: Shape {
    let mark: ReadingMark

    func path(in rect: CGRect) -> Path {
        var path = Path()
        func line(_ x: CGFloat, _ y: CGFloat, _ end: CGFloat, _ bottom: CGFloat) {
            path.move(to: CGPoint(x: x, y: y))
            path.addLine(to: CGPoint(x: end, y: bottom))
        }
        switch mark {
        case .done:
            line(4, 6, 20, 6)
            line(4, 11, 15, 11)
            line(4, 16, 10, 16)
            line(13, 17, 16, 20)
            path.addLine(to: CGPoint(x: 22, y: 13))
        case .partial:
            line(4, 6, 20, 6)
            line(4, 11, 14, 11)
            line(4, 16, 12, 16)
            line(19, 11, 19, 16)
            line(19, 20, 19, 20.15)
        case .empty:
            line(3, 3, 21, 21)
            line(9, 5, 20, 5)
            line(4, 10, 6, 10)
            line(14, 10, 20, 10)
            line(4, 15, 11, 15)
            line(19, 15, 20, 15)
            line(4, 20, 13, 20)
        default: break
        }
        return path.applying(.init(scaleX: rect.width / 24, y: rect.height / 24))
    }
}

struct ReadingBadge: View {
    @Environment(Notebook.self) var book
    let leaf: Leaf
    let mark: ReadingMark
    @ViewState private var showing = false

    var body: some View {
        if let detail = mark.detail {
            Button { showing = true } label: { badge }
                .buttonStyle(.plain)
                .help(mark.label).accessibilityLabel(mark.label)
                .popover(isPresented: $showing) {
                    VStack(alignment: .leading, spacing: 10) {
                        Text(mark.label).fontWeight(.semibold)
                        Text(detail).textSelection(.enabled).fixedSize(horizontal: false, vertical: true)
                        if mark == .partial {
                            Button(tr("Открыть текст")) {
                                showing = false
                                book.open(leaf, mode: .text)
                            }
                        }
                    }.padding(16).frame(width: 280, alignment: .leading)
                }
        } else if mark != .blank {
            badge.allowsHitTesting(false).accessibilityHidden(true)
        }
    }

    private var badge: some View {
        ZStack {
            Circle().fill(Color.sheet).shadow(color: .black.opacity(0.16), radius: 2, y: 1)
            switch mark {
            case .blank: EmptyView()
            case .waiting:
                Image(systemName: "hourglass").font(.system(size: 15, weight: .medium))
            case .sending: ActivityArc(size: 15)
            case .error:
                Image(systemName: "exclamationmark.triangle").font(.system(size: 16, weight: .semibold))
                    .foregroundStyle(Color.adaptive(0xB52828, 0xFF8C82))
            case .done, .empty, .partial:
                TextMark(mark: mark)
                    .stroke(style: StrokeStyle(lineWidth: 1.8, lineCap: .round, lineJoin: .round))
                    .frame(width: 20, height: 20)
                    .foregroundStyle(mark == .partial ? Color.warn : mark == .empty ? Color.dimmed : Color.pine)
            }
        }
        .frame(width: 28, height: 28)
        .foregroundStyle(Color.pine)
        .contentShape(Circle())
    }
}

// Both the full and collapsed indicators have a fixed footprint; the content
// area never participates in status transitions.
struct SidebarActivity: View {
    @Environment(Notebook.self) var book
    @Environment(\.accessibilityReduceMotion) private var reduced
    @ViewState private var details = false
    var compact = false

    private enum State: Equatable {
        case idle, working, problem, success
    }

    private var state: State {
        if book.dialog != nil { return .idle }
        if book.queue != nil || book.busy != nil { return .working }
        if book.problem != nil { return .problem }
        return book.notice == nil ? .idle : .success
    }

    var body: some View {
        ZStack {
            switch state {
            case .working:
                if compact {
                    ActivityArc(size: 10)
                } else {
                    HStack(spacing: 10) {
                        if let queue = book.queue, queue.count > 1 {
                            Image(systemName: "text.viewfinder").accessibilityHidden(true)
                        }
                        ActivityArc()
                            .accessibilityElement(children: .ignore)
                            .accessibilityLabel(book.busy ?? tr("Распознавание"))
                            .help(book.busy ?? tr("Распознавание"))
                        if let queue = book.queue, queue.hasWaiting {
                            Spacer(minLength: 0)
                            Button { queue.stopRequested = true } label: {
                                Image(systemName: "stop.circle").font(.system(size: 21))
                                    .frame(width: 32, height: 32).contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .disabled(queue.stopRequested)
                            .opacity(queue.stopRequested ? 0.45 : 1)
                            .accessibilityLabel(tr("Остановить очередь"))
                            #if NAB_TESTS
                                .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { NativeTests.stopButton = $0 }
                            #endif
                            .help(tr("Остановить после текущего запроса"))
                        }
                    }.foregroundStyle(Color.pine)
                }
            case .problem:
                if compact {
                    Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(Color.warn)
                } else {
                    Button { details.toggle() } label: {
                        Image(systemName: "exclamationmark.triangle")
                            .foregroundStyle(Color.warn).frame(width: 32, height: 32)
                    }
                    .buttonStyle(.plain).accessibilityLabel(tr("Показать ошибку")).help(tr("Показать ошибку"))
                    .popover(isPresented: $details) {
                        VStack(alignment: .leading, spacing: 12) {
                            Text(tr(book.problem ?? "")).textSelection(.enabled)
                                .fixedSize(horizontal: false, vertical: true)
                            Button(tr("Закрыть")) {
                                details = false
                                book.problem = nil
                            }
                        }.padding(16).frame(width: 300, alignment: .leading)
                    }
                }
            case .success:
                Image(systemName: "checkmark.circle").foregroundStyle(Color.pine)
                    .accessibilityLabel(book.notice ?? tr("Готово")).help(book.notice ?? tr("Готово"))
            case .idle: EmptyView()
            }
        }
        .font(.system(size: compact ? 11 : 18, weight: .medium))
        .animation(reduced ? nil : .easeInOut(duration: 0.18), value: state)
        .onChange(of: state) { _, _ in details = false }
        .frame(maxWidth: compact ? 16 : .infinity, alignment: compact ? .center : .leading)
        .frame(height: compact ? 16 : 44)
        .background(compact && state != .idle ? Color.sheet : .clear, in: Circle())
    }
}
