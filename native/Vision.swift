import Foundation
import Vision

enum Failure: Error { case command }

func run(_ obj: [String: Any]) throws -> [String: Any] {
    if obj["op"] as? String == "info" {
        return ["documentRevision": VNDetectDocumentSegmentationRequest().revision]
    }
    guard obj["op"] as? String == "document", let input = obj["jpeg"] as? String,
          input.utf8.count < 4_000_000, let data = Data(base64Encoded: input) else {
        throw Failure.command
    }
    let request = VNDetectDocumentSegmentationRequest()
    try VNImageRequestHandler(data: data, options: [:]).perform([request])
    guard let rect = request.results?.first else { return ["quad": NSNull()] }
    let points = [rect.topLeft, rect.topRight, rect.bottomRight, rect.bottomLeft]
    return ["quad": points.map { [Double($0.x), 1 - Double($0.y)] }, "confidence": rect.confidence]
}

while let line = readLine() {
    autoreleasepool {
        var reply: [String:Any]
        do {
            guard let obj = try JSONSerialization.jsonObject(with: Data(line.utf8)) as? [String:Any] else {
                throw Failure.command
            }
            reply = try run(obj)
        } catch {
            let err = error as NSError
            reply = ["error":"\(err.domain) \(err.code)"]
        }
        let payload = (try? JSONSerialization.data(withJSONObject: reply)) ?? Data("{\"error\":\"JSON\"}".utf8)
        FileHandle.standardOutput.write(payload + Data([10]))
    }
}
