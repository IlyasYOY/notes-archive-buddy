import AppKit

extension NativeTests {
    static func click(_ window: NSWindow, _ x: CGFloat, _ y: CGFloat, modifiers: NSEvent.ModifierFlags = [])
        async throws
    {
        let position = NSPoint(x: x, y: window.contentView!.frame.height - y)
        func event(_ type: NSEvent.EventType) -> NSEvent {
            NSEvent.mouseEvent(
                with: type, location: position, modifierFlags: modifiers,
                timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: window.windowNumber,
                context: nil, eventNumber: 1, clickCount: 1, pressure: 1)!
        }
        // Post to the test application only. No system events, accessibility permission or camera.
        NSApp.postEvent(event(.leftMouseDown), atStart: false)
        NSApp.postEvent(event(.leftMouseUp), atStart: false)
        try await Task.sleep(for: .milliseconds(160))
    }

    static func history(_ book: Notebook, _ page: Leaf) async throws -> [Transcript] {
        try await book.processor.call("history", page.args(book.archive!.access), as: History.self).records
    }

    static func calls() throws -> [String] {
        try String(contentsOf: base.appending(path: "calls"), encoding: .utf8)
            .split(separator: "\n").map(String.init)
    }

    static func mode(_ value: String) throws {
        try value.write(to: base.appending(path: "mode"), atomically: true, encoding: .utf8)
    }

    static func key(_ window: NSWindow, _ code: UInt16, _ text: String, command: Bool = false) throws {
        let e = NSEvent.keyEvent(
            with: .keyDown, location: .zero, modifierFlags: command ? .command : [],
            timestamp: 0, windowNumber: window.windowNumber, context: nil, characters: text,
            charactersIgnoringModifiers: text, isARepeat: false, keyCode: code)!
        if command {
            try check(NSApp.mainMenu?.performKeyEquivalent(with: e) == true, "Команда \(text)")
        } else {
            window.sendEvent(e)
        }
    }

