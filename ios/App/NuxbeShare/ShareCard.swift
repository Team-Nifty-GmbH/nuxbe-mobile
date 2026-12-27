import QuickLookThumbnailing
import SwiftUI

struct ShareCard: View {

    @ObservedObject var model: ShareModel

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 28) {
                    if !model.files.isEmpty {
                        FileList(files: model.files)
                    }
                    if model.servers.count > 1, canChooseServer {
                        ServerPicker(servers: model.servers, selected: model.server) { server in
                            Task { await model.select(server) }
                        }
                    }
                    content
                }
                .padding(20)
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
            }
            .background(Color(.systemGroupedBackground))
            .navigationTitle(Text(verbatim: "nuxbe"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    if case .done = model.state {} else {
                        Button(closeTitle) { model.dismiss() }
                    }
                }
            }
            .safeAreaInset(edge: .bottom) { footer }
        }
        .tint(.brand)
    }

    private var canChooseServer: Bool {
        switch model.state {
        case .uploading, .done, .unreadable: return false
        default: return true
        }
    }

    private var closeTitle: LocalizedStringKey {
        switch model.state {
        case .needsApp, .failed, .rejected, .unreadable: return "Close"
        // The server has the files now, there is nothing left to cancel
        case .uploading(_, let progress) where progress >= 1: return "Close"
        default: return "Cancel"
        }
    }

    @ViewBuilder private var content: some View {
        switch model.state {
        case .loading:
            HStack(spacing: 12) {
                ProgressView()
                Text("Loading options…").foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 24)
        case .ready(let targets):
            ActionList(actions: targets.actions) { model.run($0) }
        case .uploading(let action, let progress):
            UploadProgress(title: action.label, progress: progress)
        case .done(let action):
            Message(icon: "checkmark.circle.fill", title: "Sent to nuxbe", text: action.label)
        case .failed(let message, let retry):
            Message(icon: "exclamationmark.triangle.fill", title: "That did not work", text: message)
            VStack(spacing: 12) {
                Button("Try again") {
                    if let retry {
                        model.run(retry)
                    } else {
                        Task { await model.loadActions() }
                    }
                }
                .buttonStyle(PrimaryButton())
                Button("Continue in nuxbe") { Task { await model.openInApp() } }
                    .frame(minHeight: 44)
            }
            .frame(maxWidth: .infinity)
        case .rejected(let message):
            Message(icon: "exclamationmark.triangle.fill", title: "That did not work", text: message)
        case .needsApp(let message):
            Message(icon: "arrow.up.forward.app.fill", title: "Continue in nuxbe", text: message)
            Button("Open nuxbe") { Task { await model.openInApp() } }
                .buttonStyle(PrimaryButton())
        case .unreadable:
            Message(
                icon: "doc.fill.badge.ellipsis",
                title: "Nothing to send",
                text: String(localized: "The shared content could not be read as a file.")
            )
        }
    }

    @ViewBuilder private var footer: some View {
        if let server = model.server?.serverUrl.host {
            Group {
                if case .ready(let targets) = model.state {
                    Text(verbatim: "\(targets.user) · \(server)")
                } else {
                    Text(verbatim: server)
                }
            }
            .font(.footnote)
            .foregroundStyle(.secondary)
            .lineLimit(1)
            .truncationMode(.middle)
            .padding(.horizontal, 20)
            .padding(.vertical, 10)
            .frame(maxWidth: .infinity)
        }
    }
}

private struct ServerPicker: View {

    let servers: [ShareCredentials]
    let selected: ShareCredentials?
    let onSelect: (ShareCredentials) -> Void

    var body: some View {
        Menu {
            ForEach(servers) { server in
                Button { onSelect(server) } label: {
                    // Several servers can carry the same name, the address tells them apart
                    Text(verbatim: server.name)
                    Text(verbatim: server.serverUrl.host ?? "")
                    if server.id == selected?.id {
                        Image(systemName: "checkmark")
                    }
                }
            }
        } label: {
            HStack(spacing: 14) {
                Image(systemName: "building.2").font(.title3).foregroundStyle(Color.brand).frame(width: 32)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Send to").font(.footnote).foregroundStyle(.secondary)
                    Text(verbatim: selected?.name ?? "").font(.body.weight(.semibold)).foregroundStyle(.primary)
                }
                Spacer(minLength: 0)
                Image(systemName: "chevron.up.chevron.down")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(.secondary)
            }
            .multilineTextAlignment(.leading)
            .padding(16)
            .frame(minHeight: 60)
            .contentShape(Rectangle())
            .cardBackground()
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
    }
}

private struct FileList: View {

    let files: [SharedFile]

