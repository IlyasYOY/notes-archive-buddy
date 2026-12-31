import AppKit
import Observation
import UniformTypeIdentifiers

enum Dialog: Identifiable {
    case settings
    case book(String?, moving: [Leaf] = [])
    case number(Leaf)
    case versions(Leaf)
    case photo(Data, PhotoPreview)
    case recognize([Leaf], Bool)
    case unsaved(Transcript)

    var id: String {
        switch self {
        case .settings: "settings"
        case .book: "book"
        case .number: "number"
        case .versions: "versions"
        case .photo: "photo"
        case .recognize: "recognize"
        case .unsaved: "unsaved"
        }
    }
}

struct ShelfPosition {
    var filter: LeafFilter = .all
    var anchors: [LeafFilter: String] = [:]
    var focused: Set<LeafFilter> = []
}

enum ReadingMode: String, CaseIterable {
    case scan = "Скан"
    case text = "Текст"
    case original = "Оригинал"
}

@Observable @MainActor
final class Notebook {
    let processor: Processor
    let wifi = WifiSync()
    @ObservationIgnored let defaults: UserDefaults
    @ObservationIgnored let thumbnails = NSCache<NSString, NSImage>()
    @ObservationIgnored private var operation: Task<Void, Never>?
    var library: LibraryIndex?
    var shelf = Shelf.recent
    var positions: [String: ShelfPosition] = [:]
    var favorites: Set<String>
    var sidebarShown = true
    var openedID: String?
    var selection = Set<String>()
    // Only identifiers are pinned. Images, numbers and status always use the latest archive.
    private var filteredIDs: [String]?
    var readingMode: ReadingMode = .scan
    var dialog: Dialog? {
        didSet {
            problem = nil
            notice = nil
        }
    }
    var problem: String?
    var notice: String?
    var busy: String?
    var pickerOpen = false
    var closing = false
    var queue: ReadingQueue?
    var camera: Scanner?
    var historyRevision: [String: Int] = [:]
    var readingErrors: [String: String] = [:]
    var displayed: (id: String, digest: String)?

    init(processor: Processor, defaults: UserDefaults = .standard) {
        self.processor = processor
        self.defaults = defaults
        self.favorites = Set(defaults.stringArray(forKey: "favoriteBooks") ?? [])
        thumbnails.totalCostLimit = 48 << 20
        thumbnails.countLimit = 240
    }

    var archive: Archive? { library?.archive }
    var books: [String] { library?.books(favorites: favorites) ?? [] }
    var isBook: Bool { Shelf.isBook(shelf) }
    var title: String { library?.name(shelf) ?? tr("Тетради") }
    var page: Leaf? { openedID.flatMap { library?.byID[$0] } }
    var filter: LeafFilter { positions[shelf]?.filter ?? .all }
    var focusedID: String? { positions[shelf]?.focused.contains(filter) == true ? anchor : nil }
    var anchor: String? {
        get { positions[shelf]?.anchors[filter] }
        set {
            let current = filter
            positions[shelf, default: ShelfPosition()].anchors[current] = newValue
        }
    }
    var pages: [Leaf] {
        guard let library else { return [] }
        if let filteredIDs { return filteredIDs.compactMap { library.byID[$0] } }
        return library.pages(in: shelf)
    }

    // Keep the active partition while an answer arrives. Changing filters or
    // returning to this shelf recomputes both groups from the complete list.
    var canFilter: Bool { filteredIDs != nil || library?.canFilter(shelf) == true }

    private func resolveFilter(_ requested: LeafFilter) {
        guard let library else { return }
        let next = requested != .all && library.canFilter(shelf) ? requested : .all
        positions[shelf, default: ShelfPosition()].filter = next
        filteredIDs = next == .all ? nil : library.pages(in: shelf, filter: next).map(\.id)
    }
    var selected: [Leaf] { pages.filter { selection.contains($0.id) } }
    var canEdit: Bool {
        library != nil && busy == nil && !closing && !pickerOpen && queue == nil && camera == nil
    }
    var canActivate: Bool { canEdit && dialog == nil }
    var canNavigate: Bool { camera == nil && dialog == nil && !pickerOpen && !closing }
    var pageIndex: Int? { pages.firstIndex { $0.id == openedID } }

