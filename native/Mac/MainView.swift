import SwiftUI

struct MainView: View {
    @Environment(Notebook.self) var book

    var body: some View {
        @Bindable var state = book
        GeometryReader { geometry in
            let width = geometry.size.width
            let side = max(216, min(236, width * 0.213))
            let contentWidth = width - (book.sidebarShown ? side + 1 : 0)
            Group {
                if let scanner = book.camera {
                    ScannerView(scanner: scanner)
                } else if let library = book.library {
                    HStack(spacing: 0) {
                        if book.sidebarShown {
                            Sidebar(library: library).frame(width: side)
                            Divider()
                        }
                        VStack(spacing: 0) {
                            MainToolbar(width: contentWidth)
                            Divider()
                            if let leaf = book.page {
                                Reader(leaf: leaf, width: contentWidth)
                            } else {
                                LibraryGrid(library: library, width: contentWidth)
                            }
                        }.frame(maxWidth: .infinity, maxHeight: .infinity)
                    }
                } else {
                    VStack(spacing: 14) {
                        Image(systemName: "books.vertical").font(.system(size: 42)).foregroundStyle(Color.pine)
                        if let issue = book.problem {
                            Text(tr(issue)).multilineTextAlignment(.center)
                            Button(tr("Повторить"), action: book.start)
                        } else {
                            ProgressView().controlSize(.small)
                            Text(tr("Открываем тетради…")).foregroundStyle(.secondary)
                        }
                    }.frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
        }
        .background(Color.sheet)
        .ignoresSafeArea()
        .tint(Color.pine)
        .sheet(item: $state.dialog) { dialog in
            DialogView(dialog: dialog).environment(book)
                .tint(Color.pine)
                .interactiveDismissDisabled()
        }
        .task(id: book.notice) {
            guard book.notice != nil else { return }
            do {
                try await Task.sleep(for: .seconds(4))
                book.notice = nil
            } catch {}
        }
    }
}

private struct Sidebar: View {
    @Environment(Notebook.self) var book
    let library: LibraryIndex
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Spacer()
                Tool(tr("Скрыть боковую панель"), "sidebar.left") { book.sidebarShown = false }
            }.padding(.top, 23).padding(.trailing, 4).frame(height: 66)
            ScrollView {
                VStack(alignment: .leading, spacing: 3) {
                    section(tr("Подборки"))
                    if library.count(Shelf.inbox) > 0 {
                        row(Shelf.inbox, icon: "square.stack.3d.up")
                    }
                    row(Shelf.recent, icon: "clock")
                    HStack {
                        section(tr("Тетради"))
                        Spacer()
                        if !book.books.isEmpty {
                            Tool(tr("Новая тетрадь"), "plus") { book.dialog = .book(nil) }.disabled(!book.canActivate)
                        }
                    }.padding(.top, 14)
                    if book.books.isEmpty {
                        Button {
                            book.dialog = .book(nil)
                        } label: {
                            Label(tr("Новая тетрадь"), systemImage: "book.closed")
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }.buttonStyle(ToolStyle()).disabled(!book.canActivate)
                    } else {
                        ForEach(book.books, id: \.self) { id in
                            row(id).contextMenu {
                                Button(tr("Изменить тетрадь…")) { book.dialog = .book(id) }.disabled(!book.canActivate)
                                favoriteButton(id)
                                Divider()
                                Button(tr("В корзину"), role: .destructive) { book.changeTrash(book: id, remove: true) }
                                    .disabled(!book.canActivate)
                            }
                        }
                    }
                }.padding(.horizontal, 1)
            }
            Spacer(minLength: 10)
            if library.archive.skipped > 0 {
                Label(tr("Пропущено серий · %@", String(library.archive.skipped)), systemImage: "exclamationmark.triangle")
                    .font(.caption).foregroundStyle(Color.warn).padding(8)
                    .help(tr("Не все данные архива удалось прочитать. Исходные файлы сохранены."))
            }
            HStack(spacing: 6) {
                SidebarActivity()
                WifiButton()
            }.padding(.horizontal, 10)
            Divider().padding(.horizontal, 9).padding(.bottom, 8)
            row(Shelf.trash, icon: "trash")
        }
        .padding(.horizontal, 10).padding(.bottom, 12).background(Color.sidebar)
    }

    private func favoriteButton(_ id: String) -> some View {
        Button(book.favorites.contains(id) ? tr("Убрать из избранного") : tr("В избранное")) { book.toggleFavorite(id) }
    }

    private func section(_ title: String) -> some View {
        Text(title).font(.system(size: 12, weight: .semibold)).foregroundStyle(Color.dimmed)
            .padding(.leading, 10).frame(minHeight: 26)
    }

    private func row(_ id: String, icon: String? = nil) -> some View {
        ShelfRow(id: id, icon: icon, library: library)
    }
}

