import Foundation

@MainActor
final class ShareModel: ObservableObject {

    enum State {
        case loading
        case ready(ShareTargets)
        case uploading(ShareAction, Double)
        case done(ShareAction)
        /// Something went wrong that another try may fix.
        case failed(message: String, retry: ShareAction?)
        /// The server said no for good, for example because it already has the file.
        case rejected(message: String)
        /// Only the app can go on from here, the files wait for it there.
        case needsApp(message: String)
        case unreadable
    }

    /// The server takes no more in one go, see ShareTargetUploadRequest in flux-core.
    private static let maxFiles = 10

    @Published private(set) var state = State.loading
    @Published private(set) var files: [SharedFile] = []

    @Published private(set) var server: ShareCredentials?

    let servers: [ShareCredentials]

    private let inbox: ShareInbox?
    private let openApp: () async -> Bool
    private let close: () -> Void
    private var upload: Task<Void, Never>?

    init(openApp: @escaping () async -> Bool, close: @escaping () -> Void) {
        servers = ShareCredentials.all()
        server = servers.first
        inbox = ShareInbox()
        self.openApp = openApp
        self.close = close
    }

    func start(with providers: [NSItemProvider]) async {
        files = await inbox?.collect(providers) ?? []

        guard !files.isEmpty else {
            state = .unreadable
            return
        }

        guard files.count <= Self.maxFiles else {
            await handOver(message: String(localized: "Open nuxbe to continue. Your files are waiting there."))
            return
        }

        await loadActions()
    }

    func loadActions() async {
        guard let server, let api = ShareTargetApi(server) else {
            // Signed out or a server that never handed out a token, the app knows which it is.
            // With several servers the user may want another one, so the card stays.
            await handOver(
                message: String(localized: "Open nuxbe to continue. Your files are waiting there."),
                automatically: servers.count < 2
            )
            return
        }

        state = .loading

        do {
            let targets = try await api.targets(for: files)
            guard server.id == self.server?.id else { return }
            state = .ready(targets)
        } catch {
            guard server.id == self.server?.id else { return }
            await handle(error, during: nil)
        }
    }

    func select(_ server: ShareCredentials) async {
        guard server.id != self.server?.id else { return }

        inbox?.withdraw()
        self.server = server
        await loadActions()
    }

    func run(_ action: ShareAction) {
        guard let server, let api = ShareTargetApi(server) else { return }

        inbox?.withdraw()
        state = .uploading(action, 0)

        upload = Task {
            do {
                try await api.run(action, on: files) { progress in
                    guard case .uploading = self.state else { return }
                    self.state = .uploading(action, progress)
                }

                state = .done(action)
                inbox?.discard()
                try? await Task.sleep(nanoseconds: 1_800_000_000)
                close()
            } catch {
                guard !Task.isCancelled else { return }
                await handle(error, during: action)
            }
        }
    }

    func openInApp() async {
        inbox?.handOver(files, to: server)

        if await openApp() {
            close()
        } else {
            state = .needsApp(message: String(localized: "Please open nuxbe yourself. Your files are waiting there."))
        }
    }

    /// Closing after a failure keeps the files for the app, everything else drops them.
    func dismiss() {
        upload?.cancel()

        switch state {
        case .needsApp, .failed: break
        // The answer is still missing and nobody will see it, so the app offers the files again
        case .uploading(_, let progress) where progress >= 1: inbox?.handOver(files, to: server)
        default: inbox?.discard()
        }

        close()
    }

    private func handle(_ error: Error, during action: ShareAction?) async {
        switch error as? ShareTargetError {
        case .signedOut:
            if let server {
                ShareCredentials.removeToken(of: server.id)
            }
            await handOver(message: String(localized: "You are signed out. Sign in to nuxbe, your files are waiting there."), automatically: false)
        case .unsupported:
            await handOver(message: String(localized: "Open nuxbe to continue. Your files are waiting there."))
        case .offline:
            inbox?.handOver(files, to: server)
            state = .failed(
                message: String(localized: "No connection to the server. Your files are kept until you share something else, you can also continue later in nuxbe."),
                retry: action
            )
        case .tooLarge:
            state = .rejected(message: String(localized: "The files are too large for the server."))
        case .refused(let message?):
            state = .rejected(message: message)
        case .refused(nil):
            inbox?.handOver(files, to: server)
            state = .failed(
                message: String(localized: "The server could not process the files. Please try again."),
                retry: action
            )
        case nil:
            inbox?.handOver(files, to: server)
            state = .failed(message: String(localized: "The files could not be sent. Please try again."), retry: action)
        }
    }

    /// The app has the same choice, so it opens by itself where that is all there is to do.
    private func handOver(message: String, automatically: Bool = true) async {
        inbox?.handOver(files, to: server)

        if automatically, await openApp() {
            close()
            return
        }

        state = .needsApp(message: message)
    }
}
