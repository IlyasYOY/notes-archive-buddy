@preconcurrency import AVFoundation
import CoreImage
import Foundation
import Observation

struct CameraChoice: Identifiable, Sendable {
    let id, name: String
}
struct CameraFrame: Sendable {
    let jpeg: Data
    let timeMs: Int
    var arrival: ContinuousClock.Instant = .now
    var continuous = true
}

typealias FrameSink = @MainActor @Sendable (CameraFrame) async -> Void
typealias LossHandler = @MainActor @Sendable () -> Void

protocol VideoSource: AnyObject {
    @MainActor var preview: AVCaptureSession? { get }
    @MainActor func devices() async throws -> [CameraChoice]
    @MainActor func start(id: String, frame: @escaping FrameSink, lost: @escaping LossHandler) async throws
    @MainActor func stop() async
}

/// AVFoundation configuration, conversion and backpressure are confined to sessionQueue.
/// The main thread only attaches a preview layer. Nothing requests or records audio.
final class MacCamera: NSObject, VideoSource, AVCaptureVideoDataOutputSampleBufferDelegate, @unchecked Sendable {
    private let sessionQueue = DispatchQueue(label: "app.notesbuddy.mac.video", qos: .userInitiated)
    private let session = AVCaptureSession()
    private let context = CIContext(options: [.cacheIntermediates: false])
    private var observers = [NSObjectProtocol]()
    private var sink: FrameSink?
    private var lost: LossHandler?
    private var inFlight = false
    private var lastFrame: Double = -.infinity
    private var lastArrival: ContinuousClock.Instant?
    private var origin: Double?

    @MainActor var preview: AVCaptureSession? { session }

    @MainActor func devices() async throws -> [CameraChoice] {
        let status = AVCaptureDevice.authorizationStatus(for: .video)
        let authorized: Bool
        if status == .notDetermined {
            authorized = await AVCaptureDevice.requestAccess(for: .video)
        } else {
            authorized = status == .authorized
        }
        guard authorized else {
            throw NotebookError(
                "Нет доступа к камере. Разреши его в Системных настройках → Конфиденциальность и безопасность → Камера. Фото можно открыть без разрешения."
            )
        }
        return await withCheckedContinuation { continuation in
            sessionQueue.async {
                let discovery = AVCaptureDevice.DiscoverySession(
                    deviceTypes: [.builtInWideAngleCamera, .external, .continuityCamera],
                    mediaType: .video, position: .unspecified)
                let list = discovery.devices.map { CameraChoice(id: $0.uniqueID, name: $0.localizedName) }
                continuation.resume(returning: list)
            }
        }
    }

    @MainActor func start(id: String, frame: @escaping FrameSink, lost: @escaping LossHandler) async throws {
        try await withCheckedThrowingContinuation { continuation in
            sessionQueue.async {
                do {
                    try self.configure(id: id, frame: frame, lost: lost)
                    self.session.startRunning()
                    guard self.session.isRunning else { throw NotebookError("Камера не запустилась.") }
                    continuation.resume()
                } catch {
                    continuation.resume(throwing: error)
                }
            }
        }
    }

    private func configure(id: String, frame: @escaping FrameSink, lost: @escaping LossHandler) throws {
        guard let device = AVCaptureDevice(uniqueID: id), device.hasMediaType(.video) else {
            throw NotebookError("Не удалось найти выбранную камеру.")
        }
        let input = try AVCaptureDeviceInput(device: device)
        let output = AVCaptureVideoDataOutput()
        session.beginConfiguration()
        defer { session.commitConfiguration() }
        guard session.canAddInput(input) else { throw NotebookError("Камера недоступна.") }
        session.addInput(input)
        for preset: AVCaptureSession.Preset in [.hd4K3840x2160, .hd1920x1080, .hd1280x720] {
            if session.canSetSessionPreset(preset) {
                session.sessionPreset = preset
                break
            }
        }
        guard session.canAddOutput(output) else { throw NotebookError("Не удалось получить изображение.") }
        session.addOutput(output)
        output.alwaysDiscardsLateVideoFrames = true
        output.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
        output.setSampleBufferDelegate(self, queue: sessionQueue)
        if let connection = output.connection(with: .video), connection.isVideoMirroringSupported {
            connection.automaticallyAdjustsVideoMirroring = false
            connection.isVideoMirrored = false
        }
        self.sink = frame
        self.lost = lost
        let center = NotificationCenter.default
        for (name, source): (Notification.Name, AnyObject) in [
            (AVCaptureSession.runtimeErrorNotification, session),
            (AVCaptureSession.wasInterruptedNotification, session),
            (AVCaptureDevice.wasDisconnectedNotification, device),
        ] {
            observers.append(
                center.addObserver(forName: name, object: source, queue: nil) { _ in
                    Task { @MainActor in lost() }
                })
        }
    }

