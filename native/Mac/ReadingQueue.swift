import CryptoKit
import Foundation
import Observation

func fingerprint(_ data: Data) async -> String {
    await Task.detached(priority: .userInitiated) {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }.value
}

struct ReadingPlan {
    struct Entry {
        let leaf: Leaf
        let digest: String
    }
    let archive: Archive
    let entries: [Entry]
    let batch: Bool

    static func eligible(_ leaves: [Leaf], batch: Bool) -> [Leaf] {
        leaves.filter { $0.editable && (!batch || $0.info.status == "ready") }
    }
}

enum ReadingMark: Equatable {
    case blank, waiting, sending, done, empty, partial
    case error(String)

    @MainActor var label: String {
        switch self {
        case .blank: tr("Ещё не распознан")
        case .waiting: tr("В очереди")
        case .sending: tr("Распознаётся")
        case .done: tr("Текст распознан")
        case .empty: tr("Текст не найден")
        case .partial: tr("Неполный ответ")
        case .error: tr("Ошибка распознавания")
        }
    }

    @MainActor var detail: String? {
        switch self {
        case .partial: tr("Сохранена часть ответа. Открой «Текст», чтобы её прочитать.")
        case .error(let reason): tr(reason)
        default: nil
        }
    }
}

@Observable @MainActor
final class ReadingQueue {
    let plan: ReadingPlan
    private let indices: [String: Int]
    var completed = 0
    var stopRequested = false
    @ObservationIgnored var task: Task<Void, Never>?

    init(plan: ReadingPlan) {
        self.plan = plan
        indices = Dictionary(uniqueKeysWithValues: plan.entries.enumerated().map { ($1.leaf.contentID, $0) })
    }
    var count: Int { plan.entries.count }
    var hasWaiting: Bool { completed + 1 < count }

    func mark(for leaf: Leaf) -> ReadingMark? {
        guard let index = indices[leaf.contentID], index >= completed else { return nil }
        if index == completed { return .sending }
        return stopRequested ? nil : .waiting
    }
}

extension Notebook {
    func mark(for leaf: Leaf) -> ReadingMark {
        if let active = queue?.mark(for: leaf) { return active }
        if let error = readingErrors[leaf.contentID] { return .error(error) }
        if leaf.info.latestPartial { return .partial }
        switch leaf.info.status {
        case "done": return .done
        case "empty": return .empty
        case "partial": return .partial
        default: return .blank
        }
    }

    func planReading(_ leaves: [Leaf], batch: Bool) async throws -> ReadingPlan {
        guard let archive, canEdit else { throw NotebookError("Дождись завершения операции.") }
        var entries = [ReadingPlan.Entry]()
        for leaf in ReadingPlan.eligible(leaves, batch: batch) {
            try Task.checkCancellation()
            let data = try await image(leaf, view: leaf.scan)
            let digest = await fingerprint(data)
            if !batch, let displayed, displayed.id == leaf.contentID, displayed.digest != digest {
                throw NotebookError("Скан изменился. Открой лист заново.")
            }
            entries.append(.init(leaf: leaf, digest: digest))
        }
        guard !entries.isEmpty else { throw NotebookError("У всех выбранных листов уже есть ответ.") }
        return ReadingPlan(archive: archive, entries: entries, batch: batch)
    }

    // Called only by the explicit confirmation button. Plans and jobs never survive a relaunch.
    func recognize(_ plan: ReadingPlan) {
        guard canEdit, !plan.entries.isEmpty else { return }
        let run = ReadingQueue(plan: plan)
        queue = run
        dialog = nil
        problem = nil
        notice = nil
        run.task = Task { [self] in
            defer {
                queue = nil
                run.task = nil
            }
            do {
                for entry in plan.entries {
                    if run.stopRequested || closing { break }
                    let leaf = entry.leaf
                    guard archive?.revision == plan.archive.revision,
                        library?.byID[leaf.id]?.contentID == leaf.contentID
                    else { throw NotebookError("Лист или настройки изменились. Открой лист заново.") }
                    var args = leaf.args(plan.archive.access)
                    args.merge(plan.archive.options) { _, value in value }
                    args["revision"] = plan.archive.revision
                    args["batch"] = plan.batch
                    args["sha256"] = entry.digest
                    var result = try await processor.call("recognize", args, as: Job.self)
                    while result.running {
                        try await Task.sleep(for: .milliseconds(250))
                        result = try await processor.call("progress", as: Job.self)
                    }
                    guard let record = result.record else { throw NotebookError("Нет ответа от модели.") }
                    if record.unsaved == true {
                        readingErrors[leaf.contentID] = "Ответ не сохранён."
                        dialog = .unsaved(record)
                        break
                    }
                    try await reload()
                    readingErrors[leaf.contentID] = nil
                    historyRevision[leaf.contentID, default: 0] += 1
                    if record.incomplete {
                        problem = tr("Неполный ответ сохранён. Проверь текст листа перед повтором.")
                        break
                    }
                    run.completed += 1
                }
            } catch {
                let key = plan.entries[run.completed].leaf.contentID
                readingErrors[key] = error.localizedDescription
                problem = error.localizedDescription
                try? await reload()
                historyRevision[key, default: 0] += 1
            }
            if run.completed == run.count {
                notice = tr("Распознавание завершено")
            }
        }
    }
}
