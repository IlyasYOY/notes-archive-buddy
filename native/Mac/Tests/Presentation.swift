import AppKit

extension NativeTests {
    static func checkQueueUI(_ app: Application, spanish: String) async throws {
        let window = app.window!
        let book = app.book
        let initial = try calls().count
        try mode("empty")
        let blank = try await book.planReading([book.pages[0]], batch: false)
        book.recognize(blank)
        await book.queue?.task?.value
        try await verify(book)
        try check(book.mark(for: book.pages[0]) == .empty && !book.canFilter, "Нет текста после обработки")
        try await snap(window, "19-empty-result")

        book.go(spanish)
        try mode("normal")
        let single = try await book.planReading([book.pages[0]], batch: false)
        book.recognize(single)
        await book.queue?.task?.value
        try await verify(book)
        book.setFilter(.unread)
        try check(book.pages.count == 3 && book.canFilter, "Фильтр в смешанной тетради")
        let visible = book.pages
        let plan = try await book.planReading(visible, batch: true)
        try check(plan.entries.count == 3, "Очередь из трёх листов")
        book.selectAll()
        try mode("hold-next")
        book.recognize(plan)
        guard let run = book.queue else { throw NotebookError("Нет групповой задачи") }
        try await until("Второй запрос") { run.completed == 1 && (try? calls().count) == initial + 4 }
        try check(book.pages.map(\.id) == visible.map(\.id), "Фоновые ответы не меняют порядок")
        try check(book.selected.count == 3 && book.filter == .unread, "Сохранены выбор и фильтр")
        try check(book.pages.map { book.mark(for: $0) } == [.done, .sending, .waiting], "Три состояния")
        try await snap(window, "20-queue")
        book.clearSelection()
        book.go(Shelf.recent)
        try check(book.pages.contains { book.mark(for: $0) == .waiting }, "Очередь в последних сканах")
        try await snap(window, "20-recent")
        book.sidebarShown = false
        try await snap(window, "20-collapsed")
        try await click(window, 32, 46)
        try check(book.sidebarShown, "Возврат к управлению очередью")
        try await until("Кнопка остановки очереди") { !stopButton.isEmpty }
        try await click(window, stopButton.midX, stopButton.midY)
        try check(run.stopRequested && run.completed == 1, "Кнопка остановки")
        let updated = visible.compactMap { book.library?.byID[$0.id] }
        try check(updated.map { book.mark(for: $0) } == [.done, .sending, .blank], "Отмена ожидания")
        try await snap(window, "21-stopping")
        try mode("normal")
        await run.task?.value
        try await verify(book)
        try check(run.completed == 2 && book.queue == nil, "Завершён только текущий запрос")
        try check(try calls().count == initial + 4, "Третий лист не отправлен")
        for (i, leaf) in visible.enumerated() {
            try check(try await history(book, leaf).count == (i == 2 ? 0 : 1), "Сохранение результатов")
        }
        book.go(spanish)
        try check(book.pages.map(\.id) == [visible[2].id], "При возврате фильтр снова актуален")
        let last = try await book.planReading(book.pages, batch: true)
        book.open(book.pages[0])
        book.recognize(last)
        await book.queue?.task?.value
        try await verify(book)
        try check(book.page?.id == visible[2].id && book.pageIndex == 0 && book.readingMode == .scan,
            "Открытый лист остаётся на месте")
        book.back()
        try check(book.pages.map(\.id) == [visible[2].id], "Последний лист остаётся под курсором")
        book.go(spanish)
        try check(book.filter == .all && !book.canFilter && book.pages.count == 4, "Сброс при входе")
        try await snap(window, "22-complete")
    }

    // The Python harness compares the rendered page and sidebar pixels in these views.
    static func sampleLayout(_ app: Application, leaf: Leaf, phase: String) async throws {
        let book = app.book
        let window = app.window!
        for width in [645, 1110] {
            window.setContentSize(NSSize(width: width, height: width < 700 ? 590 : 758))
            for side in [false, true] {
                book.sidebarShown = side
                let prefix = "layout-\(phase)-\(width)-\(side ? "open" : "closed")-"
                book.back()
                try await snap(window, prefix + "grid", wait: 310, folder: base)
                book.open(leaf)
                try await snap(window, prefix + "scan", wait: 365, folder: base)
            }
        }
        window.center()
    }
}
