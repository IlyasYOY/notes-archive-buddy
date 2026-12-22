import Foundation
import Vision
import Darwin
import ImageIO

// A local, line-delimited JSON worker. No camera, no network and no OCR ground truth.
enum Failure: Error { case command, missing, noFeature }
let directory = URL(fileURLWithPath: FileManager.default.currentDirectoryPath)
    .appendingPathComponent("var", isDirectory: true).resolvingSymlinksInPath()
var features: [String: VNFeaturePrintObservation] = [:]

func source(_ name: String) throws -> URL {
    let url = URL(fileURLWithPath: name).resolvingSymlinksInPath().standardizedFileURL
    guard url.path.hasPrefix(directory.path + "/"),
          ["png","jpg","jpeg","tiff","heic","webp"].contains(url.pathExtension.lowercased()),
          FileManager.default.fileExists(atPath: url.path) else { throw Failure.missing }
    return url
}

func request() throws -> VNRecognizeTextRequest {
    let r = VNRecognizeTextRequest()
    r.recognitionLevel = .accurate
    r.usesLanguageCorrection = false
    let languages = try r.supportedRecognitionLanguages()
    let selected = ["ru", "en"].compactMap { prefix in
        languages.first { $0 == prefix || $0.hasPrefix(prefix + "-") }
    }
    if !selected.isEmpty { r.recognitionLanguages = selected }
    return r
}

func feature(_ name: String) throws -> VNFeaturePrintObservation {
    if let f = features[name] { return f }
    let r = VNGenerateImageFeaturePrintRequest()
    try VNImageRequestHandler(url: source(name), options: [:]).perform([r])
    guard let f = r.results?.first as? VNFeaturePrintObservation else { throw Failure.noFeature }
    if features.count >= 256 { features.removeAll() }
    features[name] = f
    return f
}

func run(_ obj: [String: Any]) throws -> [String: Any] {
    let op = obj["op"] as? String
    if op == "info" {
        let r = try request()
        return ["languages":try r.supportedRecognitionLanguages(),
                "selected":r.recognitionLanguages, "revision":r.revision,
                "featureRevision":VNGenerateImageFeaturePrintRequest().revision,
                "documentRevision":VNDetectDocumentSegmentationRequest().revision,
                "os": ProcessInfo.processInfo.operatingSystemVersionString]
    }
    let handler: VNImageRequestHandler
    if op == "document", let input = obj["jpeg"] as? String,
       input.utf8.count < 4_000_000, let data = Data(base64Encoded: input) {
        // In-memory preview. Rejected camera frames never reach the filesystem.
        handler = VNImageRequestHandler(data: data, options: [:])
    } else {
        guard let file = obj["path"] as? String else { throw Failure.command }
        handler = try VNImageRequestHandler(url: source(file), options: [:])
    }
    switch op {
    case "ocr":
        let r = try request()
        try handler.perform([r])
        let lines: [[String: Any]] = (r.results ?? []).compactMap { observation in
            guard let result = observation.topCandidates(1).first else { return nil }
            let rect=observation.boundingBox
            return ["text":result.string, "confidence":result.confidence,
                    "box":[rect.minX, 1-rect.maxY, rect.maxX, 1-rect.minY]]
        }
        return ["lines":lines]
    case "document":
        let r = VNDetectDocumentSegmentationRequest()
        try handler.perform([r])
        if let rect = r.results?.first {
            let points = [rect.topLeft,rect.topRight,rect.bottomRight,rect.bottomLeft]
            return ["quad":points.map { [Double($0.x),1-Double($0.y)] },"confidence":rect.confidence]
        }
        return ["quad":NSNull()]
    case "compare":
        guard let references = obj["references"] as? [String] else { throw Failure.command }
        guard let file = obj["path"] as? String else { throw Failure.command }
        let f = try feature(file)
        let distances = try references.map { ref -> Float in
            var d: Float = 0
            try f.computeDistance(&d,to: feature(ref))
            return d
        }
        return ["distances": distances]
    default:
        throw Failure.command
    }
}

while let line = readLine() {
    autoreleasepool {
        var reply: [String:Any]
        let start = DispatchTime.now().uptimeNanoseconds
        do {
            guard let obj = try JSONSerialization.jsonObject(with: Data(line.utf8)) as? [String:Any] else {
                throw Failure.command
            }
            reply = try run(obj)
        } catch {
            let err = error as NSError
            reply = ["error":"\(err.domain) \(err.code)"]
        }
        var usage = rusage()
        getrusage(RUSAGE_SELF,&usage)
        reply["rssMiB"] = Double(usage.ru_maxrss)/1048576.0
        reply["elapsedMs"] = Double(DispatchTime.now().uptimeNanoseconds - start)/1e6
        let payload = (try? JSONSerialization.data(withJSONObject: reply)) ?? Data("{\"error\":\"JSON\"}".utf8)
        FileHandle.standardOutput.write(payload + Data([10]))
    }
}
