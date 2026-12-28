import Darwin
import Foundation

struct NotebookError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

struct Acknowledged: Decodable, Sendable {}

private struct Envelope<Value: Decodable>: Decodable {
    let result: Value?
    let size: Int
    let error: String?
}

/// All mutable process and pipe state is confined to this serial queue. In particular we never
/// concurrently write a header and an image, or wait for a child on the UI thread.
private final class Connection: @unchecked Sendable {
    private let queue = DispatchQueue(label: "app.notesbuddy.archive.mac.processor", qos: .userInitiated)
    private let executable: URL
    private let arguments: [String]
    private let input = Pipe()
    private let output = Pipe()
    private var child: Process?
    private let exited = DispatchGroup()
    private var closed = false
    private let stopped = NotebookError("Обработчик недоступен. Закрой приложение и запусти его ещё раз.")

    init(executable: URL, arguments: [String]) {
        self.executable = executable
        self.arguments = arguments
    }

    func freshConnection() -> Connection {
        Connection(executable: executable, arguments: arguments)
    }

    private func launch() throws {
        guard !closed else { throw stopped }
        guard child == nil else { return }
        let process = Process()
        process.executableURL = executable
        process.arguments = arguments
        process.standardInput = input
        process.standardOutput = output
        process.standardError = FileHandle.nullDevice
        // A disconnected child must produce a write error, never take down the entire app.
        _ = fcntl(input.fileHandleForWriting.fileDescriptor, F_SETNOSIGPIPE, 1)
        // The queue can resume on a different worker thread after launch.
        // Observe exit up front, including when the helper exits before finish().
        exited.enter()
        process.terminationHandler = { [exited] _ in exited.leave() }
        do {
            try process.run()
        } catch {
            exited.leave()
            throw error
        }
        child = process
    }

    private func read(_ count: Int) throws -> Data {
        var bytes = Data()
        bytes.reserveCapacity(count)
        while bytes.count < count {
            guard let more = try output.fileHandleForReading.read(upToCount: count - bytes.count),
                !more.isEmpty
            else { throw stopped }
            bytes.append(more)
        }
        return bytes
    }

    private func exchange<Value: Decodable & Sendable>(
        _ header: Data, _ data: Data, _ type: Value.Type
    ) throws -> Value {
        try launch()
        var length = UInt32(header.count).bigEndian
        try input.fileHandleForWriting.write(contentsOf: withUnsafeBytes(of: &length) { Data($0) })
        try input.fileHandleForWriting.write(contentsOf: header)
        if !data.isEmpty { try input.fileHandleForWriting.write(contentsOf: data) }
        let size = try read(4).reduce(0) { $0 << 8 | Int($1) }
        guard size > 0, size <= 128 << 20 else { throw stopped }
        let reply = try JSONDecoder().decode(Envelope<Value>.self, from: read(size))
        guard reply.size >= 0, reply.size <= 256 << 20 else { throw stopped }
        if reply.size > 0 {
            guard let image = try read(reply.size) as? Value else { throw stopped }
            return image
        }
        if let error = reply.error { throw NotebookError(error) }
        guard let result = reply.result else { throw stopped }
        return result
    }

    func send<Value: Decodable & Sendable>(
        _ header: Data, _ data: Data, _ type: Value.Type
    ) async throws -> Value {
        try await withCheckedThrowingContinuation { continuation in
            queue.async {
                do {
                    let result = try self.exchange(header, data, type)
                    continuation.resume(returning: result)
                } catch let error as NotebookError {
                    continuation.resume(throwing: error)
                } catch {
                    // A truncated or unrecognisable reply cannot safely be retried, especially OCR.
                    self.closePipes()
                    continuation.resume(throwing: self.stopped)
                }
            }
        }
    }

    private func closePipes() {
        closed = true
        try? input.fileHandleForWriting.close()
        try? output.fileHandleForReading.close()
    }

    func finish() async {
        await withCheckedContinuation { continuation in
            queue.async {
                self.closePipes()
                self.exited.notify(queue: self.queue) {
                    self.child = nil
                    continuation.resume()
                }
            }
        }
    }
}

@MainActor
final class Processor {
    private var connection: Connection

    // Only the empty startup screen may retry. Never replay an interrupted edit or API call.
    func retryStartup() async {
        await connection.finish()
        connection = connection.freshConnection()
    }

    init(executable: URL, arguments: [String] = []) {
        connection = Connection(executable: executable, arguments: arguments)
    }

    convenience init(probe: Bool = false) {
        self.init(
            executable: Bundle.main.bundleURL.appending(path: "Contents/Resources/Processor/Processor"),
            arguments: probe ? ["--probe"] : [])
    }

    @discardableResult
    func call<Value: Decodable & Sendable>(
        _ command: String, _ args: [String: Any] = [:], data: Data = Data(), as: Value.Type
    ) async throws -> Value {
        try Task.checkCancellation()
        let maxBytes = command == "photo" ? 32 << 20 : command == "frame" ? 12 << 20 : 0
        guard data.count <= maxBytes else { throw NotebookError("Снимок слишком большой.") }
        let header = try JSONSerialization.data(withJSONObject: [
            "command": command, "args": args, "size": data.count,
        ])
        guard header.count <= 2 << 20 else { throw NotebookError("Выбери меньше листов.") }
        return try await connection.send(header, data, Value.self)
    }

    func apply(_ command: String, _ args: [String: Any] = [:]) async throws {
        try await call(command, args, as: Acknowledged.self)
    }

    func finish() async { await connection.finish() }
}