    func start() {
        guard busy == nil, library == nil else { return }
        let retry = problem != nil
        perform(tr("Открываем архив…")) {
            if retry { await self.processor.retryStartup() }
            try await self.reload()
            self.go(self.firstShelf)
        }
    }

    var firstShelf: String {
        if let library, library.count(Shelf.inbox) > 0 { return Shelf.inbox }
        return books.first ?? Shelf.recent
    }

    func reload() async throws {
        let snapshot = try await processor.call("library", as: Archive.self)
        let index = LibraryIndex(snapshot)
        let changed = library?.pages(in: shelf).map(\.id) != index.pages(in: shelf).map(\.id)
        library = index
        if changed { resolveFilter(filter) }
        selection.formIntersection(pages.map(\.id))
        if let openedID, library?.byID[openedID] == nil { self.openedID = nil }
    }

    func reloadAfterExchange() async throws {
        try await reload()
        if isBook && archive?.books[shelf] == nil || shelf == Shelf.inbox && library?.count(shelf) == 0 {
            if let current = page {
                shelf = current.info.trashed ? Shelf.trash : current.info.book
                resolveFilter(.all)
                anchor = current.id
            } else {
                go(firstShelf)
            }
        }
        if let leaf = page {
            historyRevision[leaf.id, default: 0] += 1
            if !pages.contains(where: { $0.id == leaf.id }) && !leaf.info.cover {
                shelf = leaf.info.trashed ? Shelf.trash : leaf.info.book
                resolveFilter(.all)
                anchor = leaf.id
            }
        } else {
            resolveFilter(filter)
        }
    }

    func changeTrash(book id: String? = nil, remove: Bool = false) {
        guard canActivate, let archive else { return }
        var args = archive.credentials
        if let id { args["book"] = id; args["remove"] = remove }
        else { args["action"] = "empty" }
        perform(tr("Обновляем корзину…")) { [self] in
            try await processor.apply("trash-sync", args)
            try await reload()
            if let id, remove && shelf == id { go(firstShelf) }
            if let id, !remove { go(self.archive?.books[id] == nil ? firstShelf : id) }
        }
    }

    func perform(_ label: String, _ work: @escaping @MainActor () async throws -> Void) {
        guard busy == nil, !closing else { return }
        busy = label
        problem = nil
        notice = nil
        operation = Task {
            defer {
                busy = nil
                operation = nil
            }
            do { try await work() } catch is CancellationError {} catch {
                problem = error.localizedDescription
                if library != nil { try? await reload() }
            }
        }
    }

    func waitForChanges() async { await operation?.value }

    func shutdown() async {
        closing = true
        await wifi.stop(self)
        queue?.stopRequested = true
        await camera?.stop()
        await operation?.value
        await queue?.task?.value
        await processor.finish()
    }

    func go(_ target: String, focus: String? = nil) {
        guard let library else { return }
        shelf = target
        openedID = nil
        clearSelection()
        resolveFilter(focus == nil ? filter : .all)
        if let focus { focusLeaf(focus) }
        if !pages.contains(where: { $0.id == anchor }) { anchor = pages.first?.id }
        if shelf == Shelf.inbox && library.count(Shelf.inbox) == 0 { go(firstShelf) }
    }

    func setFilter(_ value: LeafFilter) {
        clearSelection()
        resolveFilter(value)
        if !pages.contains(where: { $0.id == anchor }) { anchor = pages.first?.id }
    }

    func clearSelection() {
        selection.removeAll()
    }

    private func focusLeaf(_ id: String) {
        anchor = id
        let current = filter
        positions[shelf, default: ShelfPosition()].focused.insert(current)
    }

    func selectAll() {
        guard page == nil, !pages.isEmpty else { return }
        selection = Set(pages.map(\.id))
    }

