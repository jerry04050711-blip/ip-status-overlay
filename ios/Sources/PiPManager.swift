import SwiftUI
import AVKit
import AVFoundation
import CoreMedia
import Combine

@MainActor
final class PiPManager: NSObject, ObservableObject, AVPictureInPictureSampleBufferPlaybackDelegate, AVPictureInPictureControllerDelegate {
    let displayLayer = AVSampleBufferDisplayLayer()
    @Published private(set) var isActive = false
    @Published private(set) var isPossible = false
    @Published private(set) var errorMessage: String?
    let isSupported = AVPictureInPictureController.isPictureInPictureSupported()
    private var controller: AVPictureInPictureController?
    private var observation: NSKeyValueObservation?
    private var subscriptions = Set<AnyCancellable>()
    private var frameTask: Task<Void, Never>?
    private var renderSize = CGSize(width: 640, height: 360)
    private weak var engine: MonitorEngine?
    private weak var settings: AppSettings?
    override init() {
        super.init()
        displayLayer.videoGravity = .resizeAspect
        guard isSupported else { return }
        let source = AVPictureInPictureController.ContentSource(sampleBufferDisplayLayer: displayLayer, playbackDelegate: self)
        let controller = AVPictureInPictureController(contentSource: source)
        controller.delegate = self
        controller.requiresLinearPlayback = true
        controller.canStartPictureInPictureAutomaticallyFromInline = false
        self.controller = controller
        observation = controller.observe(\.isPictureInPicturePossible, options: [.initial, .new]) { [weak self] controller, _ in
            let possible = controller.isPictureInPicturePossible
            Task { @MainActor in self?.isPossible = possible }
        }
    }
    func bind(engine: MonitorEngine, settings: AppSettings) {
        guard self.engine == nil else { return }
        self.engine = engine
        self.settings = settings
        engine.objectWillChange.merge(with: settings.objectWillChange).sink { [weak self] _ in
            Task { @MainActor in self?.drawFrame() }
        }.store(in: &subscriptions)
        drawFrame()
    }
    private func startFrames() {
        frameTask?.cancel()
        frameTask = Task { [weak self] in
            while !Task.isCancelled {
                self?.drawFrame()
                do { try await Task.sleep(for: .seconds(1)) } catch { return }
            }
        }
    }
    func toggle() {
        guard let controller else { errorMessage = "此裝置不支援畫中畫"; return }
        if isActive { controller.stopPictureInPicture(); return }
        do {
            let audio = AVAudioSession.sharedInstance()
            try audio.setCategory(.playback, mode: .default, options: [.mixWithOthers])
            try audio.setActive(true)
            drawFrame()
            guard controller.isPictureInPicturePossible else {
                try? audio.setActive(false, options: .notifyOthersOnDeactivation)
                errorMessage = "畫中畫尚未就緒，請保持預覽可見後再試。"
                return
            }
            errorMessage = nil
            controller.startPictureInPicture()
        } catch { errorMessage = "畫中畫啟動失敗：\(error.localizedDescription)" }
    }
    private func drawFrame() {
        guard let engine, let settings else { return }
        if displayLayer.status == .failed || displayLayer.requiresFlushToResumeDecoding { displayLayer.flush() }
        guard displayLayer.isReadyForMoreMediaData,
              let sample = PiPFrameRenderer.sample(state: engine.state, settings: settings, renderSize: renderSize) else { return }
        displayLayer.enqueue(sample)
    }
    nonisolated func pictureInPictureController(_ pictureInPictureController: AVPictureInPictureController, setPlaying playing: Bool) {}
    nonisolated func pictureInPictureControllerTimeRangeForPlayback(_ pictureInPictureController: AVPictureInPictureController) -> CMTimeRange {
        CMTimeRange(start: .negativeInfinity, duration: .positiveInfinity)
    }
    nonisolated func pictureInPictureControllerIsPlaybackPaused(_ pictureInPictureController: AVPictureInPictureController) -> Bool { false }
    nonisolated func pictureInPictureController(_ pictureInPictureController: AVPictureInPictureController, didTransitionToRenderSize newRenderSize: CMVideoDimensions) {
        Task { @MainActor in
            renderSize = CGSize(width: Int(newRenderSize.width), height: Int(newRenderSize.height))
            drawFrame()
        }
    }
    nonisolated func pictureInPictureController(_ pictureInPictureController: AVPictureInPictureController, skipByInterval skipInterval: CMTime, completion completionHandler: @escaping () -> Void) { completionHandler() }
    nonisolated func pictureInPictureControllerDidStartPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
        Task { @MainActor in isActive = true; errorMessage = nil; startFrames() }
    }
    nonisolated func pictureInPictureControllerDidStopPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
        Task { @MainActor in endFrames() }
    }
    nonisolated func pictureInPictureController(_ pictureInPictureController: AVPictureInPictureController, failedToStartPictureInPictureWithError error: Error) {
        Task { @MainActor in
            endFrames()
            errorMessage = "畫中畫啟動失敗：\(error.localizedDescription)"
        }
    }
    private func endFrames() {
        frameTask?.cancel()
        isActive = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
    nonisolated func pictureInPictureController(_ pictureInPictureController: AVPictureInPictureController, restoreUserInterfaceForPictureInPictureStopWithCompletionHandler completionHandler: @escaping (Bool) -> Void) { completionHandler(true) }
}

final class PiPPreviewUIView: UIView {
    var sampleLayer: AVSampleBufferDisplayLayer?
    override func layoutSubviews() {
        super.layoutSubviews()
        sampleLayer?.frame = bounds
    }
}

struct PiPHostView: UIViewRepresentable {
    let manager: PiPManager
    func makeUIView(context: Context) -> PiPPreviewUIView {
        let view = PiPPreviewUIView()
        view.backgroundColor = .black
        view.sampleLayer = manager.displayLayer
        view.layer.addSublayer(manager.displayLayer)
        return view
    }
    func updateUIView(_ uiView: PiPPreviewUIView, context: Context) { uiView.setNeedsLayout() }
}
