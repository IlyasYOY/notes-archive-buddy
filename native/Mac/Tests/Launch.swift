import AppKit

extension NativeTests {
    static func helperPID(_ application: NSRunningApplication) throws -> pid_t? {
        let process = Process()
        let pipe = Pipe()
        process.executableURL = URL(filePath: "/usr/bin/pgrep")
        process.arguments = ["-P", String(application.processIdentifier), "-x", "Processor"]
        process.standardOutput = pipe
        try process.run()
        process.waitUntilExit()
        let data = pipe.fileHandleForReading.readDataToEndOfFile()
        return Int32(String(decoding: data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines))
    }

    /// Ask Launch Services for a new instance of this exact local bundle, never the installed app.
    static func checkLaunch(_ url: URL) async {
        var running: NSRunningApplication?
        do {
            let config = NSWorkspace.OpenConfiguration()
            config.createsNewApplicationInstance = true
            config.addsToRecentItems = false
            config.arguments = ["--probe"]
            config.environment = ["PATH": "/usr/bin:/bin"]
            let app = try await NSWorkspace.shared.openApplication(at: url, configuration: config)
            try check(
                app.bundleIdentifier == "app.notesbuddy.archive.mac" && app.bundleURL?.path == url.path,
                "Запущен другой пакет")
            running = app
            try await until("Запуск приложения через Launch Services") {
                app.isFinishedLaunching && (try? helperPID(app)) != nil
            }
            try await Task.sleep(for: .seconds(1))
            guard let pid = try helperPID(app) else { throw NotebookError("Обработчик завершился при запуске") }
            try check(app.activationPolicy == .regular, "Обычное приложение Dock")
            try check(app.terminate(), "Завершение приложения")
            try await until("Выход обработчика и окна") { app.isTerminated && kill(pid, 0) != 0 }
            print("OK · Launch Services, Dock, отдельный обработчик, завершение обоих процессов")
            exit(0)
        } catch {
            if let running, !running.isTerminated { running.terminate() }
            FileHandle.standardError.write(Data("Проверка запуска · \(error.localizedDescription)\n".utf8))
            exit(1)
        }
    }
}
