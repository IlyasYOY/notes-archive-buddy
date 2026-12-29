import SwiftUI

struct Reader: View {
    @Environment(Notebook.self) var book
    let leaf: Leaf
    let width: CGFloat

    var body: some View {
        @Bindable var state = book
        VStack(spacing: 0) {
            HStack(spacing: width < 470 ? 2 : 6) {
                Picker(tr("Просмотр"), selection: $state.readingMode) {
                    ForEach(ReadingMode.allCases, id: \.self) { mode in
                        Text(tr(mode.rawValue)).tag(mode)
                    }
                }
                .labelsHidden().pickerStyle(.segmented).frame(width: 262)
                Spacer(minLength: 0)
                if leaf.editable {
                    if width >= 542 {
                        Tool(tr("Номер листа"), "number") { book.dialog = .number(leaf) }.disabled(!book.canActivate)
                    }
                    if book.readingMode == .scan {
                        Tool(tr("Повернуть влево на 90°"), "rotate.left") { book.rotate(leaf) }
                            .disabled(!book.canActivate)
                            #if NAB_TESTS
                                .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: {
                                    NativeTests.rotateButton = $0
                                }
                            #endif
                    }
                    if width > 604 {
                        Menu(tr("Перенести")) { DestinationMenu(leaves: [leaf]) }.fixedSize().disabled(
                            !book.canActivate)
                    }
                    if book.readingMode != .text {
                        Tool(tr("Распознать"), "text.viewfinder", label: width > 706) {
                            book.dialog = .recognize([leaf], false)
                        }.disabled(!book.canActivate)
                    }
                } else {
                    let trash = leaf.info.trashed
                    Tool(trash ? tr("Восстановить") : tr("Вернуть в тетрадь"), "arrow.uturn.backward", label: width > 500) {
                        if trash {
                            book.edit("trash", [leaf], fields: ["remove": false])
                        } else {
                            book.edit("uncover", [leaf])
                        }
                    }.disabled(!book.canActivate)
                }
                Menu {
                    PageActions(leaves: [leaf])
                } label: {
                    Image(systemName: "ellipsis.circle").font(.system(size: 16)).frame(width: 25)
                }.fixedSize().menuStyle(.borderlessButton).menuIndicator(.hidden).help(tr("Действия с листом"))
            }
            .padding(.horizontal, 17).frame(height: 53)
            Divider()
            if book.readingMode == .text {
                TextPane(leaf: leaf).id(leaf.contentID)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ScanPane(leaf: leaf, original: book.readingMode == .original)
                    .id(leaf.contentID + (book.readingMode == .original ? "/original" : "/scan"))
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
    }
}

private struct ScanPane: View {
    @Environment(Notebook.self) var book
    let leaf: Leaf
    let original: Bool
    @ViewState private var image: NSImage?
    @ViewState private var failure: String?
    @ViewState private var scale = 1.0
    @GestureState private var magnification = 1.0

    var body: some View {
        VStack(spacing: 0) {
            Group {
                if let image {
                    GeometryReader { proxy in
                        let area = proxy.size
                        let factor = min(
                            (area.width - 40) / image.size.width, (area.height - 36) / image.size.height)
                        let zoom = max(1, min(5, scale * magnification)) * max(0.01, factor)
                        ScrollView([.horizontal, .vertical]) {
                            Image(nsImage: image).resizable().interpolation(.high)
                                .frame(width: image.size.width * zoom, height: image.size.height * zoom)
                                .shadow(color: .black.opacity(0.16), radius: 4, y: 2)
                                .padding(12)
                                .frame(minWidth: area.width, minHeight: area.height)
                                .onTapGesture(count: 2) { scale = scale == 1 ? 2 : 1 }
                                .accessibilityLabel(original ? tr("Исходный кадр") : leaf.title)
                        }
                        .defaultScrollAnchor(.center)
                        .gesture(
                            MagnifyGesture().updating($magnification) { value, state, _ in
                                state = value.magnification
                            }.onEnded { scale = min(5, max(1, scale * $0.magnification)) })
                    }
                } else if let failure {
                    Text(tr(failure)).foregroundStyle(Color.warn).padding(14)
                } else {
                    ProgressView().controlSize(.small)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            HStack(spacing: 2) {
                Text(original ? tr("Исходный кадр") : book.library?.name(leaf.info.book) ?? "")
                    .font(.callout).foregroundStyle(Color.dimmed).lineLimit(1).padding(.leading, 8)
                if !original && leaf.info.coverHint && leaf.editable && leaf.info.book != Shelf.inbox {
                    Tool(tr("Сделать обложкой"), "book.closed") { book.edit("cover", [leaf]) }
                        .disabled(!book.canActivate)
                }
                Spacer(minLength: 1)
                Tool(tr("Уменьшить"), "minus.magnifyingglass") { scale = max(1, scale / 1.35) }.disabled(scale <= 1)
                Button(scale == 1 ? tr("Вписать") : "\(Int(scale * 100)) %") { scale = 1 }
                    .buttonStyle(.plain).font(.callout.monospacedDigit()).frame(minWidth: 50)
                    .help(tr("Вписать в окно"))
                Tool(tr("Увеличить"), "plus.magnifyingglass") { scale = min(5, scale * 1.35) }.disabled(scale >= 5)
            }.padding(.horizontal, 10).padding(.bottom, 8)
        }
        .background(Color.wash)
        .task {
            do {
                let data = try await book.image(leaf, view: original ? "original" : leaf.scan)
                try Task.checkCancellation()
                guard let loaded = NSImage(data: data) else {
                    throw NotebookError("Не удалось открыть изображение.")
                }
                image = loaded
                if !original {
                    let digest = await fingerprint(data)
                    if !Task.isCancelled { book.displayed = (leaf.contentID, digest) }
                }
            } catch { if !Task.isCancelled { failure = error.localizedDescription } }
        }
    }
}

struct CopyButton: View {
    var text: String
    @ViewState private var copied = false
    var body: some View {
        Tool(copied ? tr("Скопировано") : tr("Скопировать Markdown"), copied ? "checkmark" : "doc.on.doc") {
            let pasteboard = NSPasteboard.general
            pasteboard.clearContents()
            copied = pasteboard.setString(text, forType: .string)
        }
        .disabled(text.isEmpty)
        .task(id: copied) {
            if copied {
                try? await Task.sleep(for: .seconds(2))
                copied = false
            }
        }
    }
}

struct MarkdownSource: View {
    let text: String
    var body: some View {
        ScrollView {
            Text(verbatim: text)
                .font(.system(size: 14, design: .monospaced))
                .lineSpacing(5).textSelection(.enabled)
                .frame(maxWidth: 760, alignment: .topLeading).padding(20)
                .frame(maxWidth: .infinity)
        }
    }
}

private struct TextPane: View {
    @Environment(Notebook.self) var book
    let leaf: Leaf
    @ViewState private var records: [Transcript]?
    @ViewState private var index = 0
    @ViewState private var failure: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let records, records.indices.contains(index) {
                let current = records[index]
                HStack {
                    Text("Markdown").fontWeight(.semibold)
                    Spacer()
                    if records.count > 1 {
                        Picker(tr("Запись"), selection: $index) {
                            ForEach(records.indices, id: \.self) { i in
                                let model = records[i].model
                                Text("\(records.count - i) · \(book.archive?.models[model]?.label ?? model)")
                                    .tag(i)
                            }
                        }.labelsHidden().fixedSize()
                    }
                    CopyButton(text: current.text)
                }.padding(.horizontal, 17).padding(.vertical, 8)
                Divider()
                if current.incomplete {
                    Label(tr("Ответ неполный"), systemImage: "exclamationmark.triangle")
                        .foregroundStyle(Color.warn).padding(.horizontal, 20).padding(.top, 12)
                }
                if current.text.isEmpty {
                    Text(tr("Модель не нашла текста на листе.")).foregroundStyle(.secondary).padding(20)
                    Spacer()
                } else {
                    MarkdownSource(text: current.text).id(records.count - index)
                }
                Divider()
                HStack {
                    Text(book.archive?.models[current.model]?.label ?? current.model).lineLimit(1)
                    Spacer()
                    if leaf.editable {
                        Button(tr("Распознать снова…")) { book.dialog = .recognize([leaf], false) }
                            .disabled(!book.canActivate)
                    }
                }.font(.callout).foregroundStyle(Color.dimmed).padding(.horizontal, 18).frame(height: 48)
            } else {
                VStack(spacing: 12) {
                    if let failure {
                        Text(tr(failure)).foregroundStyle(Color.warn)
                    } else if records == nil {
                        ProgressView().controlSize(.small)
                    } else {
                        Image(systemName: "text.alignleft").font(.title).foregroundStyle(Color.pine)
                        Text(tr("Текста пока нет")).font(.headline)
                        if leaf.editable {
                            Text(
                                tr("Для распознавания скан этого листа и инструкции будут отправлены в OpenAI. Запрос платный.")
                            )
                            .foregroundStyle(Color.dimmed).frame(maxWidth: 300)
                            Button(tr("Распознать…")) { book.dialog = .recognize([leaf], false) }
                                .controlSize(.large).disabled(!book.canActivate)
                        }
                    }
                }.multilineTextAlignment(.center).padding(18).frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .task(id: book.historyRevision[leaf.contentID]) {
            guard let archive = book.archive else { return }
            do {
                let history = try await book.processor.call("history", leaf.args(archive.access), as: History.self)
                if Task.isCancelled { return }
                if let previous = records, index > 0, history.records.count >= previous.count {
                    index += history.records.count - previous.count
                } else {
                    index = 0
                }
                failure = nil
                records = history.records
            } catch { if !Task.isCancelled { failure = error.localizedDescription } }
        }
    }
}