    func captureOutput(
        _ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection
    ) {
        let time = CMSampleBufferGetPresentationTimeStamp(sampleBuffer).seconds
        guard let sink, !inFlight, time.isFinite, time - lastFrame >= 0.159,
            let buffer = CMSampleBufferGetImageBuffer(sampleBuffer)
        else { return }
        let arrival = ContinuousClock.now
        if origin == nil { origin = time }
        let ms = Int(((time - (origin ?? time)) * 1000).rounded())
        var continuous = true
        if let lastArrival {
            let delta = lastArrival.duration(to: arrival).components
            let elapsed = Double(delta.seconds) + Double(delta.attoseconds) / 1e18
            continuous = abs(elapsed - (time - lastFrame)) <= 0.180
        }
        lastFrame = time
        lastArrival = arrival
        let image = CIImage(cvPixelBuffer: buffer)
        let scale = min(
            1, 3840 / max(image.extent.width, image.extent.height),
            sqrt(12_000_000 / (image.extent.width * image.extent.height)))
        let scaled = image.transformed(by: .init(scaleX: scale, y: scale))
        guard
            let jpeg = context.jpegRepresentation(
                of: scaled, colorSpace: CGColorSpace(name: CGColorSpace.sRGB)!,
                options: [kCGImageDestinationLossyCompressionQuality as CIImageRepresentationOption: 0.92])
        else {
            if let lost { Task { @MainActor in lost() } }
            return
        }
        inFlight = true
        Task { [weak self] in
            await sink(CameraFrame(jpeg: jpeg, timeMs: ms, arrival: arrival, continuous: continuous))
            guard let self else { return }
            self.sessionQueue.async { self.inFlight = false }
        }
    }

    @MainActor func stop() async {
        await withCheckedContinuation { continuation in
            sessionQueue.async {
                self.sink = nil
                self.lost = nil
                for token in self.observers { NotificationCenter.default.removeObserver(token) }
                self.observers.removeAll()
                self.session.stopRunning()
                self.session.beginConfiguration()
                for output in self.session.outputs {
                    (output as? AVCaptureVideoDataOutput)?.setSampleBufferDelegate(nil, queue: nil)
                    self.session.removeOutput(output)
                }
                for input in self.session.inputs { self.session.removeInput(input) }
                self.session.commitConfiguration()
                continuation.resume()
            }
        }
    }
}

@Observable @MainActor
final class Scanner {
    enum Phase { case requesting, choose, starting, live, stopping }
    let source: VideoSource
    let processor: Processor
    weak var owner: Notebook?
    var phase = Phase.requesting
    var choices = [CameraChoice]()
    var report: ScanReport?
    var guide: ScanReport?
    var automatic = true
    private(set) var reviewRaw: Data?
    private(set) var reviewImage: Data?
    private(set) var committing = false
    private var manualAt: ContinuousClock.Instant?
    private var manualInFlight = false
    private var generation = 0
    var manualArmed: Bool { manualAt != nil || manualInFlight }
    #if NAB_TESTS
    var testFrame: Data?
    var testAnalysisMS = 0.0
    var testCommitMS = 0.0
    private func milliseconds(since start: ContinuousClock.Instant) -> Double {
        let d = start.duration(to: .now).components
        return Double(d.seconds) * 1000 + Double(d.attoseconds) / 1e15
    }
    #endif
    @ObservationIgnored private var expire: Task<Void, Never>?
    private var resumeAt: ContinuousClock.Instant?
    var recent: [Data] = []
    var lastKey: String?
    private var reserved = false
    @ObservationIgnored private var startup: Task<Void, Never>?
    @ObservationIgnored private var pending: Task<Void, Never>?
    @ObservationIgnored private var ending: Task<Void, Never>?

    init(owner: Notebook, source: VideoSource) {
        self.owner = owner
        self.source = source
        self.processor = owner.processor
    }

    func request() {
        startup = Task {
            do {
                let list = try await source.devices()
                guard phase == .requesting else { return }
                guard let first = list.first else {
                    throw NotebookError("Не найдена камера. Подключи её или открой фото.")
                }
                choices = list
                phase = .choose
                if list.count == 1 { begin(first.id) }
            } catch { fail(error) }
        }
    }

    func begin(_ id: String) {
        guard phase == .choose else { return }
        phase = .starting
        startup = Task {
            do {
                guard phase == .starting else { return }
                try await processor.apply("start")
                reserved = true
                guard phase == .starting else { return }
                try await connect(id)
                if phase == .starting { phase = .live }
            } catch { fail(error) }
        }
    }

    private func connect(_ id: String) async throws {
        try await source.start(id: id) { [weak self] frame in
            await self?.receive(frame)
        } lost: { [weak self] in
            self?.fail(NotebookError("Камера отключена. Записанные листы сохранены в стопке."))
        }
    }

    func setAutomatic(_ value: Bool) {
        guard !committing, reviewRaw == nil, !manualArmed, value != automatic else { return }
        automatic = value
        guide = nil
        generation += 1
    }

    func captureManual() {
        guard phase == .live, !committing, reviewRaw == nil, !manualArmed else { return }
        manualAt = .now
        generation += 1
        guide = nil
    }

