import SwiftUI

@main
struct GolfCamApp: App {
    @StateObject private var viewModel = AppViewModel()

    var body: some Scene {
        WindowGroup {
            RootView(viewModel: viewModel)
                .preferredColorScheme(.dark)
                .task { viewModel.start() }
        }
    }
}
