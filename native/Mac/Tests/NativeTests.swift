import AVFoundation
import AppKit
import SwiftUI

@MainActor final class FixtureCamera: VideoSource {
    var preview: AVCaptureSession? { nil }
    var denied = false
    var frame: FrameSink?
    var loss: LossHandler?
    var stopped = false
    var onStop: (() -> Void)?

    func devices() async throws -> [CameraChoice] {
        if denied { throw NotebookError("Нет доступа к камере.") }
        return [CameraChoice(id: "fixture", name: "Синтетические кадры")]
    }
    func start(id: String, frame: @escaping FrameSink, lost: @escaping LossHandler) async throws {
        self.frame = frame
        self.loss = lost
    }
    func stop() async {
        stopped = true
        frame = nil
        loss = nil
        onStop?()
    }
}

@main @MainActor
enum NativeTests {
    static var wifiButton = CGRect.zero
    static var captureButton = CGRect.zero
    static var stopButton = CGRect.zero
    static var previousButton = CGRect.zero
    static var nextButton = CGRect.zero
    static var rotateButton = CGRect.zero
    static var languagePicker = CGRect.zero
    static let suiteName = "app.notesbuddy.tests." + base.lastPathComponent
    static let base = URL(filePath: CommandLine.arguments[2], directoryHint: .isDirectory)
    static let photos = URL(filePath: CommandLine.arguments[3], directoryHint: .isDirectory)

    static func processor() -> Processor {
        Processor(
            executable: URL(filePath: CommandLine.arguments[1]),
            arguments: ["-m", "scripts.mac_test", "host", base.path])
    }

    static func main() {
        if CommandLine.arguments[1] == "--wifi-qr" {
            guard let invite = readLine(), let image = WifiDetails.qr(invite),
                let data = NSBitmapImageRep(cgImage: image).representation(using: .png, properties: [:])
            else { exit(1) }
            FileHandle.standardOutput.write(data)
            return
        }
        let app = NSApplication.shared
        if CommandLine.arguments[1] == "--launch" {
            Task { await checkLaunch(URL(filePath: CommandLine.arguments[2])) }
            app.run()
            return
        }
        UIString.shared.preferredLanguages = { ["fr-FR", "ru-KZ", "en-US"] }
        let suite = UserDefaults(suiteName: suiteName)!
        let delegate = Application(book: Notebook(processor: processor(), defaults: suite))
        app.delegate = delegate
        app.setActivationPolicy(.regular)
        withExtendedLifetime(delegate) { app.run() }
    }

    static func check(_ assertion: Bool, _ message: String, line: Int = #line) throws {
        if !assertion { throw NotebookError("NativeTests.swift L\(line) · " + message) }
    }

