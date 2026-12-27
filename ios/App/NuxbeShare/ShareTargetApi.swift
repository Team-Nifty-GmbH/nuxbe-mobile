import Foundation

struct ShareAction: Decodable, Identifiable {
    let name: String
    let label: String
    let icon: String
    let enabled: Bool

    var id: String { name }
}

struct ShareTargets: Decodable {
    let user: String
    let actions: [ShareAction]
}

enum ShareTargetError: Error {
    /// The token is gone: signed out, expired or revoked.
    case signedOut
    /// The server does not know the share target API yet.
    case unsupported
    case tooLarge
    case offline
    /// Refused with a message meant for the user, or without one.
    case refused(String?)
}

/// The share target API of a Flux server (ShareTargetController in flux-core).
final class ShareTargetApi: NSObject, URLSessionTaskDelegate {

    private struct Response<T: Decodable>: Decodable {
        let data: T
    }

    private struct Failure: Decodable {
        let errors: [String: [String]]?
    }

    private let serverUrl: URL
    private let token: String
    private var onProgress: ((Double) -> Void)?
    private lazy var session: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 60

        return URLSession(configuration: configuration, delegate: self, delegateQueue: .main)
    }()

    /// Nil for a server without a token.
    init?(_ server: ShareCredentials) {
        guard let token = server.token else { return nil }

        serverUrl = server.serverUrl
        self.token = token
    }

    func targets(for files: [SharedFile]) async throws -> ShareTargets {
        var components = URLComponents()
        components.queryItems = files.map { URLQueryItem(name: "mime_types[]", value: $0.mimeType) }

        // URLComponents leaves "+" alone, which the server reads as a space (image/svg+xml)
        let query = components.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B") ?? ""
        var request = request(path: "api/mobile/share-target/actions?\(query)")
        request.timeoutInterval = 15
        let data = try await send { try await self.session.data(for: request) }

        do {
            return try JSONDecoder().decode(Response<ShareTargets>.self, from: data).data
        } catch {
            throw ShareTargetError.unsupported
        }
    }

    func run(_ action: ShareAction, on files: [SharedFile], onProgress: @escaping (Double) -> Void) async throws {
        let boundary = UUID().uuidString
        let body = try multipartBody(action: action, files: files, boundary: boundary)
        defer { try? FileManager.default.removeItem(at: body) }

        var request = request(path: "api/mobile/share-target")
        request.httpMethod = "POST"
        // The server answers after it processed the files
        request.timeoutInterval = 180
        request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")

        self.onProgress = onProgress
        _ = try await send { try await self.session.upload(for: request, fromFile: body) }
    }

    func urlSession(
        _ session: URLSession, task: URLSessionTask,
        didSendBodyData bytesSent: Int64, totalBytesSent: Int64, totalBytesExpectedToSend: Int64
    ) {
        guard totalBytesExpectedToSend > 0 else { return }
        onProgress?(Double(totalBytesSent) / Double(totalBytesExpectedToSend))
    }

    /// A redirect means a login page or another host, neither may receive the files.
    func urlSession(
        _ session: URLSession, task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest
    ) async -> URLRequest? {
        nil
    }

    private func request(path: String) -> URLRequest {
        var request = URLRequest(url: URL(string: path, relativeTo: serverUrl) ?? serverUrl)
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Accept")

        return request
    }

    private func send(_ perform: () async throws -> (Data, URLResponse)) async throws -> Data {
        let data: Data
        let response: URLResponse

        do {
            (data, response) = try await perform()
        } catch let error as URLError where error.code != .cancelled {
            throw ShareTargetError.offline
        }

        switch (response as? HTTPURLResponse)?.statusCode ?? 0 {
        case 200..<300: return data
        case 401: throw ShareTargetError.signedOut
        case 404, 405: throw ShareTargetError.unsupported
        case 413: throw ShareTargetError.tooLarge
        case 422:
            let errors = (try? JSONDecoder().decode(Failure.self, from: data))?.errors
            throw ShareTargetError.refused(errors?.sorted { $0.key < $1.key }.first?.value.first)
        default: throw ShareTargetError.refused(nil)
        }
    }

    /// Written to disk piece by piece, an extension may not hold large files in memory.
    private func multipartBody(action: ShareAction, files: [SharedFile], boundary: String) throws -> URL {
        let target = FileManager.default.temporaryDirectory.appendingPathComponent("\(boundary).multipart")
        FileManager.default.createFile(atPath: target.path, contents: nil)
        let output = try FileHandle(forWritingTo: target)
        defer { try? output.close() }

        func write(_ text: String) throws {
            try output.write(contentsOf: Data(text.utf8))
        }

        try write("--\(boundary)\r\nContent-Disposition: form-data; name=\"action\"\r\n\r\n\(action.name)\r\n")

        for file in files {
            let name = file.name
                .replacingOccurrences(of: "[\\r\\n]", with: " ", options: .regularExpression)
                .replacingOccurrences(of: "\"", with: "%22")
            try write("--\(boundary)\r\nContent-Disposition: form-data; name=\"files[]\"; filename=\"\(name)\"\r\n")
            try write("Content-Type: \(file.mimeType)\r\n\r\n")

            let input = try FileHandle(forReadingFrom: file.url)
            defer { try? input.close() }

            while let chunk = try input.read(upToCount: 1 << 20), !chunk.isEmpty {
                try output.write(contentsOf: chunk)
            }

            try write("\r\n")
        }

        try write("--\(boundary)--\r\n")

        return target
    }
}
