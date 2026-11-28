import SwiftUI

struct RootView: View {
    @ObservedObject var viewModel: AppViewModel

    var body: some View {
        Group {
            switch viewModel.state {
            case .discovering(let message):
                CaptureView(cameras: [], scanning: true, status: message, onScan: viewModel.scan, onRecord: viewModel.record, onBank: viewModel.openBank, onSettings: { viewModel.showSettings = true }, onAlign: viewModel.openAlignment, onAddGolfCam: { viewModel.showAddGolfCam = true })
            case .ready(let cameras, let summary):
                CaptureView(cameras: cameras, scanning: false, status: summary, onScan: viewModel.scan, onRecord: viewModel.record, onBank: viewModel.openBank, onSettings: { viewModel.showSettings = true }, onAlign: viewModel.openAlignment, onAddGolfCam: { viewModel.showAddGolfCam = true })
            case .recording(let cameras, let elapsed):
                RecordingView(cameras: cameras, stage: .recording, secondsRemaining: elapsed, detail: "Both cameras are recording", onStop: viewModel.stopRecording)
            case .working(let cameras, let stage, let detail):
                RecordingView(cameras: cameras, stage: stage, secondsRemaining: nil, detail: detail)
            case .review(let session):
                ReviewView(media: session, onDone: viewModel.leaveReview)
            case .swingSelection(_, _, let detection, let review, let error):
                PostStopSwingView(detection: detection, review: review, error: error, onUse: viewModel.useCandidate,
                                  onPrevious: viewModel.previousCandidate, onNext: viewModel.nextCandidate,
                                  onRetry: viewModel.retryPostStopDetection, onRaw: viewModel.reviewRawCapture, onDone: viewModel.scan)
            case .error(let message):
                ErrorView(message: message, retry: viewModel.scan)
            }
        }
        .background(Color.black.ignoresSafeArea())
        .sheet(isPresented: $viewModel.showSettings) {
            SettingsView(
                settings: viewModel.settings,
                membership: viewModel.systemMembership,
                verified: viewModel.activeURLs,
                testResults: viewModel.testResults,
                swingLab: viewModel.swingLab,
                onManageSystem: viewModel.openSystemManagement,
                onSave: viewModel.saveSettings,
                onTest: viewModel.testCamera,
                onRestore: viewModel.restoreDefaults,
                onDone: viewModel.closeSettings
            )
        }
        .sheet(isPresented: $viewModel.showVideoBank) {
            VideoBankView(captures: viewModel.captures, onRefresh: viewModel.refreshBank, onOpen: viewModel.open)
        }
        .fullScreenCover(isPresented: $viewModel.showAlignment) {
            CameraAlignmentView(addresses: viewModel.activeURLs, settings: viewModel.settings)
        }
        .sheet(isPresented: $viewModel.showAddGolfCam, onDismiss: viewModel.finishAddGolfCam) {
            AddGolfCamView(viewModel: viewModel.makeAddGolfCamViewModel())
        }
    }
}
