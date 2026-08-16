import SwiftUI

struct RootView: View {
    @ObservedObject var viewModel: AppViewModel

    var body: some View {
        Group {
            switch viewModel.state {
            case .discovering(let message):
                CaptureView(cameras: [], scanning: true, status: message, onScan: viewModel.scan, onRecord: viewModel.record, onBank: viewModel.openBank, onSettings: { viewModel.showSettings = true }, onAlign: viewModel.openAlignment)
            case .ready(let cameras, let summary):
                CaptureView(cameras: cameras, scanning: false, status: summary, onScan: viewModel.scan, onRecord: viewModel.record, onBank: viewModel.openBank, onSettings: { viewModel.showSettings = true }, onAlign: viewModel.openAlignment)
            case .recording(let cameras, let remaining):
                RecordingView(cameras: cameras, stage: .recording, secondsRemaining: remaining, detail: "Both cameras are recording")
            case .working(let cameras, let stage, let detail):
                RecordingView(cameras: cameras, stage: stage, secondsRemaining: nil, detail: detail)
            case .review(let session):
                ReviewView(session: session, onDone: viewModel.leaveReview)
            case .error(let message):
                ErrorView(message: message, retry: viewModel.scan)
            }
        }
        .background(Color.black.ignoresSafeArea())
        .sheet(isPresented: $viewModel.showSettings) {
            SettingsView(
                settings: viewModel.settings,
                testResults: viewModel.testResults,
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
            CameraAlignmentView(settings: viewModel.settings)
        }
    }
}
