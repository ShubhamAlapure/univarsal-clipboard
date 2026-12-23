import Foundation

public struct RealtimeIncomingMessage: Sendable {
    public let event: String
    public let userId: String?
    public let sourceDeviceId: String?
    public let payloadData: Data
}

public final class RealtimeClient: @unchecked Sendable {
    private let session: URLSession
    private var task: URLSessionWebSocketTask?
    private var reconnectTask: Task<Void, Never>?
    private var heartbeatTask: Task<Void, Never>?
    private var isStopped = true
    private var reconnectAttempt = 0

    private var baseURL: String = ""
    private var token: String = ""
    private var deviceId: String = ""

    public var onEvent: (@Sendable (RealtimeIncomingMessage) -> Void)?
    public var onStateChanged: (@Sendable (Bool) -> Void)?

    public init(session: URLSession = .shared) {
        self.session = session
    }

    public func connect(baseURL: String, token: String, deviceId: String) {
        self.baseURL = baseURL.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        self.token = token
        self.deviceId = deviceId
        self.isStopped = false
        self.reconnectAttempt = 0
        openSocket()
    }

    public func disconnect() {
        isStopped = true
        reconnectTask?.cancel()
        reconnectTask = nil
        heartbeatTask?.cancel()
        heartbeatTask = nil
        task?.cancel(with: .normalClosure, reason: nil)
        task = nil
        onStateChanged?(false)
    }

    public func sendSyncAck(eventId: String?, status: ConnectionStatus) {
        guard let task else { return }
        var obj: [String: Any] = [
            "type": "sync.ack",
            "connectionStatus": status.rawValue
        ]
        if let eventId {
            obj["lastReceivedEventId"] = eventId
        }
        guard let data = try? JSONSerialization.data(withJSONObject: obj),
              let text = String(data: data, encoding: .utf8) else { return }
        task.send(.string(text)) { _ in }
    }

    private func openSocket() {
        guard !isStopped else { return }
        let wsURLString = baseURL
            .replacingOccurrences(of: "https://", with: "wss://")
            .replacingOccurrences(of: "http://", with: "ws://") + "/ws"

        guard let url = URL(string: wsURLString) else { return }
        var req = URLRequest(url: url)
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req.setValue(deviceId, forHTTPHeaderField: "X-Device-Id")

        let wsTask = session.webSocketTask(with: req)
        self.task = wsTask
        wsTask.resume()
        onStateChanged?(true)
        listen(wsTask)
        startHeartbeat(wsTask)
    }

    private func listen(_ wsTask: URLSessionWebSocketTask) {
        wsTask.receive { [weak self] result in
            guard let self else { return }
            switch result {
            case .success(let message):
                self.reconnectAttempt = 0
                if case .string(let text) = message, let data = text.data(using: .utf8) {
                    self.handlePayload(data)
                } else if case .data(let data) = message {
                    self.handlePayload(data)
                }
                if !self.isStopped {
                    self.listen(wsTask)
                }
            case .failure:
                self.onStateChanged?(false)
                self.scheduleReconnect()
            }
        }
    }

    private func startHeartbeat(_ wsTask: URLSessionWebSocketTask) {
        heartbeatTask?.cancel()
        heartbeatTask = Task { [weak self] in
            while let self, !self.isStopped {
                try? await Task.sleep(nanoseconds: 25_000_000_000)
                if Task.isCancelled || self.isStopped { break }
                wsTask.send(.string(#"{"type":"ping"}"#)) { _ in }
            }
        }
    }

    private func scheduleReconnect() {
        guard !isStopped else { return }
        heartbeatTask?.cancel()
        reconnectTask?.cancel()
        reconnectAttempt = min(reconnectAttempt + 1, 6)
        let delaySeconds = pow(2.0, Double(reconnectAttempt))
        reconnectTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(delaySeconds * 1_000_000_000))
            guard let self, !self.isStopped, !Task.isCancelled else { return }
            self.openSocket()
        }
    }

    private func handlePayload(_ data: Data) {
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let event = json["event"] as? String else { return }
        let userId = json["userId"] as? String
        let sourceDeviceId = json["sourceDeviceId"] as? String
        onEvent?(RealtimeIncomingMessage(
            event: event,
            userId: userId,
            sourceDeviceId: sourceDeviceId,
            payloadData: data
        ))
    }
}
