import AppKit
import SwiftUI

#if !NAB_TESTS
    @main
    enum NotesArchiveBuddy {
        @MainActor static func main() {
            let app = NSApplication.shared
            let probe = CommandLine.arguments.contains("--probe")
            let defaults: UserDefaults
            if probe {
                // Launch Services acceptance must not read the installed app's preferences.
                defaults = UserDefaults(suiteName: "app.notesbuddy.tests." + UUID().uuidString)!
                guard UIString.english["Настройки"] == "Settings" else { exit(1) }
            } else {
                defaults = .standard
            }
            let delegate = Application(book: Notebook(processor: Processor(probe: probe), defaults: defaults))
            app.delegate = delegate
            app.setActivationPolicy(.regular)
            withExtendedLifetime(delegate) { app.run() }
        }
    }
#endif

@MainActor
final class Application: NSObject, NSApplicationDelegate, NSWindowDelegate {
    let book: Notebook
    private(set) var window: LibraryWindow!
    private var terminating = false
    private var safeToExit = false

    init(book: Notebook) { self.book = book }

    func applicationDidFinishLaunching(_ notification: Notification) {
        UIString.shared.load(book.defaults)
        NotificationCenter.default.addObserver(self, selector: #selector(localeChanged),
            name: NSLocale.currentLocaleDidChangeNotification, object: nil)
        UIString.shared.onChange = { [weak self] in
            guard let self else { return }
            NSApp.mainMenu = self.menu()
        }
        NSApp.mainMenu = menu()
        let root = MainView().environment(book)
        let controller = NSHostingController(rootView: root)
        controller.sizingOptions = []
        let main = LibraryWindow(
            contentRect: NSRect(x: 0, y: 0, width: 1110, height: 758),
            styleMask: [.titled, .resizable, .closable, .miniaturizable, .fullSizeContentView],
            backing: .buffered, defer: false)
        main.book = book
        main.delegate = self
        main.contentViewController = controller
        main.contentMinSize = NSSize(width: 640, height: 500)
        let available = main.screen?.visibleFrame.size ?? NSSize(width: 1110, height: 758)
        main.setContentSize(NSSize(width: min(1110, available.width), height: min(758, available.height)))
        main.titleVisibility = .hidden
        main.titlebarAppearsTransparent = true
        main.title = "Notes Archive Buddy"
        main.isReleasedWhenClosed = false
        main.isRestorable = false
        main.tabbingMode = .disallowed
        main.center()
        #if !NAB_TESTS
            if !CommandLine.arguments.contains("--probe") { main.setFrameAutosaveName("Library") }
        #endif
        self.window = main
        book.start()
        front()
        #if NAB_TESTS
            Task { await NativeTests.run(self) }
        #endif
    }

    @objc private func localeChanged() { UIString.shared.refresh() }

    func applicationDidBecomeActive(_ notification: Notification) { UIString.shared.refresh() }

    private func front() {
        #if !NAB_TESTS
            if !CommandLine.arguments.contains("--probe") { book.wifi.resume(book) }
        #endif
        if window.isMiniaturized { window.deminiaturize(nil) }
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if window != nil, !terminating { front() }
        return true
    }

