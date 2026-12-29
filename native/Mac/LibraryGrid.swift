import SwiftUI

struct LibraryGrid: View {
    @Environment(Notebook.self) var book
    let library: LibraryIndex
    let width: CGFloat

    private var columnCount: Int { max(2, Int(width / 246)) }
    private var itemWidth: CGFloat {
        (width - 44 - 18 * CGFloat(columnCount - 1)) / CGFloat(columnCount)
    }

    var body: some View {
        let pages = book.pages
        let deleted = book.shelf == Shelf.trash ? library.archive.trashedBooks ?? [:] : [:]
        let trash = book.shelf == Shelf.trash && (!deleted.isEmpty || !pages.isEmpty)
        VStack(spacing: 0) {
            if !pages.isEmpty || trash {
                ZStack {
                    if book.canFilter && (book.selection.isEmpty || width >= 680) {
                        Picker(tr("Фильтр"), selection: Binding(get: { book.filter }, set: { book.setFilter($0) })) {
                            ForEach(LeafFilter.allCases, id: \.self) { filter in
                                Text(tr(filter.rawValue)).tag(filter)
                            }
                        }
                        .labelsHidden().pickerStyle(.segmented).frame(width: 276)
                    }
                    if !book.selection.isEmpty {
                        SelectionBar()
                    } else if trash {
                        TrashTools(compact: width < 660 && book.canFilter)
                    }
                }.padding(.horizontal, 18).frame(maxWidth: .infinity).frame(height: 52)
            }
            if pages.isEmpty && deleted.isEmpty {
                EmptyShelf(library: library)
            } else {
                ScrollViewReader { reader in
                    ScrollView {
                        ForEach(deleted.keys.sorted(), id: \.self) { id in
                            if let item = deleted[id] {
                                HStack {
                                    BookIcon(color: item.color, edge: 34)
                                    Text(item.name).lineLimit(1)
                                    Spacer()
                                    Button(tr("Восстановить")) { book.changeTrash(book: id) }
                                        .disabled(!book.canActivate)
                                }.padding(.horizontal, 22).padding(.vertical, 6)
                            }
                        }
                        LazyVGrid(
                            columns: Array(repeating: GridItem(.flexible(), spacing: 18), count: columnCount),
                            spacing: 20
                        ) {
                            ForEach(pages) { leaf in
                                LeafCard(leaf: leaf, width: itemWidth, library: library).id(leaf.id)
                            }
                        }
                        .padding(.horizontal, 22).padding(.top, 4).padding(.bottom, 24)
                    }
                    .onAppear { if let id = book.anchor { reader.scrollTo(id) } }
                    .onChange(of: book.anchor) { _, id in if let id { reader.scrollTo(id) } }
                    .onChange(of: book.shelf) { _, _ in
                        if let id = book.anchor { reader.scrollTo(id) }
                    }
                }
            }

        }
    }
}

private struct LeafCard: View {
    @Environment(Notebook.self) var book
    let leaf: Leaf
    let width: CGFloat
    let library: LibraryIndex
    @ViewState private var hovering = false
    @FocusState private var keyboardFocus: Bool