    func click(_ leaf: Leaf, modifiers: NSEvent.ModifierFlags = []) {
        if modifiers.contains(.shift), let start = pages.firstIndex(where: { $0.id == anchor }),
            let end = pages.firstIndex(where: { $0.id == leaf.id })
        {
            let range = pages[min(start, end)...max(start, end)].map(\.id)
            if !modifiers.contains(.command) { selection.removeAll() }
            selection.formUnion(range)
        } else if modifiers.contains(.command) {
            if !selection.insert(leaf.id).inserted { selection.remove(leaf.id) }
            anchor = leaf.id
        } else {
            open(leaf)
        }
    }

    func open(_ leaf: Leaf, mode: ReadingMode = .scan) {
        clearSelection()
        if !leaf.info.cover { focusLeaf(leaf.id) }
        openedID = leaf.id
        readingMode = mode
    }

    func back() {
        openedID = nil
        clearSelection()
    }

    func step(_ delta: Int, extending: Bool = false) {
        let items = pages
        let index = items.firstIndex { $0.id == (openedID ?? anchor) } ?? -delta
        guard items.indices.contains(index + delta), page?.info.cover != true else { return }
        let target = items[index + delta]
        if page != nil {
            open(target, mode: readingMode)
        } else {
            if !extending { selection.removeAll() }
            if extending && items.indices.contains(index) { selection.insert(items[index].id) }
            selection.insert(target.id)
            anchor = target.id
        }
    }

    func toggleFavorite(_ id: String) {
        if !favorites.insert(id).inserted { favorites.remove(id) }
        defaults.set(Array(favorites), forKey: "favoriteBooks")
    }

    func edit(_ action: String, _ leaves: [Leaf], fields: [String: Any] = [:]) {
        guard canEdit, !leaves.isEmpty, let archive else { return }
        var args = archive.credentials
        args["action"] = action
        args["pages"] = leaves.map(\.reference)
        args.merge(fields) { _, value in value }
        let previous = pages.firstIndex { $0.id == anchor } ?? 0
        let first = leaves[0]
        perform(tr("Сохраняем…")) { [self] in
            try await processor.apply("pages", args)
            dialog = nil
            try await reload()
            guard let library else { return }
            clearSelection()
            if shelf == Shelf.inbox && library.count(Shelf.inbox) == 0 {
                go(fields["book"] as? String ?? firstShelf, focus: action == "move" ? first.id : nil)
            } else if action == "uncover" {
                go(first.info.book, focus: first.id)
            } else if action != "number" {
                if let openedID, !pages.contains(where: { $0.id == openedID }) { back() }
                if !pages.contains(where: { $0.id == anchor }) {
                    anchor = pages.isEmpty ? nil : pages[min(previous, pages.count - 1)].id
                }
            }
            switch action {
            case "move":
                if let dest = fields["book"] as? String {
                    notice = tr("Перенесено в «%@» · %@", library.name(dest), String(leaves.count))
                }
            case "trash":
                notice =
                    fields["remove"] as? Bool == true
                    ? tr("В корзине · %@", String(leaves.count)) : tr("Восстановлено · %@", String(leaves.count))
            default: break
            }
        }
    }

    func saveSettings(_ fields: [String: Any], moving: [Leaf] = []) {
        guard canEdit, let archive else { return }
        let args = archive.credentials.merging(fields) { _, rhs in rhs }
        perform(tr("Сохраняем…")) { [self] in
            let saved = try await processor.call("settings", args, as: SavedBook.self)
            dialog = nil
            if let id = saved.book, !moving.isEmpty {
                // Creating the destination commits exactly one revision. Never use a newer,
                // unrelated revision to move the original selection.
                do {
                    try await processor.apply(
                        "pages",
                        [
                            "action": "move", "book": id, "pages": moving.map(\.reference),
                            "access": archive.access, "revision": archive.revision + 1,
                        ])
                } catch {
                    throw NotebookError(tr("Тетрадь создана. Перенос не завершён. ") + tr(error.localizedDescription))
                }
            }
            try await reload()
            if let id = saved.book, fields["book"] == nil { go(id, focus: moving.first?.id) }
        }
    }