    private func record(_ update: ScanReport) {
        report = update
        guide = update
        if let key = update.key {
            lastKey = key
            if let thumbnail = update.thumbnails?["single"] { recent = [thumbnail] } else { recent = [] }
            resumeAt = .now.advanced(by: .milliseconds(1500))
        }
    }

    func saveReview() async {
        guard phase == .live, !committing, pending == nil,
              reviewRaw != nil, reviewImage != nil else { return }
        committing = true
        let task = Task { [self] in
            defer { pending = nil; committing = false }
            do {
                let update = try await processor.call("commit-frame", as: ScanReport.self)
                record(update)
                if update.key != nil || update.status == "duplicate" {
                    reviewRaw = nil
                    reviewImage = nil
                } else {
                    reviewImage = nil
                }
            } catch { fail(error) }
        }
        pending = task
        await task.value
    }

    func retryReview() async {
        guard phase == .live, !committing, pending == nil, reviewRaw != nil else { return }
        committing = true
        let task = Task { [self] in
            defer { pending = nil; committing = false }
            do {
                try await processor.apply("discard-frame")
                reviewRaw = nil
                reviewImage = nil
                guide = nil
                resumeAt = .now
                generation += 1
            } catch { fail(error) }
        }
        pending = task
        await task.value
    }

    func adjustReview() async {
        guard phase == .live, !committing, pending == nil, let raw = reviewRaw else { return }
        committing = true
        await stop()
        owner?.reviewCameraPhoto(raw)
    }

    func receive(_ frame: CameraFrame) async {
        guard pending == nil, phase == .live, reviewRaw == nil else { return }
        if let resumeAt, frame.arrival < resumeAt, manualAt == nil { return }
        if let manualAt, frame.arrival < manualAt { return }
        let manual = manualAt != nil
        let attempt = generation
        let deadline = frame.arrival.advanced(by: .milliseconds(1100))
        guard ContinuousClock.now < deadline else { return }
        if manual { manualAt = nil; manualInFlight = true }
        let task = Task { [self] in
            defer { pending = nil; if manual { manualInFlight = false } }
            do {
                var update = try await processor.call(
                    "frame", ["timeMs": frame.timeMs,
                              "manual": manual, "automatic": automatic, "generation": attempt,
                              "continuous": frame.continuous], data: frame.jpeg, as: ScanReport.self)
                #if NAB_TESTS
                testAnalysisMS = milliseconds(since: frame.arrival)
                #endif
                guard phase == .live, attempt == generation else {
                    if update.status == "processing" || update.status == "review" {
                        try await processor.apply("discard-frame")
                    }
                    return
                }
                if manual {
                    expire?.cancel()
                    reviewRaw = frame.jpeg
                    reviewImage = update.reviewImage
                    guide = update
                    return
                }
                // A slow global search is provisional: only a newer
                // independently checked frame can yield a commit ticket.
                // Keep the original 800 ms commit-age limit; allow the
                // provisional result up to the 1 s sensor timestamp gap.
                let budget = update.status == "processing" ? 800 : 1000
                let analysisDeadline = frame.arrival.advanced(by: .milliseconds(budget))
                guard ContinuousClock.now < analysisDeadline else {
                    try await processor.apply("discard-frame")
                    return
                }
                expire?.cancel()
                guide = update
                report = update
                if update.status == "processing" {
                    committing = true
                    defer { committing = false }
                    // This pending ticket belongs to a separately confirmed frame.
                    #if NAB_TESTS
                    let commitStarted = ContinuousClock.now
                    #endif
                    update = try await processor.call("commit-frame", as: ScanReport.self)
                    #if NAB_TESTS
                    testCommitMS = milliseconds(since: commitStarted)
                    #endif
                    record(update)
                }
                if update.key == nil {
                    expire = Task { [weak self] in
                        do { try await Task.sleep(until: deadline, clock: .continuous) }
                        catch { return }
                        self?.guide = nil
                    }
                }
            } catch { fail(error) }
        }
        pending = task
        await task.value
    }

    private func fail(_ error: Error) {
        guard phase != .stopping else { return }
        owner?.problem = error.localizedDescription
        Task { await stop() }
    }

    func stop() async {
        if let ending {
            await ending.value
            return
        }
        phase = .stopping
        expire?.cancel()
        let task = Task {
            await startup?.value
            await source.stop()
            await pending?.value
            reviewRaw = nil
            reviewImage = nil
            manualAt = nil
            manualInFlight = false
            if reserved {
                do { try await processor.apply("end") } catch { owner?.problem = error.localizedDescription }
                do { try await owner?.showCapture(lastKey, openFirst: false) } catch {
                    owner?.problem = error.localizedDescription
                }
            }
            owner?.camera = nil
        }
        ending = task
        await task.value
    }
}

extension Notebook {
    func scan(source: VideoSource = MacCamera()) {
        guard canActivate else { return }
        problem = nil
        notice = nil
        let scanner = Scanner(owner: self, source: source)
        camera = scanner
        scanner.request()
    }

    func stopScanning() {
        guard let camera else { return }
        Task { await camera.stop() }
    }
}