    static func until(_ name: String, _ condition: () -> Bool) async throws {
        for _ in 0..<350 {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(30))
        }
        throw NotebookError("Не дождались · " + name)
    }

    static func verify(_ book: Notebook) async throws {
        await book.waitForChanges()
        if let error = book.problem { throw NotebookError(error) }
        book.notice = nil
    }

    static func snap(_ window: NSWindow, _ name: String, wait: Int = 550, folder: URL = photos) async throws {
        try await Task.sleep(for: .milliseconds(wait))
        guard let view = window.contentView else { throw NotebookError("Нет содержимого окна.") }
        view.layoutSubtreeIfNeeded()
        view.displayIfNeeded()
        guard let bitmap = view.bitmapImageRepForCachingDisplay(in: view.bounds) else {
            throw NotebookError("Не удалось создать снимок.")
        }
        view.cacheDisplay(in: view.bounds, to: bitmap)
        guard let png = bitmap.representation(using: .png, properties: [:]) else {
            throw NotebookError("Не удалось сохранить снимок.")
        }
        try png.write(to: folder.appending(path: name + ".png"), options: .atomic)
    }

    static func run(_ app: Application) async {
        do {
            if CommandLine.arguments.contains("--language-relaunch") {
                try await verify(app.book)
                try check(UIString.shared.preference == .en && UIString.shared.language == .en && menuTitle == "Settings…", "Language after restart")
                try check(!app.book.books.isEmpty, "Reopened the same synthetic library")
                try await settings(app, selecting: .ru)
                try check(menuTitle == "Настройки…", "Restored Russian menu")
                try check(leafCount(21) == "21 лист" && leafCount(22) == "22 листа", "Russian plurals")
                UIString.shared.preferredLanguages = { ["en-GB", "ru"] }
                app.applicationDidBecomeActive(Notification(name: NSApplication.didBecomeActiveNotification))
                try check(menuTitle == "Настройки…", "Explicit choice takes precedence")
                try await settings(app, selecting: .system)
                try check(menuTitle == "Settings…", "Restored System")
                app.book.defaults.removePersistentDomain(forName: suiteName)
            } else if CommandLine.arguments.contains("--single-scan") {
                try await singlePage(app)
                app.book.defaults.removePersistentDomain(forName: suiteName)
            } else {
                try await exercise(app)
                try check(UIString.shared.language == .en, "Preserved UI selection until quit")
            }
            print(CommandLine.arguments.contains("--single-scan") ? "OK · single-page camera UI" : "OK · окно, импорт пяти архивных разворотов, библиотека, поворот и очередь")
            NSApp.terminate(nil)
        } catch {
            FileHandle.standardError.write(Data("Проверка macOS · \(error.localizedDescription)\n".utf8))
            await app.book.shutdown()
            app.book.defaults.removePersistentDomain(forName: suiteName)
            exit(1)
        }
    }

    static func exercise(_ app: Application) async throws {
        let book = app.book
        let window = app.window!
        window.appearance = NSAppearance(named: .aqua)
        try await verify(book)
        try check(book.pages.isEmpty && book.books.isEmpty, "Старт без архива")
        try await snap(window, "01-empty")
        window.appearance = NSAppearance(named: .darkAqua)
        try await snap(window, "01-empty-dark")
        book.sidebarShown = false
        window.setContentSize(NSSize(width: 645, height: 590))
        window.center()
        try await snap(window, "01-empty-collapsed")
        book.wifi.resume(book)
        try await click(window, 67, 47)
        try await until("QR при скрытой панели") { !book.wifi.state.invite.isEmpty }
        book.sidebarShown = true
        try await until("Отмена скрытого приглашения") { book.wifi.state.port == 0 }
        try await snap(window, "01-empty-narrow")
        // Open the sidebar popover while the compact window is still fully visible.
        // The test build uses only loopback and never publishes Bonjour.
        try await until("Кнопка синхронизации в боковой панели") {
            wifiButton.midX > 150 && wifiButton.midY > 450
        }
        try await click(window, wifiButton.midX, wifiButton.midY)
        try await until("Локальное приглашение") { book.wifi.state.port > 0 }
        let port = book.wifi.state.port
        window.miniaturize(nil)
        try await until("Окно свёрнуто") { window.isMiniaturized }
        try check(book.wifi.state.port == port, "Сворачивание сохраняет подключение")
        window.deminiaturize(nil)
        try await until("Окно развёрнуто") { !window.isMiniaturized }
        window.performClose(nil)
        try check(!window.isVisible, "Окно закрывается")
        try await until("Остановка обмена при закрытии") { book.wifi.state.port == 0 }
        _ = app.applicationShouldHandleReopen(NSApp, hasVisibleWindows: false)
        try check(window.isVisible, "Возврат из Dock")

        window.setContentSize(NSSize(width: 1110, height: 758))
        window.center()
        window.appearance = NSAppearance(named: .aqua)
        for (name, color) in [("Дневник", "moss"), ("Испанский", "clay"), ("Идеи", "blue")] {
            book.saveSettings(["action": "book", "name": name, "color": color, "prompt": "Тестовая инструкция"])
            try await verify(book)
        }
        let journal = book.books.first { book.library?.name($0) == "Дневник" }!
        let spanish = book.books.first { book.library?.name($0) == "Испанский" }!
        try check(book.books.count == 3 && book.title == "Идеи", "Создание тетрадей")
        try await snap(window, "01-empty-book")
        book.toggleFavorite(spanish)
        try check(book.books.first == spanish, "Избранное")
        book.dialog = .settings
        try await until("Настройки") { window.attachedSheet != nil }
        try await snap(window.attachedSheet!, "02-settings")
        book.wifi.resume(book)
        book.wifi.run("invite", book)
        try await until("Приглашение через панель") { book.wifi.state.invite.hasPrefix("nab1|127.0.0.1|") }
        try check(WifiDetails.qr(book.wifi.state.invite) != nil, "QR-код приглашения")
        book.dialog = nil
        try await until("Закрытие настроек") { window.attachedSheet == nil }
        try check(book.wifi.state.port != 0, "Настройки не управляют приглашением")
        book.wifi.run("cancel", book)
        try await until("Закрытие QR отзывает код") { book.wifi.state.port == 0 }
        await book.wifi.stop(book)
        try await optionalInstructions(app)
        let initial = book.archive!
        book.saveSettings([
            "action": "default", "model": initial.model, "prompt": initial.default,
            "effort": "low", "fast": true, "apiKey": "synthetic-placeholder",
        ])
        try await verify(book)
        let key = try await book.processor.call("key-status", as: KeyStatus.self)
        try check(key.configured && book.archive?.fast == true, "Настройки и имитация Связки ключей")
        book.importPhoto(base.appending(path: "broken.jpg"))
        await book.waitForChanges()
        try check(book.problem != nil && book.library?.byID.isEmpty == true, "Повреждённый файл")
        book.problem = nil
        let firstPhoto = base.appending(path: "scan-0.jpg")
        book.importPhoto(firstPhoto)
        try await verify(book)
        guard case .photo(let raw, let photo) = book.dialog else { throw NotebookError("Нет предпросмотра") }
        try await until("Импорт") { window.attachedSheet != nil }
        try await snap(window.attachedSheet!, "03-import")
        book.cancelPhoto(photo)
        try await verify(book)
        try await until("Отмена фото") { window.attachedSheet == nil }
        try await book.reload()
        try check(book.library?.byID.isEmpty == true, "Отмена не создаёт листы")
        let rotated = try await book.processor.call("photo", ["rotation": 90], data: raw, as: PhotoPreview.self)
        try check(rotated.rotation == 90 && rotated.width == photo.height, "Поворот снимка")
        book.cancelPhoto(rotated)
        try await verify(book)

        let denied = FixtureCamera()
        denied.denied = true
        book.scan(source: denied)
        try await until("Отказ в разрешении") { book.camera == nil }
        try check(book.problem != nil, "Отказ объяснён")
        book.problem = nil
        // Explicit historical file imports exercise legacy spread reading,
        // numbering, thumbnails, OCR and edits without a live spread mode.
        for i in 0..<5 {
            let path = base.appending(path: "scan-\(i).jpg")
            book.importPhoto(path)
            try await verify(book)
            guard case .photo(_, let draft) = book.dialog else { throw NotebookError("Нет архивного снимка") }
            book.prepare(draft, corners: draft.corners!, mode: "spread")
            try await verify(book)
            try await until("Импорт завершён") { book.dialog == nil && window.attachedSheet == nil }
            book.back()
        }
        try check(book.library?.count(Shelf.inbox) == 10, "Десять архивных листов в стопке")
        try await book.reload()
        book.go(Shelf.inbox)
        let pages = book.pages
        for (i, leaf) in pages.enumerated() {
            try check(leaf.side == (i.isMultiple(of: 2) ? "left" : "right"), "Стороны разворота")
            let original = try await book.image(leaf, view: "original")
            let source = try Data(contentsOf: base.appending(path: "scan-\(i/2).jpg"))
            try check(original == source, "Порядок и оригинал \(i)")
        }
        try await snap(window, "04-stack")
        book.go(spanish)
        try await snap(window, "04-empty-book-with-stack")
        book.go(Shelf.recent)
        try check(book.pages.first?.id == pages[8].id && book.pages[1].id == pages[9].id, "Последние сканы")
        book.go(Shelf.inbox)
        book.click(pages[0], modifiers: .command)
        book.click(pages[5], modifiers: .shift)
        try check(book.selection.count == 6, "Выделение диапазона")
        book.edit("move", book.selected, fields: ["book": journal])
        try await verify(book)
        try check(book.pages.count == 4 && book.library?.count(Shelf.recent) == 10, "Перенос без копий")
        book.go(journal)
        for i in [1, 2, 4, 5] {
            book.edit("number", [book.pages[i]], fields: ["number": String(38 + i)])
            try await verify(book)
        }
        try check(book.pages[3].info.number == nil, "Пропущенный номер остался пустым")
        book.click(book.pages[1], modifiers: .command)
        book.click(book.pages[2], modifiers: .command)
        try await snap(window, "13-selection")
        book.go(Shelf.inbox)
        book.edit("move", book.pages, fields: ["book": spanish])
        try await verify(book)
        try check(book.shelf == spanish && book.library?.count(Shelf.inbox) == 0, "Переход в тетрадь")
        book.go(journal)
        try check(!book.canFilter && book.pages.allSatisfy { book.mark(for: $0) == .blank }, "Без ответов")
        let leaf = book.pages[0]
        try await sampleLayout(app, leaf: leaf, phase: "before")
        let plan = try await book.planReading([leaf], batch: false)
        try mode("hold")
        book.recognize(plan)
        try await until("Первый запрос") { (try? calls().count) == 1 }
        try check(book.queue?.hasWaiting == false && book.mark(for: leaf) == .sending, "Один запрос")
        try await sampleLayout(app, leaf: leaf, phase: "during")
        try mode("normal")
        await book.queue?.task?.value
        try check(book.page?.info.number == "38" && book.readingMode == .scan, "Не переключать на текст")
        try check(book.canFilter && book.mark(for: book.page!) == .done, "Текст и доступные фильтры")
        try await sampleLayout(app, leaf: book.page!, phase: "after")
        try await verify(book)
        try await snap(window, "05-reader")
        book.readingMode = .text
        try await snap(window, "06-text")
        book.sidebarShown = false
        try await snap(window, "06-text-wide")
        book.sidebarShown = true
        window.setContentSize(NSSize(width: 645, height: 590))
        try await snap(window, "07-narrow")
        try check(book.readingMode == .text && book.page?.id == pages[0].id, "Сохранение открытого листа")
        book.back()
        try await snap(window, "08-narrow-grid")
        window.setContentSize(NSSize(width: 1110, height: 758))
        window.center()
        try await snap(window, "09-library")
        try await languages(app)
        try await more(app, journal: journal, spanish: spanish)
    }

    static func singlePage(_ app: Application) async throws {
        let book = app.book
        try await verify(book)
        UIString.shared.select(.en, defaults: book.defaults)
        let oldCount = book.library?.count(Shelf.inbox) ?? 0
        let requests = try calls()
        let source = FixtureCamera()
        book.scan(source: source)
        try await until("Новая камера: один лист") { book.camera?.phase == .live }
        let scanner = book.camera!
        try check(scanner.automatic, "Один лист по умолчанию")
        captureButton = .zero
        let preview = app.window!
        preview.setContentSize(NSSize(width: 1000, height: 620))
        preview.center()
        preview.makeKeyAndOrderFront(nil)
        func bytes(_ i: Int) throws -> Data { try Data(contentsOf: base.appending(path: "single-\(i).jpg")) }
        let a = try bytes(0), b = try bytes(1), c = try bytes(2)
        scanner.testFrame = a
        scanner.setAutomatic(false)
        for t in [0,160,320,480] { await source.frame?(CameraFrame(jpeg: a, timeMs: t)) }
        try check(scanner.report?.captures == 0, "Авто выключено")
        try await snap(preview, "19-single-camera")
        preview.setContentSize(NSSize(width: 645, height: 590))
        try await snap(preview, "19-single-camera-narrow")
        preview.setContentSize(NSSize(width: 1000, height: 620))
        try await until("Ручная кнопка видна") { captureButton.width > 80 && captureButton.midX > 510 && captureButton.midX < 630 && captureButton.midY > 560 }
        print("Capture button bounds: \(captureButton), window: \(preview.contentView!.frame), live: \(scanner.phase == .live)")
        try await click(preview, captureButton.midX, captureButton.midY)
        try check(scanner.manualArmed, "Ручная кнопка нажата")
        await source.frame?(CameraFrame(jpeg: a,timeMs: 640))
        try check(scanner.reviewImage != nil && scanner.reviewRaw == a && scanner.report?.captures == 0, "Ручное фото без записи")
        try await snap(preview, "20-single-review")
        await scanner.retryReview()
        try check(scanner.reviewRaw == nil, "Отмена с возвратом к камере")
        scanner.captureManual()
        await source.frame?(CameraFrame(jpeg: b,timeMs: 800))
        try check(scanner.reviewImage != nil && scanner.reviewRaw == b, "Повторный выбор свежего кадра")
        await scanner.saveReview()
        try check(scanner.report?.captures == 1 && scanner.report?.pages == 1, "Один лист вручную")
        scanner.setAutomatic(true)
        try await Task.sleep(for: .milliseconds(1510))
        scanner.testFrame = c
        let slow = base.appending(path: "slow-detector")
        try Data().write(to: slow)
        func time(_ origin: ContinuousClock.Instant, _ start: Int) -> Int {
            let delta = origin.duration(to: .now).components
            return start + Int(delta.seconds * 1000 + delta.attoseconds / 1_000_000_000_000_000)
        }
        let start = ContinuousClock.now
        for _ in 0..<3 {
            await source.frame?(CameraFrame(jpeg: c, timeMs: time(start,4000)))
            print("Slow fixture arrival-to-result: \(Int(scanner.testAnalysisMS)) ms")
            try check(scanner.testAnalysisMS >= 600 && scanner.testAnalysisMS < 1000, "Медленный предварительный анализ не просрочил кадр")
        }
        try check(scanner.report?.captures == 1 && scanner.guide?.status == "confirming", "Требуется новый кадр")
        // Do not wait for the screenshot animation: the next frame needs
        // to be genuinely fresh and keep the original sensor timestamp gap.
        try await snap(preview, "21-single-auto-confirm", wait: 0)
        await source.frame?(CameraFrame(jpeg: c, timeMs: time(start,4000)))
        try check(scanner.testAnalysisMS < 600, "Подтверждение не повторяет медленный глобальный поиск")
        try check(scanner.report?.captures == 2 && scanner.report?.pages == 2, "Медленный детектор: один лист автоматически")
        print("Fresh fixture arrival-to-result: \(Int(scanner.testAnalysisMS)) ms; commit: \(Int(scanner.testCommitMS)) ms")
        try await Task.sleep(for: .milliseconds(1510))
        let d = try bytes(3), e = try bytes(4)
        let turnStart = ContinuousClock.now
        scanner.testFrame = d
        for _ in 0..<2 { await source.frame?(CameraFrame(jpeg: d, timeMs: time(turnStart,10000))) }
        let delayed = Task { await source.frame?(CameraFrame(jpeg: d, timeMs: time(turnStart,10000))) }
        try await Task.sleep(for: .milliseconds(180))
        scanner.testFrame = e
        await delayed.value
        try check(scanner.guide?.status == "confirming" && scanner.report?.captures == 2, "Старый кадр не записан до подтверждения")
        await source.frame?(CameraFrame(jpeg: e,timeMs: time(turnStart,10000)))
        try check(scanner.report?.captures == 2 && scanner.guide?.status != "processing", "Перелистывание во время анализа отменило старый кадр")
        try FileManager.default.removeItem(at: slow)
        scanner.captureManual()
        let spread = try Data(contentsOf: base.appending(path: "scan-0.jpg"))
        await source.frame?(CameraFrame(jpeg: spread,timeMs: time(turnStart,10000)))
        try check(scanner.reviewRaw == spread && scanner.reviewImage == nil, "Разворот не принят как один лист")
        try await snap(preview, "22-single-fallback")
        await scanner.adjustReview()
        try await verify(book)
        try await until("Ручная разметка") { preview.attachedSheet != nil }
        guard case .photo(let original, let draft) = book.dialog else { throw NotebookError("Нет ручной разметки") }
        try check(original == spread && draft.singleOnly == true && draft.corners == nil, "Исходник передан в разметку без изменения")
        try await snap(preview.attachedSheet!, "23-single-adjust")
        book.prepare(draft, corners: PhotoPreview.full, mode: "single")
        try await verify(book)
        try await until("Исходное фото сохранено") { book.dialog == nil && preview.attachedSheet == nil }
        try check(book.camera == nil && source.stopped, "Источник остановлен")
        try check(book.library?.count(Shelf.inbox) == oldCount+3, "Два скана и одно явно сохранённое фото")
        guard let kept = book.page else { throw NotebookError("Нет сохранённого исходника") }
        let keptOriginal = try await book.image(kept, view: "original")
        try check(kept.side == "single" && keptOriginal == spread,
                  "Целое фото сохранено одной записью без разреза")
        book.back()
        let captures = book.library!.pages(in: Shelf.inbox).filter { $0.frame.key == scanner.lastKey }
        try check(captures.count == 1 && captures.first?.side == "single", "Один лист без разреза")
        try check(try await book.image(captures[0], view: "original") == c, "Исходный JPEG сохранён без изменений")
        try check(try calls() == requests, "Съёмка не вызывает OCR")
        try Data().write(to: base.appending(path: "hold-single-commit"))
        let second = FixtureCamera()
        second.onStop = { try? Data().write(to: base.appending(path: "stopped-single")) }
        book.scan(source: second)
        try await until("Снова камера") { book.camera?.phase == .live }
        let stopped = book.camera!
        stopped.testFrame = e
        for t in [0,160,320] { await second.frame?(CameraFrame(jpeg: e,timeMs: t)) }
        try check(stopped.guide?.status == "confirming", "Новый кадр перед остановкой")
        // A proof that arrives too late keeps the original commit deadline.
        await second.frame?(CameraFrame(jpeg: e, timeMs: 480,
            arrival: .now.advanced(by: .milliseconds(-820))))
        try check(stopped.testAnalysisMS >= 800 && stopped.report?.captures == 0 &&
                  !FileManager.default.fileExists(atPath: base.appending(path: "saving-single").path),
                  "Просроченное подтверждение не записано")
        for t in [640,800,960] { await second.frame?(CameraFrame(jpeg: e,timeMs: t)) }
        try check(stopped.guide?.status == "confirming", "Новая серия после просроченного подтверждения")
        let finish = Task { await second.frame?(CameraFrame(jpeg: e,timeMs: 1120)) }
        try await until("Single-page commit in progress") {
            FileManager.default.fileExists(atPath: base.appending(path: "saving-single").path)
        }
        try check(stopped.guide?.status == "processing" && stopped.report?.pages == 0, "Снимок ещё не опубликован")
        await stopped.stop()
        await finish.value
        try check(second.stopped && stopped.report?.pages == 1 && book.camera == nil, "Завершение во время записи одного листа")
        try check(book.library?.count(Shelf.inbox) == oldCount+4, "Сохранён четвёртый лист")
        try check(try calls() == requests, "Нет OCR даже при остановке")
        print("OK · один лист, ручная кнопка, review, retry, авто, медленный детектор и смена страницы, ручная разметка, оригинал, остановка при записи")
    }

}
