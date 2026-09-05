import Foundation

actor CaptureBank {
    nonisolated let root: URL

    init(fileManager: FileManager = .default) {
        let base = try? fileManager.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        root = (base ?? fileManager.temporaryDirectory).appending(path: "captures", directoryHint: .isDirectory)
        try? fileManager.createDirectory(at: root, withIntermediateDirectories: true)
    }

    init(root: URL) {
        self.root = root
        try? FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    func captures() -> [LocalCapture] {
        let keys: Set<URLResourceKey> = [.isDirectoryKey, .contentModificationDateKey, .fileSizeKey]
        let directories = (try? FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: Array(keys))) ?? []
        return directories.compactMap { directory in
            let face = directory.appending(path: "face.mp4")
            let dtl = directory.appending(path: "dtl.mp4")
            guard FileManager.default.fileExists(atPath: face.path), FileManager.default.fileExists(atPath: dtl.path) else { return nil }
            let faceValues = try? face.resourceValues(forKeys: keys)
            let dtlValues = try? dtl.resourceValues(forKeys: keys)
            let timingURL = directory.appending(path: "timing.json")
            let timing = (try? Data(contentsOf: timingURL)).flatMap {
                try? JSONDecoder().decode(CaptureTimingMetadata.self, from: $0)
            }
            let date = max(faceValues?.contentModificationDate ?? .distantPast, dtlValues?.contentModificationDate ?? .distantPast)
            return LocalCapture(
                id: directory.lastPathComponent,
                capturedAt: date,
                faceBytes: Int64(faceValues?.fileSize ?? 0),
                dtlBytes: Int64(dtlValues?.fileSize ?? 0),
                session: GolfSession(
                    id: directory.lastPathComponent, faceVideoURL: face, dtlVideoURL: dtl, fps: 30,
                    faceRecordingStartedAtSeconds: timing?.faceRecordingStartedAtSeconds,
                    dtlRecordingStartedAtSeconds: timing?.dtlRecordingStartedAtSeconds
                )
            )
        }.sorted { $0.capturedAt > $1.capturedAt }
    }
}