    var body: some View {
        let chosen = book.selection.contains(leaf.id)
        let focused = keyboardFocus || book.focusedID == leaf.id
        let mark = book.mark(for: leaf)
        let showBook = [Shelf.recent, Shelf.trash].contains(book.shelf)
        let name = library.name(leaf.info.book)
        Button {
            book.click(leaf, modifiers: NSApp.currentEvent?.modifierFlags ?? [])
        } label: {
            VStack(alignment: .leading, spacing: 7) {
                ZStack {
                    RoundedRectangle(cornerRadius: 13).fill(chosen ? Color.picked : Color.wash)
                    Thumbnail(leaf: leaf).padding(14)
                }
                .frame(height: min(325, max(158, width * (width < 220 ? 1.08 : 0.99))))
                .overlay {
                    RoundedRectangle(cornerRadius: 13)
                        .strokeBorder(
                            chosen ? Color.pine : hovering || focused ? Color.pine.opacity(0.55) : Color.faint,
                            lineWidth: chosen ? 2 : focused ? 1.5 : 0.8)
                }
                .overlay(alignment: .bottomLeading) {
                    if let number = leaf.info.number, !number.isEmpty {
                        Text(number).font(.callout.monospacedDigit().weight(.medium)).lineLimit(1)
                            .padding(.horizontal, 7).padding(.vertical, 3)
                            .background(Color.sheet.opacity(0.94), in: Capsule()).padding(7)
                    }
                }
                if showBook {
                    Text(name).font(.caption).foregroundStyle(Color.dimmed).lineLimit(1)
                        .padding(.horizontal, 3)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .focused($keyboardFocus)
        .accessibilityLabel(showBook ? "\(leaf.title), \(name)" : leaf.title)
        .accessibilityValue(mark.label)
        .accessibilityAddTraits(chosen ? .isSelected : [])
        .accessibilityAction(named: chosen ? tr("Снять выделение") : tr("Выбрать лист")) {
            book.click(leaf, modifiers: .command)
        }
        .overlay(alignment: .topTrailing) {
            ReadingBadge(leaf: leaf, mark: mark).padding(7)
        }
        .overlay(alignment: .topLeading) {
            if hovering || focused || !book.selection.isEmpty {
                Button {
                    let shift = NSApp.currentEvent?.modifierFlags.contains(.shift) == true
                    book.click(leaf, modifiers: shift ? .shift : .command)
                } label: {
                    Image(systemName: chosen ? "checkmark.circle.fill" : "circle")
                        .foregroundStyle(chosen ? Color.pine : Color.dimmed)
                        .font(.system(size: 19)).frame(width: 28, height: 28)
                        .background(Color.sheet, in: Circle())
                        .shadow(color: .black.opacity(0.12), radius: 2, y: 1)
                        .padding(7).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .help(chosen ? tr("Снять выделение") : tr("Выбрать лист"))
                .accessibilityLabel(chosen ? tr("Снять выделение") : tr("Выбрать лист"))
            }
        }
        .onHover { hovering = $0 }
        .contextMenu {
            let group = chosen ? book.selected : [leaf]
            Button(tr("Открыть лист")) { book.open(leaf) }
            Button(chosen ? tr("Снять выделение") : tr("Выбрать лист")) { book.click(leaf, modifiers: .command) }
            Divider()
            PageActions(leaves: group)
        }
    }
}

struct DestinationMenu: View {
    @Environment(Notebook.self) var book
    let leaves: [Leaf]

    var body: some View {
        ForEach([Shelf.inbox] + book.books, id: \.self) { id in
            if leaves.contains(where: { $0.info.book != id }) {
                Button(book.library?.name(id) ?? "") { book.edit("move", leaves, fields: ["book": id]) }
            }
        }
        if !book.books.isEmpty { Divider() }
        Button(tr("Новая тетрадь…")) { book.dialog = .book(nil, moving: leaves) }
    }
}

struct PageActions: View {
    @Environment(Notebook.self) var book
    let leaves: [Leaf]

    var body: some View {
        if let leaf = leaves.first {
            Group {
                if leaf.info.trashed {
                    Button(tr("Восстановить")) { book.edit("trash", leaves, fields: ["remove": false]) }
                } else if leaf.info.cover {
                    Button(tr("Вернуть обложку в тетрадь")) { book.edit("uncover", [leaf]) }
                } else {
                    Menu(tr("Перенести в")) { DestinationMenu(leaves: leaves) }
                    if leaves.count == 1 {
                        Button(tr("Номер листа…")) { book.dialog = .number(leaf) }
                        if leaf.info.book != Shelf.inbox {
                            Button(tr("Сделать обложкой")) { book.edit("cover", [leaf]) }
                        }
                    }
                    if !ReadingPlan.eligible(leaves, batch: leaves.count > 1).isEmpty {
                        Button(tr("Распознать…")) { book.dialog = .recognize(leaves, leaves.count > 1) }
                    }
                    Divider()
                    Button(tr("В корзину")) { book.edit("trash", leaves, fields: ["remove": true]) }
                }
            }.disabled(!book.canActivate)
            if leaves.count == 1 && leaf.frame.history > 0 {
                Divider()
                Button(tr("История разделений…")) { book.dialog = .versions(leaf) }
                    .disabled(book.queue != nil)
            }
        }
    }
}

private struct SelectionBar: View {
    @Environment(Notebook.self) var book

    var body: some View {
        let chosen = book.selected
        let all = chosen.count == book.pages.count
        HStack(spacing: 4) {
            Tool(all ? tr("Снять выделение") : tr("Выбрать все  ⌘A"), all ? "checkmark.square.fill" : "square") {
                if all { book.clearSelection() } else { book.selectAll() }
            }
            Spacer(minLength: 1)
            Group {
                if book.shelf == Shelf.trash {
                    Tool(tr("Восстановить"), "arrow.uturn.backward") {
                        book.edit("trash", chosen, fields: ["remove": false])
                    }
                } else {
                    Menu {
                        DestinationMenu(leaves: chosen)
                    } label: {
                        Image(systemName: "folder").font(.system(size: 16)).frame(width: 30, height: 32)
                    }
                    .fixedSize().menuStyle(.borderlessButton).menuIndicator(.hidden)
                    .accessibilityLabel(tr("Перенести")).help(tr("Перенести"))
                    Tool(tr("Распознать"), "text.viewfinder") { book.dialog = .recognize(chosen, true) }
                        .disabled(ReadingPlan.eligible(chosen, batch: true).isEmpty)
                    Tool(tr("В корзину"), "trash") { book.edit("trash", chosen, fields: ["remove": true]) }
                }
            }.disabled(chosen.isEmpty || !book.canActivate)
            Tool(tr("Снять выделение  Esc"), "xmark", action: book.clearSelection)
        }
    }
}

private struct EmptyShelf: View {
    @Environment(Notebook.self) var book
    let library: LibraryIndex

    var body: some View {
        VStack(spacing: 12) {
            if book.shelf == Shelf.trash {
                Image(systemName: "trash").font(.largeTitle).foregroundStyle(Color.dimmed)
                Text(tr("Корзина пуста")).font(.title3.weight(.medium))
                Text(tr("Удалённые листы можно будет восстановить.")).foregroundStyle(Color.dimmed)
            } else if book.isBook {
                if let cover = library.covers[book.shelf] {
                    Button {
                        book.open(cover)
                    } label: {
                        Thumbnail(leaf: cover).frame(width: 105, height: 136)
                    }.buttonStyle(.plain).help(tr("Открыть обложку"))
                } else {
                    BookIcon(color: library.archive.books[book.shelf]?.color ?? "moss", edge: 66)
                }
                Text(tr("В тетради пока нет листов")).font(.title3.weight(.medium))
                Text(tr("Новые сканы попадают в «Стопку». Оттуда их можно перенести в эту тетрадь."))
                    .foregroundStyle(Color.dimmed).frame(maxWidth: 320)
                if library.count(Shelf.inbox) > 0 {
                    Button(tr("Открыть стопку")) { book.go(Shelf.inbox) }.controlSize(.large)
                }
            }
        }
        .multilineTextAlignment(.center).padding(18).frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

private struct TrashTools: View {
    @Environment(Notebook.self) var book
    @ViewState private var clear = false
    let compact: Bool
    var body: some View {
        HStack {
            Spacer()
            if compact {
                Tool(tr("Очистить корзину…"), "trash.slash") { clear = true }
            } else {
                Button(tr("Очистить корзину…"), role: .destructive) { clear = true }
            }
        }
        .disabled(!book.canActivate)
        .alert(tr("Очистить корзину?"), isPresented: $clear) {
            Button(tr("Отмена"), role: .cancel) {}
            Button(tr("Удалить навсегда"), role: .destructive) { book.changeTrash() }
        } message: {
            Text(tr("Тетради, листы и тексты из корзины будут удалены безвозвратно. При синхронизации они исчезнут и на телефоне."))
        }
    }
}
