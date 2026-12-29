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
            } else {
                try await exercise(app)
                try check(UIString.shared.language == .en, "Preserved UI selection until quit")
            }
            print("OK · окно, импорт, пять разворотов, библиотека, поворот и очередь")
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
        // Model the recording independently of external windows which may cover the test UI.
        // Actual window visibility and disconnection are exercised separately.
        let capture = Notebook(processor: book.processor, defaults: book.defaults)
        try await capture.reload()
        let source = FixtureCamera()
        source.onStop = { try? Data().write(to: base.appending(path: "stopped")) }
        capture.scan(source: source)
        try await until("Съёмка") { capture.camera?.phase == .live }
        let scanner = capture.camera!
        let preview = NSWindow(contentViewController: NSHostingController(rootView: ScannerView(scanner: scanner)))
        preview.setContentSize(NSSize(width: 1000, height: 620))
        preview.orderFront(nil)
        defer { preview.orderOut(nil) }
        for i in 0..<5 {
            let bytes = try Data(contentsOf: base.appending(path: "scan-\(i).jpg"))
            scanner.testFrame = bytes
            let start = i * 4000
            for step in 0..<2 {
                await source.frame?(CameraFrame(jpeg: bytes, timeMs: start + step * 160))
                try check(
                    scanner.phase == .live,
                    "Камера остановилась на кадре \(i) · \(capture.problem ?? "нет ответа")")
                try check(scanner.guide?.progress == Double(step) / 2, "Подтверждённое удержание")
            }
            if i == 0 {
                try await snap(preview, "14-scanner", wait: 220)
                let missing = try Data(contentsOf: base.appending(path: "lost-edge.jpg"))
                scanner.testFrame = missing
                await source.frame?(CameraFrame(jpeg: missing, timeMs: 320))
                try check(scanner.guide?.status == "tracking" && scanner.guide?.progress == 0.5, "Утрата края")
                try await snap(preview, "18-scanner-tracking", wait: 240)
                scanner.testFrame = bytes
                await source.frame?(CameraFrame(jpeg: bytes, timeMs: 480))
                try check(scanner.guide?.status == "hold" && scanner.guide?.progress == 0.5, "Возврат края")
                preview.setContentSize(NSSize(width: 645, height: 590))
            } else if i == 1 {
                try await snap(preview, "15-scanner-narrow", wait: 220)
            }
            let trigger = CameraFrame(jpeg: bytes, timeMs: i == 0 ? 640 : start + 320)
            if i == 4 {
                let last = Task { await source.frame?(trigger) }
                try await until("Запись последнего разворота") {
                    scanner.phase != .live
                        || FileManager.default.fileExists(atPath: base.appending(path: "saving").path)
                }
                try check(scanner.phase == .live && scanner.report?.pages == 8, "Пятый кадр ещё не опубликован")
                try check(scanner.guide?.status == "processing" && scanner.guide?.progress == 1, "Обработка до подтверждения")
                try await snap(preview, "17-scanner-processing")
                await scanner.stop()
                await last.value
            } else {
                await source.frame?(trigger)
                try check(scanner.report?.captures == i + 1, "Принят разворот \(i)")
                await source.frame?(CameraFrame(jpeg: bytes, timeMs: trigger.timeMs + 160))
                try check(scanner.guide?.status == "saved", "Пауза после записи")
                if i == 0 { try await snap(preview, "16-scanner-saved") }
                try await Task.sleep(for: .milliseconds(1510))
                await source.frame?(CameraFrame(jpeg: bytes, timeMs: trigger.timeMs + 1600))
                try check(scanner.report?.status == "duplicate", "Повтор пропущен")
            }
        }
        preview.orderOut(nil)
        try check(
            source.stopped && capture.camera == nil && scanner.report?.pages == 10, "Завершение во время записи")
        try check(capture.shelf == Shelf.inbox && capture.pages.count == 10, "Десять листов в стопке")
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

}
