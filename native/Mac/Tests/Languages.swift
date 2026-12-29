import AppKit

extension NativeTests {
    static var menuTitle: String? {
        NSApp.mainMenu?.items.first?.submenu?.items.first { $0.keyEquivalent == "," }?.title
    }

    static func settings(_ app: Application, selecting language: InterfaceLanguage) async throws {
        let window = app.window!
        languagePicker = .zero
        try key(window, 43, ",", command: true)
        try await until("Settings picker") { window.attachedSheet != nil && languagePicker.width > 90 }
        let sheet = window.attachedSheet!
        try await snap(sheet, "settings-" + UIString.shared.preference.rawValue)
        // The picker includes its leading label. Aim inside each segment as the label widths change.
        let offset = switch language {
        case .system: 0.73
        case .en: 0.44
        case .ru: 0.15
        }
        try await click(sheet, languagePicker.maxX - offset * languagePicker.width, languagePicker.midY)
        try await until("Language applies immediately") { UIString.shared.preference == language }
        try check(window.attachedSheet === sheet, "Preserved the open sheet")
        try await snap(sheet, "settings-" + language.rawValue)
        try key(sheet, 53, "\u{1b}")
        try await until("Closed Settings") { window.attachedSheet == nil }
    }

    static func optionalInstructions(_ app: Application) async throws {
        let book = app.book
        let window = app.window!
        let requests = try calls()
        func editor(_ view: NSView) -> NSTextView? {
            if let field = view as? NSTextView, !field.isFieldEditor { return field }
            for child in view.subviews {
                if let found = editor(child) { return found }
            }
            return nil
        }
        for (before, after) in [("", "Keep dates"), ("Keep dates", "")] {
            try key(window, 43, ",", command: true)
            try await until("Settings editor") {
                guard let content = window.attachedSheet?.contentView else { return false }
                return editor(content) != nil
            }
            let sheet = window.attachedSheet!
            let field = editor(sheet.contentView!)!
            try check(field.string == before, "Saved instructions in Settings")
            sheet.makeFirstResponder(field)
            field.selectAll(nil)
            if after.isEmpty {
                field.deleteBackward(nil)
            } else {
                field.insertText(after, replacementRange: field.selectedRange())
            }
            try await Task.sleep(for: .milliseconds(200))
            try check(field.string == after, "Edited instructions in Settings")
            try await click(sheet, sheet.contentView!.bounds.width - 64, sheet.contentView!.bounds.height - 39)
            try await until("Saved optional instructions") { window.attachedSheet == nil }
            try await verify(book)
            try check(book.archive?.default == after, "Persisted optional instructions")
        }
        try check(try calls() == requests, "Settings never start recognition")
    }

    static func languages(_ app: Application) async throws {
        let book = app.book
        let revision = book.archive!.revision
        let title = book.shelf == Shelf.recent ? "Recent Scans" : book.title
        let prompt = book.archive!.default
        let requests = try calls()
        let ui = UIString.shared
        try check(ui.preference == .system && menuTitle == "Настройки…" && leafCount(11) == "11 листов",
            "System follows the first supported language")
        ui.preferredLanguages = { ["fr-FR", "es"] }
        NotificationCenter.default.post(name: NSLocale.currentLocaleDidChangeNotification, object: nil)
        try check(menuTitle == "Settings…" && ui.preference == .system, "Unsupported languages fall back to English")
        ui.preferredLanguages = { ["de-DE", "ru-RU", "en"] }
        app.applicationDidBecomeActive(Notification(name: NSApplication.didBecomeActiveNotification))
        try check(menuTitle == "Настройки…", "System updates on activation")
        try await settings(app, selecting: .ru)
        try await snap(app.window, "library-ru")
        try await settings(app, selecting: .en)
        try check(menuTitle == "Settings…" && book.title == title, "Menu and collection title")
        try check(leafCount(1) == "1 page" && leafCount(11) == "11 pages", "English plurals")
        try check(tr("Достигнут лимит OpenAI. Проверь баланс и ограничения проекта.").hasPrefix("OpenAI limit"),
            "Processor error")
        try await snap(app.window, "library-en")
        try check(book.archive!.revision == revision && book.archive!.default == prompt, "Unchanged archive")
        try check(try calls() == requests, "No recognition requests")
    }
}
