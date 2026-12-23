import Foundation
import ServiceManagement

public enum LaunchAtLoginManager {
    public static var isAvailable: Bool {
        Bundle.main.bundleURL.pathExtension == "app"
    }

    public static var isEnabled: Bool {
        guard isAvailable else { return false }
        return SMAppService.mainApp.status == .enabled
    }

    public static func setEnabled(_ enabled: Bool) -> String? {
        guard isAvailable else {
            return "Launch at login requires running UniversalSync.app from an application bundle."
        }
        do {
            if enabled {
                try SMAppService.mainApp.register()
            } else {
                try SMAppService.mainApp.unregister()
            }
            return nil
        } catch {
            return "Unable to update Launch at Login: \(error.localizedDescription)"
        }
    }
}
