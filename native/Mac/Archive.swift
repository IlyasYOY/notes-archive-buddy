import Foundation

struct Book: Decodable, Sendable {
    let name, prompt, color: String
}

struct Model: Decodable, Sendable {
    let label: String
    let efforts: [String]
}

struct PageInfo: Decodable, Sendable {
    let book, status: String
    let number: String?
    let cover, coverHint, scan, thumb, trashed, latestPartial: Bool
}

struct Frame: Decodable, Sendable {
    let session, id, mode: String
    let version: String?
    let history: Int
    let pages: [String: PageInfo]

    var key: String { session + "/" + id }
    var leaves: [Leaf] {
        ["single", "left", "right"].compactMap { side in
            pages[side].map { Leaf(frame: self, side: side, info: $0) }
        }
    }
}

struct Leaf: Identifiable, Sendable {
    let frame: Frame
    let side: String
    let info: PageInfo

    var id: String { frame.key + "/" + side }
    var contentID: String { id + "/" + (frame.version ?? "original") }
    @MainActor var title: String { info.cover ? tr("Обложка") : info.number.map { tr("Лист ") + $0 } ?? tr("Лист") }
    var scan: String { info.scan ? side + "-scan" : side }
    var thumbnail: String { info.thumb ? side + "-thumb" : "preview" }
    var editable: Bool { !info.trashed && !info.cover }
    var reference: [String: Any] {
        var ref = ["session": frame.session, "id": frame.id, "side": side]
        ref["version"] = frame.version
        return ref
    }

    func args(_ access: String, view: String? = nil) -> [String: Any] {
        var args = reference
        args["view"] = view ?? scan
        args["access"] = access
        return args
    }
}

enum Shelf {
    static let inbox = "inbox"
    static let recent = "recent"
    static let trash = "trash"
    static func isBook(_ id: String) -> Bool { ![inbox, recent, trash].contains(id) }
}

enum LeafFilter: String, CaseIterable {
    case all = "Все"
    case read = "С текстом"
    case unread = "Без текста"

    func includes(_ leaf: Leaf) -> Bool {
        switch self {
        case .all: true
        case .read: ["done", "partial"].contains(leaf.info.status)
        case .unread: ["ready", "empty"].contains(leaf.info.status)
        }
    }
}

struct Archive: Decodable, Sendable {
    let access: String
    let revision, skipped: Int
    let books: [String: Book]
    let trashedBooks: [String: Book]?
    let frames: [Frame]
    let models: [String: Model]
    let model, effort: String
    let fast: Bool
    let `default`: String

    var options: [String: Any] { ["model": model, "effort": effort, "fast": fast] }
    var credentials: [String: Any] { ["access": access, "revision": revision] }
}

struct LibraryIndex {
    let archive: Archive
    private(set) var groups: [String: [Leaf]] = [:]
    private(set) var covers: [String: Leaf] = [:]
    private(set) var byID: [String: Leaf] = [:]

    init(_ archive: Archive) {
        self.archive = archive
        for frame in archive.frames {
            for leaf in frame.leaves {
                byID[leaf.id] = leaf
                if leaf.info.trashed {
                    groups[Shelf.trash, default: []].append(leaf)
                } else if leaf.info.cover {
                    covers[leaf.info.book] = leaf
                } else {
                    groups[leaf.info.book, default: []].append(leaf)
                }
            }
        }
        // Reverse shots, not leaves. The left page always precedes its right neighbour.
        groups[Shelf.recent] = archive.frames.reversed().flatMap(\.leaves).filter(\.editable)
    }

    func pages(in shelf: String, filter: LeafFilter = .all) -> [Leaf] {
        let pages = groups[shelf] ?? []
        return filter == .all ? pages : pages.filter(filter.includes)
    }

    func canFilter(_ shelf: String) -> Bool {
        let all = pages(in: shelf)
        return all.contains(where: LeafFilter.read.includes) && all.contains(where: LeafFilter.unread.includes)
    }

    func count(_ shelf: String) -> Int { groups[shelf]?.count ?? 0 }

    @MainActor func name(_ shelf: String) -> String {
        switch shelf {
        case Shelf.inbox: tr("Стопка")
        case Shelf.recent: tr("Последние сканы")
        case Shelf.trash: tr("Корзина")
        default: archive.books[shelf]?.name ?? archive.trashedBooks?[shelf]?.name ?? tr("Тетради")
        }
    }

    @MainActor func books(favorites: Set<String>) -> [String] {
        archive.books.keys.filter(Shelf.isBook).sorted { a, b in
            if favorites.contains(a) != favorites.contains(b) { return favorites.contains(a) }
            return name(a).localizedStandardCompare(name(b)) == .orderedAscending
        }
    }
}

struct PhotoPreview: Decodable, Sendable {
    let photo, mode: String
    let preview: Data
    let rotation, width, height: Int
    let corners: [[Double]]?
    let singleOnly: Bool?
    static let full = [[0.0, 0.0], [1, 0], [1, 1], [0, 1]]
}

struct ScanReport: Decodable, Sendable {
    struct Shot: Decodable, Sendable { let id: String }
    let id: String
    let item: Shot?
    let pages, captures: Int
    let progress: Double?
    let aspect: Double?
    let outline: [[Double]]?
    let status: String?
    let thumbnails: [String: Data]?
    let reviewImage: Data?

    var key: String? { item.map { id + "/" + $0.id } }
}

struct LayoutPreview: Decodable, Sendable {
    let digest: String
}

struct Previous: Decodable, Sendable {
    struct OldPage: Decodable, Sendable {
        let image: Data
        let number: String?
        let texts: [String]
    }
    let pages: [OldPage]
}

struct Transcript: Decodable, Sendable {
    let text, model: String
    let incomplete: Bool
    let unsaved: Bool?
    let usd: Double
}

struct History: Decodable, Sendable { let records: [Transcript] }
struct Job: Decodable, Sendable {
    let running: Bool
    let record: Transcript?
}
struct KeyStatus: Decodable, Sendable { let configured: Bool }
struct SavedBook: Decodable, Sendable { let book: String? }