    static func more(_ app: Application, journal: String, spanish: String) async throws {
        let book = app.book
        let window = app.window!
        let pages = book.pages
        let first = pages[0]
        let second = pages[1]
        let scan = try await book.image(first, view: first.scan)
        try check(try calls() == [await fingerprint(scan)], "Одна сторона, байты точного PNG")
        try await click(window, 377, 240, modifiers: .command)
        try check(book.selection == [first.id] && book.page == nil, "⌘ и щелчок")
        try await click(window, 950, 240, modifiers: .shift)
        try check(book.selection.count == 3, "Shift и щелчок")
        book.clearSelection()
        book.open(first)
        book.back()
        try await Task.sleep(for: .milliseconds(120))
        try await click(window, 277, 150)
        try check(book.selection == [first.id] && book.page == nil, "Флажок без открытия листа")
        try await click(window, 377, 240)
        try check(book.openedID == first.id, "Открытие по щелчку")
        try await click(window, 202, 46)
        try check(!book.sidebarShown, "Скрытие боковой панели мышью")
        try await click(window, 32, 46)
        try check(book.sidebarShown, "Возврат боковой панели мышью")
        try await Task.sleep(for: .milliseconds(180))
        try await click(window, previousButton.midX, previousButton.midY)
        try check(book.openedID == first.id, "Граница листания")
        try await click(window, nextButton.midX, nextButton.midY)
        try check(book.openedID == second.id, "Стрелка вперёд")
        try await click(window, previousButton.midX, previousButton.midY)
        try check(book.openedID == first.id, "Стрелка назад")
        try key(window, 124, "\u{f703}")
        try check(book.openedID == second.id, "Клавиша →")
        try key(window, 123, "\u{f702}")
        try check(book.openedID == first.id, "Клавиша ←")
        try key(window, 33, "[", command: true)
        try check(book.page == nil && book.focusedID == first.id, "Возврат ⌘[ к текущему листу")
        try key(window, 0, "a", command: true)
        try check(book.selection.count == 6, "Выбрать все ⌘A")
        try key(window, 53, "\u{1b}")
        try check(book.selection.isEmpty && book.page == nil, "Esc снимает выделение")
        try key(window, 43, ",", command: true)
        try await until("Открыть настройки ⌘,") { window.attachedSheet != nil }
        book.dialog = nil
        try await until("Закрыть настройки") { window.attachedSheet == nil }

        book.setFilter(.unread)
        book.open(second)
        book.go(spanish)
        book.setFilter(.read)
        try check(!book.canFilter && book.filter == .all && book.pages.count == 4, "Однородная тетрадь")
        book.go(journal)
        try check(book.filter == .unread && book.anchor == second.id, "Позиция в тетради")
        book.go(spanish)
        try check(book.filter == .all && book.pages.count == 4, "Сброс пустого фильтра при возврате")
        book.go(journal)
        book.setFilter(.all)
        book.edit("number", [first], fields: ["number": NSNull()])
        try await verify(book)
        try check(book.pages[0].info.number == nil, "Стереть номер с бумаги")
        book.edit("number", [first], fields: ["number": "42"])
        try await verify(book)
        book.setFilter(.read)
        try check(book.canFilter && book.pages.map(\.id) == [first.id], "Один лист с текстом")
        book.edit("cover", [first])
        try await verify(book)
        try check(!book.canFilter && book.filter == .all, "Последнее совпадение стало обложкой")
        try check(book.pages.count == 5 && book.library?.count(Shelf.recent) == 9, "Обложки вне числа листов")
        try check(try await history(book, first).count == 1, "Чтение текста на обложке")
        book.edit("cover", [second])
        try await verify(book)
        try check(book.pages[0].info.number == "42" && book.pages[0].info.status == "done", "Замена обложки")
        book.edit("uncover", [second])
        try await verify(book)
        book.edit("trash", [first, second], fields: ["remove": true])
        try await verify(book)
        try check(book.library?.count(Shelf.recent) == 8, "Корзина не видна в последних")
        book.go(Shelf.trash)
        try check(book.pages.count == 2, "Два листа в корзине")
        try await snap(window, "09-trash")
        book.changeTrash(book: journal, remove: true)
        try await verify(book)
        try check(book.archive?.trashedBooks?[journal] != nil && book.pages.count == 2,
            "Отдельные листы остаются отдельно от удалённой тетради")
        try await snap(window, "09-trash-book")
        book.changeTrash(book: journal, remove: false)
        try await verify(book)
        try check(book.shelf == journal && book.pages.count == 4, "Восстановление тетради")
        book.go(Shelf.trash)
        book.edit("trash", book.pages, fields: ["remove": false])
        try await verify(book)
        book.go(journal)
        try check(book.pages[0].info.number == "42" && book.pages.count == 6, "Восстановление")
        let original = try await book.image(first, view: "original")
        let sibling = try await book.image(second, view: second.scan)
        let thumb = try await book.image(first, view: first.thumbnail)
        book.open(book.pages[0])
        try await snap(window, "10-scan")
        try await click(window, 473, 98)
        try check(book.readingMode == .original, "Вкладка оригинала")
        try await snap(window, "10-original")
        try await click(window, 386, 98)
        try check(book.readingMode == .text, "Вкладка текста")
        try await click(window, 300, 98)
        try check(book.readingMode == .scan, "Вкладка скана")
        for turn in 1...4 {
            try await click(window, rotateButton.midX, rotateButton.midY)
            try await verify(book)
            let corrected = book.pages[0]
            try check(corrected.frame.version != nil && corrected.info.number == "42", "Поворот листа")
            try check(corrected.id == first.id && corrected.info.book == journal, "Тот же лист и тетрадь")
            let changed = try await book.image(corrected, view: corrected.scan)
            let miniature = try await book.image(corrected, view: corrected.thumbnail)
            try check((changed == scan) == (turn == 4), "Полный оборот скана")
            try check((miniature == thumb) == (turn == 4), "Полный оборот миниатюры")
            try check(try await book.image(book.pages[1], view: second.scan) == sibling, "Соседний скан")
            try check(try await history(book, corrected).first?.text.contains("Планы на май") == true, "Markdown")
            try check(try await book.image(corrected, view: "original") == original, "Сохранён оригинал")
            if turn == 1 {
                try await snap(window, "10-rotated")
                book.back()
                try await snap(window, "10-rotated-grid")
                book.open(corrected)
            }
        }
        book.edit("move", Array(book.pages.prefix(2)), fields: ["book": Shelf.inbox])
        try await verify(book)
        book.go(Shelf.inbox)
        // Seed a historical re-split through the engine only. The current UI must still read old archives.
        let both = book.pages[0]
        var legacy = both.reference.merging(book.archive!.credentials) { _, rhs in rhs }
        legacy["side"] = nil
        legacy["mode"] = "single"
        legacy["turns"] = 0
        let fresh = try await book.processor.call("preview-layout", legacy, as: LayoutPreview.self)
        legacy["digest"] = fresh.digest
        try await book.processor.apply("layout", legacy)
        try await book.reload()
        book.go(Shelf.inbox)
        book.open(book.pages[0])
        try check(book.pages.count == 1 && book.page?.frame.history == 1, "Прежнее разделение")
        let leaf = book.pages[0]
        try check(leaf.info.number == nil && leaf.info.status == "ready", "Пустые новые поля")
        var args = leaf.args(book.archive!.access)
        args["index"] = 0
        let old = try await book.processor.call("previous", args, as: Previous.self)
        try check(old.pages.count == 2 && old.pages[0].number == "42", "История номеров")
        try check(old.pages[0].texts.first?.contains("Планы на май") == true, "История ответа")
        try check(try await book.image(leaf, view: "original") == original, "Общий оригинал после разделения")
        book.dialog = .versions(leaf)
        try await until("История") { window.attachedSheet != nil }
        try await snap(window.attachedSheet!, "11-versions")
        book.dialog = nil
        try await until("Закрыть историю") { window.attachedSheet == nil }
        try check(try calls().count == 1, "Правки не запускают распознавание")
        try await queue(app, journal: journal, spanish: spanish)
    }