    func rotate(_ leaf: Leaf) {
        guard canActivate, let archive, leaf.editable, readingMode == .scan,
            page?.contentID == leaf.contentID else { return }
        perform(tr("Поворот листа")) { [self] in
            var args = leaf.reference.merging(archive.credentials) { _, rhs in rhs }
            args["turns"] = 1
            args["rotateScan"] = true
            let preview = try await processor.call("preview-layout", args, as: LayoutPreview.self)
            args["digest"] = preview.digest
            try await processor.apply("layout", args)
            try await reload()
        }
    }
}

extension Notebook {
    func choosePhoto() {
        guard canActivate else { return }
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [.jpeg, .png, .heic, .heif]
        panel.allowsMultipleSelection = false
        panel.canChooseDirectories = false
        panel.prompt = tr("Открыть фото")
        panel.message = tr("Один снимок JPEG, PNG или HEIC до 32 МиБ и 52 Мп.")
        pickerOpen = true
        panel.begin { [weak self] response in
            guard let self else { return }
            self.pickerOpen = false
            if response == .OK, let url = panel.url { self.importPhoto(url) }
        }
    }

    func importPhoto(_ url: URL) {
        guard canActivate else { return }
        perform(tr("Готовим фото…")) { [self] in
            let data = try await Task.detached(priority: .userInitiated) {
                let input = try FileHandle(forReadingFrom: url)
                defer { try? input.close() }
                let limit = 32 << 20
                guard let data = try input.read(upToCount: limit + 1), !data.isEmpty,
                    data.count <= limit
                else { throw NotebookError("Выбери непустое фото размером до 32 МиБ.") }
                return data
            }.value
            let preview = try await processor.call("photo", ["orient": true], data: data, as: PhotoPreview.self)
            dialog = .photo(data, preview)
        }
    }

    func reviewCameraPhoto(_ data: Data) {
        guard canActivate else { return }
        perform(tr("Готовим фото…")) { [self] in
            let preview = try await processor.call("photo", ["orient": false, "singleOnly": true], data: data, as: PhotoPreview.self)
            dialog = .photo(data, preview)
        }
    }

    func cancelPhoto(_ photo: PhotoPreview) {
        dialog = nil
        perform(tr("Закрываем фото…")) { [self] in
            try await processor.apply("photo/cancel", ["photo": photo.photo])
        }
    }

    func prepare(_ photo: PhotoPreview, corners: [[Double]], mode: String) {
        guard canEdit else { return }
        perform(tr("Добавляем в стопку…")) { [self] in
            let result = try await processor.call(
                "prepare", ["photo": photo.photo, "corners": corners, "mode": photo.singleOnly == true ? "single" : mode], as: ScanReport.self)
            dialog = nil
            try await showCapture(result.key, openFirst: true)
        }
    }

    func showCapture(_ key: String?, openFirst: Bool) async throws {
        try await reload()
        if let key, let first = library?.pages(in: Shelf.inbox).first(where: { $0.frame.key == key }) {
            go(Shelf.inbox, focus: first.id)
            if openFirst { open(first) }
            notice = tr("Скан сохранён")
        }
    }

    func image(_ leaf: Leaf, view: String) async throws -> Data {
        guard let archive else { throw NotebookError("Архив закрыт.") }
        return try await processor.call("image", leaf.args(archive.access, view: view), as: Data.self)
    }

    func thumbnail(_ leaf: Leaf) async throws -> NSImage {
        let key = NSString(string: leaf.contentID)
        if let image = thumbnails.object(forKey: key) { return image }
        let data = try await image(leaf, view: leaf.thumbnail)
        try Task.checkCancellation()
        guard let image = NSImage(data: data) else { throw NotebookError("Нет миниатюры.") }
        let cost = min(2000, Int(image.size.width)) * min(2000, Int(image.size.height)) * 4
        thumbnails.setObject(image, forKey: key, cost: cost)
        return image
    }
}
