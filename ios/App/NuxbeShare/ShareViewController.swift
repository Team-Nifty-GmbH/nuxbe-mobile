import SwiftUI
import UIKit

/// Share extension: shows the shared files and what the connected server can do
/// with them, and uploads them without leaving the current app. Where that is not
/// possible the files go to the main app (see AppDelegate.processShareInbox).
class ShareViewController: UIViewController {

    override func viewDidLoad() {
        super.viewDidLoad()

        let model = ShareModel(
            openApp: { [weak self] in await self?.openMainApp() ?? false },
            close: { [weak self] in self?.extensionContext?.completeRequest(returningItems: nil) }
        )

        let card = UIHostingController(rootView: ShareCard(model: model))
        addChild(card)
        card.view.frame = view.bounds
        card.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(card.view)
        card.didMove(toParent: self)

        let providers = (extensionContext?.inputItems as? [NSExtensionItem])?.flatMap { $0.attachments ?? [] } ?? []
        Task { await model.start(with: providers) }
    }

    /// `NSExtensionContext.open` only works for Today and iMessage extensions, in a share
    /// extension it reports false. The application object at the end of the responder chain
    /// does open the app, but Apple does not document it. So nothing may depend on it:
    /// callers handle false, and the app collects the files the next time it is opened.
    private func openMainApp() async -> Bool {
        guard let url = URL(string: "nuxbe://share-target") else { return false }

        var responder: UIResponder? = self
        while let current = responder {
            if let application = current as? UIApplication {
                return await application.open(url, options: [:])
            }
            responder = current.next
        }

        return false
    }
}