    static func queue(_ app: Application, journal: String, spanish: String) async throws {
        let book = app.book
        let window = app.window!
        book.go(journal)
        let plan = try await book.planReading(book.pages, batch: true)
        try check(plan.entries.count == 4, "В очереди четыре листа")
        book.recognize(plan)
        guard let run = book.queue else { throw NotebookError("Нет очереди") }
        try await until("Первая отправка") { (try? calls().count) == 2 }
        book.go(spanish)
        book.open(book.pages[0])
        try check(!book.canEdit && book.page != nil, "Просмотр во время очереди")
        run.stopRequested = true
        await run.task?.value
        try check(try calls().count == 2 && run.completed == 1, "Остановка после текущего запроса")
        try await verify(book)

        book.go(journal)
        let read = book.pages.first!
        let withPrevious = try await book.planReading(book.pages, batch: true)
        try check(withPrevious.entries.count == 3, "Готовый текст пропущен")
        try mode("partial")
        book.recognize(withPrevious)
        await book.queue?.task?.value
        try check(try calls().count == 3 && book.problem != nil, "Остановка при неполном ответе")
        try check(book.pages[1].info.status == "partial" && book.mark(for: book.pages[1]) == .partial,
            "Сохранён неполный ответ")
        book.problem = nil
        let remaining = try await book.planReading(book.pages, batch: true)
        try check(remaining.entries.count == 2, "Неполный ответ не уходит повторно")
        try mode("error")
        book.recognize(remaining)
        await book.queue?.task?.value
        try check(
            try calls().count == 4 && book.problem?.contains("Ошибка тестового") == true, "Остановка при ошибке")
        try check(book.mark(for: book.pages[2]).detail?.contains("Ошибка тестового") == true,
            "Ошибка на конкретном листе")
        try await snap(window, "19-status")
        book.problem = nil
        try mode("normal")
        book.saveSettings([
            "action": "book", "book": journal, "name": "Дневник", "color": "moss", "prompt": "Другая инструкция",
        ])
        try await verify(book)
        book.recognize(remaining)
        await book.queue?.task?.value
        try check(try calls().count == 4 && book.problem != nil, "Настройки изменились до отправки")
        book.problem = nil

        book.importPhoto(base.appending(path: "scan-4.jpg"))
        try await verify(book)
        guard case .photo(_, let draft) = book.dialog else { throw NotebookError("Нет снимка") }
        book.prepare(draft, corners: draft.corners!, mode: "spread")
        try await verify(book)
        try check(book.shelf == Shelf.inbox && book.pages.count == 3, "Открыли импортированный лист")
        let photo = book.page!
        let original = try await book.image(photo, view: "original")
        let data = try Data(contentsOf: base.appending(path: "scan-4.jpg"))
        try check(data == original, "Файл JPEG в исходном виде")
        try await until("Фото закрыто") { window.attachedSheet == nil }
        book.back()
        window.appearance = NSAppearance(named: .darkAqua)
        try await snap(window, "12-dark")
        let disconnected = FixtureCamera()
        book.scan(source: disconnected)
        try await until("Новая камера") { book.camera?.phase == .live }
        disconnected.loss?()
        try await until("Потеря камеры") { book.camera == nil }
        try check(disconnected.stopped && book.problem != nil, "Камера остановилась при отключении")
        book.problem = nil
        let hidden = FixtureCamera()
        book.scan(source: hidden)
        try await until("Новая камера") { book.camera?.phase == .live }
        window.orderOut(nil)
        try await until("Скрытие камеры") { book.camera == nil }
        try check(hidden.stopped, "Камера остановилась при скрытии")
        _ = app.applicationShouldHandleReopen(NSApp, hasVisibleWindows: false)
        let moving = Array(book.pages.suffix(2))
        book.saveSettings(["action": "book", "name": "Новая", "prompt": "", "color": "blue"], moving: moving)
        try await verify(book)
        try check(book.title == "Новая" && book.pages.map(\.id) == moving.map(\.id), "Перенос в новую тетрадь")
        try await checkQueueUI(app, spanish: spanish)
        let total = try calls().count
        let next = Notebook(processor: processor(), defaults: book.defaults)
        next.start()
        await next.waitForChanges()
        try check(next.library == nil && next.problem != nil, "Параллельный доступ заблокирован")
        await book.processor.finish()
        next.start()
        try await verify(next)
        try check(next.favorites.contains(spanish), "Избранное после перезапуска")
        try check(try await next.image(photo, view: "original") == original, "Фото после перезапуска")
        let saved = try await history(next, read)
        try check(saved.first?.text.contains("Планы на май") == true, "Markdown после перезапуска")
        try check(try calls().count == total, "Нет автоматической отправки после перезапуска")
        next.go(journal)
        try check(next.mark(for: next.pages[1]) == .partial, "Значок неполного ответа после запуска")
        let finalPlan = try await next.planReading(next.pages, batch: true)
        next.recognize(finalPlan)
        try await until("Запрос перед выходом") { (try? calls().count) == total + 1 }
        await next.shutdown()
        try check(try calls().count == total + 1, "Выход без отправки остальных листов")
        let afterQuit = Notebook(processor: processor(), defaults: book.defaults)
        afterQuit.start()
        try await verify(afterQuit)
        try check(try await history(afterQuit, finalPlan.entries[0].leaf).count == 1, "Запись ответа при выходе")
        try check(try calls().count == total + 1, "Нет возобновления очереди при запуске")
        await afterQuit.shutdown()
    }
}
