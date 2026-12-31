import SwiftUI

struct PhotoForm: View {
    @Environment(Notebook.self) var book
    let data: Data
    @ViewState private var preview: PhotoPreview
    @ViewState private var corners: [[Double]]
    @ViewState private var mode: String
    @ViewState private var turning = false

    init(data: Data, preview: PhotoPreview) {
        self.data = data
        _preview = ViewState(initialValue: preview)
        _mode = ViewState(initialValue: preview.singleOnly == true ? "single" : "auto")
        _corners = ViewState(initialValue: preview.corners ?? PhotoPreview.full)
    }

    private func rotate(_ angle: Int) {
        guard !turning else { return }
        turning = true
        book.problem = nil
        Task {
            defer { turning = false }
            do {
                let next = try await book.processor.call(
                    "photo",
                    ["rotation": (preview.rotation + angle + 360) % 360, "orient": false,
                     "singleOnly": preview.singleOnly == true],
                    data: data, as: PhotoPreview.self)
                let adjusted = corners.map { p in angle > 0 ? [1 - p[1], p[0]] : [p[1], 1 - p[0]] }
                preview = next
                corners = adjusted
            } catch { book.problem = error.localizedDescription }
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(tr("Границы снимка")).font(.title2.weight(.semibold))
                Spacer()
                if preview.singleOnly != true {
                    // Explicit legacy file import retains its historical layouts.
                    Picker(tr("Формат"), selection: $mode) {
                        Text(tr("Авто")).tag("auto")
                        Text(tr("Один лист")).tag("single")
                        Text(tr("Разворот")).tag("spread")
                    }.labelsHidden().pickerStyle(.segmented).frame(width: 260)
                }
            }
            Text(
                preview.singleOnly == true
                    ? tr("Разметь один лист или оставь исходное фото целиком.")
                    : preview.corners == nil
                        ? tr("Границы не найдены. Перетащи четыре угла или оставь всё фото.")
                        : tr("Перетащи углы рамки к краям бумаги.")
            )
            .foregroundStyle(Color.dimmed)
            CroppingArea(data: preview.preview, corners: $corners)
                .frame(height: 348).background(Color.wash, in: RoundedRectangle(cornerRadius: 12))
                .overlay { if turning { ProgressView() } }
            HStack(spacing: 7) {
                Tool(tr("Повернуть влево"), "rotate.left") { rotate(-90) }
                Tool(tr("Повернуть вправо"), "rotate.right") { rotate(90) }
                Button(tr("Всё фото")) { corners = PhotoPreview.full }
                if let detected = preview.corners {
                    Button(tr("Найденные края")) { corners = detected }
                }
                Spacer()
                Text("\(String(preview.width)) × \(String(preview.height))").font(.callout).foregroundStyle(
                    Color.dimmed)
            }
            DialogButtons(save: tr("В стопку"), cancel: { book.cancelPhoto(preview) }) {
                book.prepare(preview, corners: corners, mode: mode)
            }
        }
        .disabled(turning).padding(22).frame(width: 670)
    }
}

private struct CroppingArea: View {
    let data: Data
    @Binding var corners: [[Double]]

    private func bounds(_ source: CGSize, in target: CGSize) -> CGRect {
        let k = min((target.width - 36) / source.width, (target.height - 36) / source.height)
        let w = source.width * k
        let h = source.height * k
        return CGRect(x: (target.width - w) / 2, y: (target.height - h) / 2, width: w, height: h)
    }

    var body: some View {
        GeometryReader { proxy in
            if let image = NSImage(data: data) {
                let box = bounds(image.size, in: proxy.size)
                let points = corners.map {
                    CGPoint(x: box.minX + $0[0] * box.width, y: box.minY + $0[1] * box.height)
                }
                ZStack(alignment: .topLeading) {
                    Image(nsImage: image).resizable().frame(width: box.width, height: box.height)
                        .position(x: box.midX, y: box.midY)
                    Canvas { context, _ in
                        var polygon = Path()
                        polygon.addLines(points)
                        polygon.closeSubpath()
                        var outside = Path(box)
                        outside.addPath(polygon)
                        context.fill(outside, with: .color(.black.opacity(0.38)), style: FillStyle(eoFill: true))
                        context.stroke(polygon, with: .color(.white), lineWidth: 3)
                        context.stroke(polygon, with: .color(Color.pine), lineWidth: 2)
                    }
                    ForEach(points.indices, id: \.self) { i in
                        Circle().fill(.white).frame(width: 15, height: 15)
                            .overlay { Circle().stroke(Color.pine, lineWidth: 2.5) }
                            .shadow(color: .black.opacity(0.3), radius: 2)
                            .frame(width: 34, height: 34).contentShape(Circle())
                            .position(points[i])
                            .gesture(
                                DragGesture(minimumDistance: 0, coordinateSpace: .named("crop"))
                                    .onChanged { event in
                                        corners[i] = [
                                            min(1, max(0, (event.location.x - box.minX) / box.width)),
                                            min(1, max(0, (event.location.y - box.minY) / box.height)),
                                        ]
                                    }
                            )
                            .accessibilityLabel(tr("Угол %@", String(i + 1)))
                    }
                }.coordinateSpace(name: "crop")
            }
        }
    }
}

struct VersionsForm: View {
    @Environment(Notebook.self) var book
    let leaf: Leaf
    @ViewState private var version = 0
    @ViewState private var result: Previous?
    @ViewState private var failure: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 13) {
            HStack {
                Text(tr("До разделения")).font(.title2.weight(.semibold))
                Spacer()
                Picker(tr("Версия"), selection: $version) {
                    ForEach(0..<leaf.frame.history, id: \.self) { index in
                        Text(String(leaf.frame.history - index)).tag(index)
                    }
                }.fixedSize()
            }
            ScrollView {
                if let result {
                    ForEach(result.pages.indices, id: \.self) { i in
                        let page = result.pages[i]
                        HStack(alignment: .top, spacing: 16) {
                            if let image = NSImage(data: page.image) {
                                Image(nsImage: image).resizable().scaledToFit().frame(width: 177, height: 222)
                            }
                            VStack(alignment: .leading, spacing: 8) {
                                Text(page.number.map { tr("Лист ") + $0 } ?? tr("Без номера")).font(.headline)
                                if page.texts.isEmpty { Text(tr("Без текста")).foregroundStyle(Color.dimmed) }
                                ForEach(page.texts.indices, id: \.self) { j in
                                    HStack {
                                        Text("Markdown · \(page.texts.count - j)").foregroundStyle(.secondary)
                                        Spacer()
                                        CopyButton(text: page.texts[j])
                                    }
                                    Text(verbatim: page.texts[j]).font(.body.monospaced()).textSelection(.enabled)
                                }
                            }.frame(maxWidth: .infinity, alignment: .leading)
                        }.padding(10)
                        Divider()
                    }
                } else if let failure {
                    Text(tr(failure)).foregroundStyle(Color.warn)
                } else {
                    ProgressView().controlSize(.small)
                }
            }.frame(height: 390)
            HStack {
                Spacer()
                Button(tr("Закрыть")) { book.dialog = nil }.keyboardShortcut(.cancelAction).controlSize(.large)
            }
        }
        .padding(22).frame(width: 640)
        .task(id: version) {
            guard let archive = book.archive else { return }
            result = nil
            failure = nil
            var args = leaf.args(archive.access)
            args["index"] = version
            do {
                let previous = try await book.processor.call("previous", args, as: Previous.self)
                if !Task.isCancelled { result = previous }
            } catch { if !Task.isCancelled { failure = error.localizedDescription } }
        }
    }
}
