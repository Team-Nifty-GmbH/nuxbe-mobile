import UIKit
import Capacitor

/// Apps built with the iOS 27 SDK must use the scene life cycle, otherwise they do not launch.
/// The window comes from Main.storyboard (UISceneStoryboardFile in Info.plist). Links go to
/// AppDelegate first (opened files, share extension hand-off), everything else to Capacitor.
class SceneDelegate: UIResponder, UIWindowSceneDelegate {

    var window: UIWindow?

    private var appDelegate: AppDelegate? {
        UIApplication.shared.delegate as? AppDelegate
    }

    func scene(_ scene: UIScene, willConnectTo session: UISceneSession, options connectionOptions: UIScene.ConnectionOptions) {
        guard connectionOptions.urlContexts.contains(where: { appDelegate?.isOwnURL($0.url) == true }) else {
            SceneDelegateProxy.shared.scene(scene, willConnectTo: session, options: connectionOptions)
            return
        }

        self.scene(scene, openURLContexts: connectionOptions.urlContexts)
        for userActivity in connectionOptions.userActivities {
            self.scene(scene, continue: userActivity)
        }
    }

    func scene(_ scene: UIScene, openURLContexts URLContexts: Set<UIOpenURLContext>) {
        let others = URLContexts.filter { appDelegate?.handleOwnURL($0.url) != true }

        if !others.isEmpty {
            SceneDelegateProxy.shared.scene(scene, openURLContexts: others)
        }
    }

    func scene(_ scene: UIScene, continue userActivity: NSUserActivity) {
        SceneDelegateProxy.shared.scene(scene, continue: userActivity)
    }

    func sceneDidBecomeActive(_ scene: UIScene) {
        // The share extension cannot always open the app - pick up pending
        // shared files whenever the app comes to the foreground.
        appDelegate?.processShareInbox()
    }
}
