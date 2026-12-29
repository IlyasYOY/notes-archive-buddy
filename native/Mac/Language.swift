import Foundation
import Observation

enum InterfaceLanguage: String {
    case system, en, ru

    static func resolve(_ preferences: [String]) -> Self {
        for tag in preferences {
            switch Locale(identifier: tag).language.languageCode?.identifier {
            case "en": return .en
            case "ru": return .ru
            default: continue
            }
        }
        return .en
    }
}

/// The app has one UI and one main menu. Read this observable preference at
/// presentation time so changes preserve the current window, sheet and drafts.
@MainActor @Observable
final class UIString {
    static let shared = UIString()
    private(set) var preference: InterfaceLanguage = .system
    private(set) var language: InterfaceLanguage = .en
    @ObservationIgnored var preferredLanguages: () -> [String] = { Locale.preferredLanguages }
    @ObservationIgnored var onChange: (() -> Void)?
    private let key = "interfaceLanguage"
    var locale: Locale { Locale(identifier: language.rawValue) }
    static var redo: String { shared.language == .en ? "Redo" : "Повторить" }

    func load(_ defaults: UserDefaults) {
        preference = InterfaceLanguage(rawValue: defaults.string(forKey: key) ?? "") ?? .system
        refresh()
    }

    func refresh() {
        let resolved = preference == .system ? InterfaceLanguage.resolve(preferredLanguages()) : preference
        guard resolved != language else { return }
        language = resolved
        onChange?()
    }

    func select(_ value: InterfaceLanguage, defaults: UserDefaults) {
        defaults.set(value.rawValue, forKey: key)
        preference = value
        refresh()
    }

    // Read the selected table explicitly. Bundle's preferred language follows
    // macOS and will not change when the user switches languages in Settings.
    static let english: [String: String] = {
        #if NAB_TESTS
            let root = URL(filePath: "native/Mac", directoryHint: .isDirectory)
        #else
            guard let root = Bundle.main.resourceURL else { return [:] }
        #endif
        let url = root.appending(path: "en.lproj/Interface.strings")
        guard let data = try? Data(contentsOf: url) else { return [:] }
        return (try? PropertyListDecoder().decode([String: String].self, from: data)) ?? [:]
    }()
}

@MainActor func effortLabel(_ code: String) -> String {
    switch code {
    case "none": tr("Нет")
    case "low": tr("Низкий")
    case "medium": tr("Средний")
    case "high": tr("Высокий")
    case "xhigh": tr("Очень высокий")
    case "max": tr("Максимальный")
    default: code
    }
}

/// Only pass app labels and processor errors here. Archive values, prompts,
/// notebook names and recognized text are always displayed verbatim.
@MainActor func tr(_ source: String, _ values: String...) -> String {
    let text = UIString.shared.language == .en ? UIString.english[source] ?? source : source
    return values.isEmpty ? text : String(format: text, arguments: values)
}