private struct ShelfRow: View {
    @Environment(Notebook.self) var book
    let id: String
    var icon: String?
    let library: LibraryIndex
    @ViewState private var hover = false

    var body: some View {
        let active = book.shelf == id
        let count = library.count(id) + (id == Shelf.trash ? (library.archive.trashedBooks?.count ?? 0) : 0)
        Button {
            book.go(id)
        } label: {
            HStack(spacing: 7) {
                Group {
                    if let icon {
                        Image(systemName: icon).foregroundStyle(Color.pine).font(.system(size: 16, weight: .medium))
                    } else if let cover = library.covers[id] {
                        Thumbnail(leaf: cover).frame(width: 17, height: 22)
                    } else {
                        BookIcon(color: library.archive.books[id]?.color ?? "moss")
                    }
                }.frame(width: 19)
                Text(library.name(id)).lineLimit(1).fontWeight(active ? .semibold : .regular).minimumScaleFactor(
                    0.88)
                if book.favorites.contains(id) {
                    Image(systemName: "star.fill").font(.caption2).foregroundStyle(Color.dimmed)
                }
                Spacer(minLength: 1)
                Text(String(count)).font(.callout.monospacedDigit()).foregroundStyle(Color.dimmed)
            }
            .padding(.horizontal, 10).frame(height: 37)
            .background(
                active ? Color.picked : hover ? Color.primary.opacity(0.055) : Color.clear,
                in: RoundedRectangle(cornerRadius: 9)
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(active ? .isSelected : [])
        .help(library.name(id))
        .onHover { hover = $0 }
    }
}

private struct MainToolbar: View {
    @Environment(Notebook.self) var book
    let width: CGFloat

    var body: some View {
        HStack(spacing: 5) {
            if !book.sidebarShown {
                Tool(tr("Показать боковую панель"), "sidebar.left") { book.sidebarShown = true }
                    .overlay(alignment: .topTrailing) {
                        SidebarActivity(compact: true).offset(x: 3, y: -2)
                            .allowsHitTesting(false).accessibilityHidden(true)
                    }
                    .accessibilityValue(book.problem != nil ? tr("Ошибка") :
                        book.queue != nil ? tr("Распознавание") : book.busy ?? book.notice ?? "")
                WifiButton()
            }
            if book.page != nil {
                Tool(tr("К миниатюрам  ⌘["), "chevron.left", action: book.back)
            }
            VStack(alignment: .leading, spacing: 1) {
                Text(book.title).font(.system(size: 17, weight: .semibold)).lineLimit(1)
                if let current = book.page {
                    let position = book.pageIndex.map { tr("  ·  %@ из %@", String($0 + 1), String(book.pages.count)) } ?? ""
                    Text(current.title + position).font(.caption).foregroundStyle(Color.dimmed).lineLimit(1)
                }
            }
            .help(book.title)
            .padding(.leading, book.page == nil && book.sidebarShown ? 6 : 0)
            if book.isBook && book.page == nil {
                Menu {
                    Button(tr("Изменить тетрадь…")) { book.dialog = .book(book.shelf) }.disabled(!book.canActivate)
                    Button(book.favorites.contains(book.shelf) ? tr("Убрать из избранного") : tr("В избранное")) {
                        book.toggleFavorite(book.shelf)
                    }
                    if let cover = book.library?.covers[book.shelf] {
                        Button(tr("Открыть обложку")) { book.open(cover) }
                        Button(tr("Вернуть обложку в тетрадь")) { book.edit("uncover", [cover]) }
                            .disabled(!book.canActivate)
                    }
                } label: {
                    Image(systemName: "ellipsis.circle").font(.system(size: 15))
                }.menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize().help(tr("Действия с тетрадью"))
            }
            Spacer(minLength: 0)
            if let page = book.page {
                Tool(tr("Предыдущий лист  ←"), "chevron.left") { book.step(-1) }.disabled((book.pageIndex ?? 0) <= 0)
                    #if NAB_TESTS
                        .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: {
                            NativeTests.previousButton = $0
                        }
                    #endif
                Tool(tr("Следующий лист  →"), "chevron.right") { book.step(1) }
                    .disabled(page.info.cover || (book.pageIndex ?? book.pages.count) + 1 >= book.pages.count)
                    #if NAB_TESTS
                        .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: {
                            NativeTests.nextButton = $0
                        }
                    #endif
                Divider().frame(height: 17).padding(.horizontal, 2)
            }
            Group {
                Tool(tr("Сканировать"), "viewfinder", label: width >= (book.page == nil ? 605 : 765)) { book.scan() }
                Tool(
                    tr("Открыть фото"), "photo", label: width >= (book.page == nil ? 700 : 845),
                    action: book.choosePhoto)
                Tool(tr("Настройки  ⌘,"), "gearshape") { book.dialog = .settings }
            }.disabled(!book.canActivate)
        }
        .padding(.horizontal, 16).padding(.top, 23).frame(height: 70)
    }
}