    var body: some View {
        VStack(spacing: 0) {
            ForEach(files) { file in
                HStack(spacing: 14) {
                    Thumbnail(url: file.url)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(verbatim: file.name)
                            .font(.body.weight(.medium))
                            .lineLimit(2)
                            .truncationMode(.middle)
                        Text(Int64(file.size), format: .byteCount(style: .file))
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                }
                .padding(12)
                .accessibilityElement(children: .combine)

                if file.id != files.last?.id {
                    Divider().padding(.leading, 78)
                }
            }
        }
        .cardBackground()
    }
}

private struct Thumbnail: View {

    let url: URL

    @Environment(\.displayScale) private var scale
    @State private var image: UIImage?

    var body: some View {
        ZStack {
            if let image {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                Image(systemName: "doc.fill").font(.title2).foregroundStyle(.secondary)
            }
        }
        .frame(width: 52, height: 52)
        .background(Color(.tertiarySystemFill))
        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
        .accessibilityHidden(true)
        .task {
            let request = QLThumbnailGenerator.Request(
                fileAt: url, size: CGSize(width: 104, height: 104), scale: scale, representationTypes: .thumbnail
            )
            image = try? await QLThumbnailGenerator.shared.generateBestRepresentation(for: request).uiImage
        }
    }
}

private struct ActionList: View {

    let actions: [ShareAction]
    let onSelect: (ShareAction) -> Void

    var body: some View {
        if actions.contains(where: \.enabled) {
            VStack(alignment: .leading, spacing: 10) {
                Text("What should happen with it?")
                    .font(.headline)
                    .accessibilityAddTraits(.isHeader)
                ForEach(actions) { action in
                    Button { onSelect(action) } label: { row(action) }
                        .buttonStyle(.plain)
                        .disabled(!action.enabled)
                }
            }
        } else {
            Message(
                icon: "nosign",
                title: "No matching action",
                text: String(localized: "nuxbe has nothing you can do with this selection.")
            )
        }
    }

    private func row(_ action: ShareAction) -> some View {
        HStack(spacing: 14) {
            Image(systemName: symbol(for: action.icon))
                .font(.title3)
                .foregroundStyle(action.enabled ? Color.brand : .secondary)
                .frame(width: 32)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: action.label).font(.body.weight(.semibold))
                if !action.enabled {
                    Text("Not available for this selection").font(.footnote).foregroundStyle(.secondary)
                }
            }
            Spacer(minLength: 0)
            if action.enabled {
                Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
            }
        }
        .padding(16)
        .frame(minHeight: 60)
        .contentShape(Rectangle())
        .cardBackground()
    }

    /// The server names Heroicons. Unknown ones get a neutral symbol, new actions need no app update.
    private func symbol(for icon: String) -> String {
        switch icon {
        case "document-arrow-up": return "doc.badge.arrow.up"
        case "ticket": return "ticket"
        case "photo": return "photo"
        case "user", "users": return "person"
        case "folder": return "folder"
        case "chat-bubble-left-right": return "bubble.left.and.bubble.right"
        default: return "tray.and.arrow.down"
        }
    }
}

private struct UploadProgress: View {

    let title: String
    let progress: Double

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(verbatim: title).font(.headline)
            // Everything sent does not mean finished, the server still works on it
            if progress < 1 {
                ProgressView(value: progress)
                Text("Sending… \(Int(progress * 100)) %")
                    .font(.subheadline.monospacedDigit())
                    .foregroundStyle(.secondary)
            } else {
                HStack(spacing: 12) {
                    ProgressView()
                    Text("Being processed…").font(.subheadline).foregroundStyle(.secondary)
                }
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .cardBackground()
        .accessibilityElement(children: .combine)
    }
}

private struct Message: View {

    let icon: String
    let title: LocalizedStringKey
    let text: String

    var body: some View {
        VStack(spacing: 10) {
            Image(systemName: icon)
                .font(.system(size: 44))
                .foregroundStyle(Color.brand)
                .accessibilityHidden(true)
            Text(title).font(.title3.weight(.semibold))
            Text(verbatim: text).font(.body).foregroundStyle(.secondary)
        }
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
        .padding(.vertical, 12)
        .accessibilityElement(children: .combine)
    }
}

private struct PrimaryButton: ButtonStyle {

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.body.weight(.semibold))
            .foregroundStyle(.white)
            .frame(maxWidth: .infinity, minHeight: 50)
            .background(Color.brandFill, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .opacity(configuration.isPressed ? 0.8 : 1)
    }
}

private extension View {
    func cardBackground() -> some View {
        background(
            Color(.secondarySystemGroupedBackground),
            in: RoundedRectangle(cornerRadius: 14, style: .continuous)
        )
    }
}

private extension Color {
    /// Indigo of the app, lighter on dark so text and symbols stay readable.
    static let brand = Color(UIColor { traits in
        traits.userInterfaceStyle == .dark
            ? UIColor(red: 0.647, green: 0.706, blue: 0.988, alpha: 1)
            : UIColor(red: 0.310, green: 0.275, blue: 0.898, alpha: 1)
    })
    static let brandFill = Color(red: 0.310, green: 0.275, blue: 0.898)
}
