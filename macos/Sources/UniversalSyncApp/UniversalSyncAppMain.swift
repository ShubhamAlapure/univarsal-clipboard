import AppKit
import SwiftUI
import UniversalSyncCore

public enum AppNavTab: String, CaseIterable, Identifiable {
    case dashboard = "Dashboard"
    case history = "Clipboard History"
    case devices = "Paired Devices"
    case settings = "Settings"
    case privacy = "Privacy"
    case about = "About"

    public var id: String { rawValue }

    var icon: String {
        switch self {
        case .dashboard: return "square.grid.2x2"
        case .history: return "clock.arrow.circlepath"
        case .devices: return "laptopcomputer.and.iphone"
        case .settings: return "gearshape"
        case .privacy: return "hand.raised"
        case .about: return "info.circle"
        }
    }
}

@MainActor
final class AppNavigator: ObservableObject {
    @Published var selectedTab: AppNavTab = .dashboard
}

struct MainContentView: View {
    @ObservedObject var coordinator: SyncCoordinator
    @ObservedObject var navigator: AppNavigator
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        Group {
            if !coordinator.hasCompletedOnboarding {
                OnboardingView(coordinator: coordinator)
            } else if !coordinator.isAuthenticated {
                AuthView(coordinator: coordinator)
            } else {
                NavigationSplitView {
                    List(AppNavTab.allCases, selection: $navigator.selectedTab) { tab in
                        Label(tab.rawValue, systemImage: tab.icon)
                            .tag(tab)
                    }
                    .listStyle(.sidebar)
                    .navigationSplitViewColumnWidth(min: 190, ideal: 210, max: 240)
                } detail: {
                    switch navigator.selectedTab {
                    case .dashboard:
                        DashboardView(coordinator: coordinator) { navigator.selectedTab = $0 }
                    case .history:
                        ClipboardHistoryView(coordinator: coordinator)
                    case .devices:
                        DeviceManagementView(coordinator: coordinator)
                    case .settings:
                        SettingsView(coordinator: coordinator)
                    case .privacy:
                        PrivacyView(coordinator: coordinator)
                    case .about:
                        AboutView()
                    }
                }
            }
        }
        .preferredColorScheme(mappedScheme)
        .frame(minWidth: 880, minHeight: 580)
    }

    private var mappedScheme: ColorScheme? {
        switch coordinator.settings.theme {
        case .system: return nil
        case .light: return .light
        case .dark: return .dark
        }
    }
}

@main
@MainActor
final class UniversalSyncAppDelegate: NSObject, NSApplicationDelegate, NSWindowDelegate {
    private var coordinator: SyncCoordinator!
    private var navigator = AppNavigator()
    private var menuBarController: MenuBarController!
    private var mainWindow: NSWindow?

    static func main() {
        let app = NSApplication.shared
        let delegate = UniversalSyncAppDelegate()
        app.delegate = delegate
        app.run()
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.accessory)
        coordinator = SyncCoordinator()

        menuBarController = MenuBarController(coordinator: coordinator) { [weak self] tab in
            self?.openMainWindow(tab: tab)
        }

        HotkeyManager.shared.onAction = { [weak self] action in
            guard let self else { return }
            switch action {
            case .openHistory:
                self.openMainWindow(tab: .history)
            case .openDashboard:
                self.openMainWindow(tab: .dashboard)
            case .togglePause:
                Task { await self.coordinator.togglePauseResume() }
            }
        }
        if coordinator.configuration.globalShortcutsEnabled {
            HotkeyManager.shared.registerDefaults()
        }

        Task {
            await coordinator.bootstrap()
            if !coordinator.hasCompletedOnboarding || !coordinator.isAuthenticated {
                openMainWindow(tab: .dashboard)
            }
        }
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if !flag {
            openMainWindow(tab: .dashboard)
        }
        return true
    }

    func windowWillClose(_ notification: Notification) {
        NSApp.setActivationPolicy(.accessory)
    }

    private func openMainWindow(tab: AppNavTab) {
        navigator.selectedTab = tab
        if mainWindow == nil {
            let root = MainContentView(coordinator: coordinator, navigator: navigator)
            let hosting = NSHostingController(rootView: root)
            let window = NSWindow(contentViewController: hosting)
            window.title = "Universal Sync"
            window.setContentSize(NSSize(width: 960, height: 640))
            window.styleMask = [.titled, .closable, .miniaturizable, .resizable]
            window.isReleasedWhenClosed = false
            window.delegate = self
            window.center()
            mainWindow = window
        }
        NSApp.setActivationPolicy(.regular)
        mainWindow?.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }
}
