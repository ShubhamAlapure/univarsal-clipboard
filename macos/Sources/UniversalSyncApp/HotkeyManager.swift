import Carbon
import Foundation

public enum GlobalShortcutAction: UInt32 {
    case openHistory = 1      // Cmd + Shift + V
    case openDashboard = 2    // Cmd + Shift + S
    case togglePause = 3      // Cmd + Shift + P
}

public final class HotkeyManager {
    public static let shared = HotkeyManager()

    private var eventHandlerRef: EventHandlerRef?
    private var hotKeyRefs: [EventHotKeyRef] = []
    public var onAction: ((GlobalShortcutAction) -> Void)?

    private init() {}

    public func registerDefaults() {
        unregisterAll()

        var eventSpec = EventTypeSpec(
            eventClass: OSType(kEventClassKeyboard),
            eventKind: UInt32(kEventHotKeyPressed)
        )

        let callback: EventHandlerUPP = { _, eventRef, userData in
            guard let eventRef, let userData else { return OSStatus(eventNotHandledErr) }
            var hotKeyID = EventHotKeyID()
            let err = GetEventParameter(
                eventRef,
                EventParamName(kEventParamDirectObject),
                EventParamType(typeEventHotKeyID),
                nil,
                MemoryLayout<EventHotKeyID>.size,
                nil,
                &hotKeyID
            )
            if err == noErr, let action = GlobalShortcutAction(rawValue: hotKeyID.id) {
                let manager = Unmanaged<HotkeyManager>.fromOpaque(userData).takeUnretainedValue()
                DispatchQueue.main.async {
                    manager.onAction?(action)
                }
            }
            return noErr
        }

        let selfPtr = Unmanaged.passUnretained(self).toOpaque()
        InstallEventHandler(GetApplicationEventTarget(), callback, 1, &eventSpec, selfPtr, &eventHandlerRef)

        let modifiers = UInt32(cmdKey | shiftKey)
        register(keyCode: UInt32(kVK_ANSI_V), modifiers: modifiers, action: .openHistory)
        register(keyCode: UInt32(kVK_ANSI_S), modifiers: modifiers, action: .openDashboard)
        register(keyCode: UInt32(kVK_ANSI_P), modifiers: modifiers, action: .togglePause)
    }

    private func register(keyCode: UInt32, modifiers: UInt32, action: GlobalShortcutAction) {
        let hotKeyID = EventHotKeyID(signature: OSType(0x5553594E), id: action.rawValue) // 'USYN'
        var ref: EventHotKeyRef?
        let status = RegisterEventHotKey(keyCode, modifiers, hotKeyID, GetApplicationEventTarget(), 0, &ref)
        if status == noErr, let ref {
            hotKeyRefs.append(ref)
        }
    }

    public func unregisterAll() {
        for ref in hotKeyRefs {
            UnregisterEventHotKey(ref)
        }
        hotKeyRefs.removeAll()
        if let eventHandlerRef {
            RemoveEventHandler(eventHandlerRef)
            self.eventHandlerRef = nil
        }
    }
}
