import UIKit
import CoreMedia
import CoreVideo

struct DisplayContent {
    static func simpleLine(
        connTitle: String, ip: String?, latency: String?, connIsNone: Bool,
        showConn: Bool, showIP: Bool, showLatency: Bool,
        waiting: String = "查詢中…", allOff: String = "所有顯示功能已關閉"
    ) -> String {
        if !showConn && !showIP && !showLatency { return allOff }
        if connIsNone { return connTitle }
        var parts: [String] = []
        if showConn { parts.append(connTitle) }
        if showIP { parts.append(ip.flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : $0 } ?? waiting) }
        if showLatency { parts.append(latency ?? "-- ms") }
        return parts.joined(separator: " · ")
    }
    static func lines(state: NetState, settings: AppSettings) -> [String] {
        if settings.overlayStyle == .simple {
            return [simpleLine(connTitle: state.connType.title, ip: state.publicIP,
                               latency: state.latencyMs.map { "\($0) ms" }, connIsNone: state.connType == .none,
                               showConn: settings.showConnInfo, showIP: settings.queryIP && settings.showPublicIP, showLatency: settings.probeLatency && settings.showLatency)]
        }
        var lines: [String] = []
        if settings.queryIP && settings.showPublicIP {
            lines.append("公網 IP  \(state.publicIP ?? "查詢中…")")
            let country = [state.country, state.countryCode.map { "(\($0))" }].compactMap { $0 }.joined(separator: " ")
            if settings.queryGeo { lines.append("\(country.isEmpty ? "國家待查" : country)／\(state.isp ?? "ISP 待查")") }
        }
        if settings.showConnInfo {
            lines.append("\(state.connType.title) · VPN \(state.vpnActive ? "開" : "關")")
            lines.append("內網 IP  \(state.localIP ?? "—")")
        }
        if settings.probeLatency && settings.showLatency { lines.append("延遲  \(state.latencyMs.map { "\($0) ms" } ?? "無回應")") }
        if settings.ipChangeAlert {
            lines.append("上次變動  \(state.lastIPChangeAt?.formatted(date: .omitted, time: .standard) ?? "尚無變動")")
        }
        return lines
    }
    static func color(state: NetState, settings: AppSettings, now: Date = Date()) -> UIColor {
        if !state.online { return .systemRed }
        if settings.ipChangeAlert, let changed = state.lastIPChangeAt, now.timeIntervalSince(changed) < 60 { return .systemOrange }
        return .systemGreen
    }
}

enum PiPFrameRenderer {
    static func sample(state: NetState, settings: AppSettings, renderSize: CGSize) -> CMSampleBuffer? {
        let lines = DisplayContent.lines(state: state, settings: settings)
        let width = max(640, min(1280, Int(renderSize.width)))
        let fontSize = settings.textSize.points * CGFloat(width) / 640
        let lineHeight = fontSize * 1.45
        let height = settings.overlayStyle == .simple ? width / 3
            : max(Int(CGFloat(width) * 9 / 16), Int(100 + CGFloat(lines.count) * lineHeight))
        var buffer: CVPixelBuffer?
        let attributes: [CFString: Any] = [kCVPixelBufferCGImageCompatibilityKey: true,
                                         kCVPixelBufferCGBitmapContextCompatibilityKey: true,
                                         kCVPixelBufferIOSurfacePropertiesKey: [:]]
        guard CVPixelBufferCreate(kCFAllocatorDefault, width, height, kCVPixelFormatType_32BGRA,
                                  attributes as CFDictionary, &buffer) == kCVReturnSuccess, let buffer else { return nil }
        CVPixelBufferLockBaseAddress(buffer, [])
        defer { CVPixelBufferUnlockBaseAddress(buffer, []) }
        guard let context = CGContext(data: CVPixelBufferGetBaseAddress(buffer), width: width, height: height,
                                      bitsPerComponent: 8, bytesPerRow: CVPixelBufferGetBytesPerRow(buffer),
                                      space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) else { return nil }
        context.translateBy(x: 0, y: CGFloat(height))
        context.scaleBy(x: 1, y: -1)
        UIGraphicsPushContext(context)
        defer { UIGraphicsPopContext() }
        UIColor(red: 0.035, green: 0.055, blue: 0.09, alpha: 1).setFill()
        context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        DisplayContent.color(state: state, settings: settings).setFill()
        if settings.overlayStyle == .simple {
            context.fillEllipse(in: CGRect(x: 24, y: CGFloat(height) / 2 - 8, width: 16, height: 16))
            let paragraph = NSMutableParagraphStyle()
            paragraph.lineBreakMode = .byTruncatingTail
            let font = UIFont.monospacedSystemFont(ofSize: fontSize, weight: .medium)
            let attributes: [NSAttributedString.Key: Any] = [
                .font: font, .foregroundColor: UIColor.white, .paragraphStyle: paragraph]
            lines[0].draw(in: CGRect(x: 52, y: (CGFloat(height) - font.lineHeight) / 2,
                                    width: CGFloat(width) - 76, height: font.lineHeight), withAttributes: attributes)
        } else {
            context.fillEllipse(in: CGRect(x: 24, y: 29, width: 16, height: 16))
            let paragraph = NSMutableParagraphStyle()
            paragraph.lineBreakMode = .byTruncatingMiddle
            let header: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: fontSize, weight: .semibold), .foregroundColor: UIColor.white]
            (state.online ? "網路在線" : "網路離線").draw(at: CGPoint(x: 52, y: 20), withAttributes: header)
            for (index, line) in lines.enumerated() {
                let attributes: [NSAttributedString.Key: Any] = [
                    .font: UIFont.monospacedSystemFont(ofSize: fontSize, weight: .medium),
                    .foregroundColor: UIColor.white, .paragraphStyle: paragraph]
                line.draw(in: CGRect(x: 24, y: 72 + CGFloat(index) * lineHeight, width: CGFloat(width) - 48, height: lineHeight), withAttributes: attributes)
            }
        }
        var format: CMVideoFormatDescription?
        guard CMVideoFormatDescriptionCreateForImageBuffer(allocator: kCFAllocatorDefault, imageBuffer: buffer, formatDescriptionOut: &format) == noErr,
              let format else { return nil }
        var timing = CMSampleTimingInfo(duration: CMTime(value: 1, timescale: 1),
                                        presentationTimeStamp: CMClockGetTime(CMClockGetHostTimeClock()), decodeTimeStamp: .invalid)
        var sample: CMSampleBuffer?
        guard CMSampleBufferCreateReadyWithImageBuffer(allocator: kCFAllocatorDefault, imageBuffer: buffer, formatDescription: format,
                                                      sampleTiming: &timing, sampleBufferOut: &sample) == noErr, let sample else { return nil }
        if let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: true), CFArrayGetCount(attachments) > 0 {
            let dictionary = unsafeBitCast(CFArrayGetValueAtIndex(attachments, 0), to: CFMutableDictionary.self)
            CFDictionarySetValue(dictionary, Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(), Unmanaged.passUnretained(kCFBooleanTrue).toOpaque())
        }
        return sample
    }
}