    func windowWillClose(_ notification: Notification) {
        Task { await book.wifi.stop(book) }
        book.queue?.stopRequested = true
        book.stopScanning()
    }
    func windowWillMiniaturize(_ notification: Notification) { book.stopScanning() }
    func applicationWillHide(_ notification: Notification) { book.stopScanning() }
    func windowDidChangeOcclusionState(_ notification: Notification) {
        if window?.occlusionState.contains(.visible) == false { book.stopScanning() }
    }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        if safeToExit { return .terminateNow }
        // A modal .terminateLater run loop can block main-actor tasks, including the final
        // frame and recognition poll. Return to the normal event loop while they drain.
        if !terminating {
            terminating = true
            Task {
                await book.shutdown()
                safeToExit = true
                sender.terminate(nil)
            }
        }
        return .terminateCancel
    }

    @objc private func settings() {
        if book.canActivate {
            front()
            book.dialog = .settings
        }
    }
    @objc private func newBook() {
        if book.canActivate {
            front()
            book.dialog = .book(nil)
        }
    }
    @objc private func photo() {
        if book.canActivate {
            front()
            book.choosePhoto()
        }
    }
    @objc private func scan() {
        if book.canActivate {
            front()
            book.scan()
        }
    }
    @objc private func toggleSidebar() { if book.canNavigate { book.sidebarShown.toggle() } }
    @objc private func back() { if book.canNavigate { book.back() } }
    @objc private func reopen() { front() }
    @objc private func selectAllAction(_ sender: NSMenuItem) {
        if book.canNavigate && book.page == nil && window.attachedSheet == nil {
            book.selectAll()
        } else {
            NSApp.sendAction(#selector(NSResponder.selectAll(_:)), to: nil, from: sender)
        }
    }

    private func menu() -> NSMenu {
        let bar = NSMenu()
        func group(_ name: String) -> NSMenu {
            let item = bar.addItem(withTitle: name, action: nil, keyEquivalent: "")
            let menu = NSMenu(title: name)
            item.submenu = menu
            return menu
        }
        func add(
            _ menu: NSMenu, _ title: String, _ key: String, _ action: Selector,
            _ mods: NSEvent.ModifierFlags = .command, owner: AnyObject? = nil
        ) {
            let item = menu.addItem(withTitle: title, action: action, keyEquivalent: key)
            item.keyEquivalentModifierMask = mods
            item.target = owner
        }
        let app = group("Notes Archive Buddy")
        add(app, tr("О Notes Archive Buddy"), "", #selector(NSApplication.orderFrontStandardAboutPanel(_:)))
        app.addItem(.separator())
        add(app, tr("Настройки…"), ",", #selector(settings), owner: self)
        app.addItem(.separator())
        add(app, tr("Скрыть Notes Archive Buddy"), "h", #selector(NSApplication.hide(_:)))
        add(app, tr("Скрыть остальные"), "h", #selector(NSApplication.hideOtherApplications(_:)), [.command, .option])
        add(app, tr("Показать все"), "", #selector(NSApplication.unhideAllApplications(_:)))
        app.addItem(.separator())
        add(app, tr("Завершить Notes Archive Buddy"), "q", #selector(NSApplication.terminate(_:)))
        let file = group(tr("Файл"))
        add(file, tr("Новая тетрадь…"), "n", #selector(newBook), owner: self)
        add(file, tr("Открыть фото…"), "o", #selector(photo), owner: self)
        add(file, tr("Сканировать"), "s", #selector(scan), [.command, .shift], owner: self)
        file.addItem(.separator())
        add(file, tr("Закрыть окно"), "w", #selector(NSWindow.performClose(_:)))
        let edit = group(tr("Правка"))
        add(edit, tr("Отменить"), "z", Selector(("undo:")))
        add(edit, UIString.redo, "z", Selector(("redo:")), [.command, .shift])
        edit.addItem(.separator())
        add(edit, tr("Вырезать"), "x", #selector(NSText.cut(_:)))
        add(edit, tr("Скопировать"), "c", #selector(NSText.copy(_:)))
        add(edit, tr("Вставить"), "v", #selector(NSText.paste(_:)))
        add(edit, tr("Выбрать все"), "a", #selector(selectAllAction(_:)), owner: self)
        let view = group(tr("Вид"))
        add(view, tr("К миниатюрам"), "[", #selector(back), owner: self)
        add(view, tr("Боковая панель"), "s", #selector(toggleSidebar), [.command, .control], owner: self)
        add(view, tr("Полноэкранный режим"), "f", #selector(NSWindow.toggleFullScreen(_:)), [.command, .control])
        let windows = group(tr("Окно"))
        add(windows, tr("Свернуть"), "m", #selector(NSWindow.performMiniaturize(_:)))
        add(windows, tr("Изменить масштаб"), "", #selector(NSWindow.performZoom(_:)))
        add(windows, tr("Библиотека"), "1", #selector(reopen), owner: self)
        NSApp.windowsMenu = windows
        return bar
    }
}

final class LibraryWindow: NSWindow {
    weak var book: Notebook?

    #if NAB_TESTS
        // Keep the fixture geometry even on a runner whose virtual display is smaller.
        override func constrainFrameRect(_ frameRect: NSRect, to screen: NSScreen?) -> NSRect {
            frameRect
        }
    #endif

    // An already occluded window has no further occlusion change on orderOut.
    override func orderOut(_ sender: Any?) {
        book?.stopScanning()
        super.orderOut(sender)
    }

    override func keyDown(with event: NSEvent) {
        guard let book, attachedSheet == nil else {
            super.keyDown(with: event)
            return
        }
        if event.keyCode == 53, book.camera != nil {
            book.stopScanning()
            return
        }
        guard book.canNavigate, event.modifierFlags.intersection([.command, .control, .option]).isEmpty
        else {
            super.keyDown(with: event)
            return
        }
        switch event.keyCode {
        case 53: book.back()
        case 123, 124: book.step(event.keyCode == 123 ? -1 : 1, extending: event.modifierFlags.contains(.shift))
        case 36, 49:
            if book.page == nil, let leaf = book.pages.first(where: { $0.id == book.anchor }) {
                book.open(leaf)
            } else if event.keyCode == 49 {
                book.back()
            }
        case 51 where book.canEdit:
            let selection = book.page.map { [$0] } ?? book.selected
            if !selection.isEmpty, selection.allSatisfy(\.editable) {
                book.edit("trash", selection, fields: ["remove": true])
            }
        default: super.keyDown(with: event)
        }
    }
}
