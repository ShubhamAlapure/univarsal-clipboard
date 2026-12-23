import Foundation

public enum AuthClientError: Error, LocalizedError {
    case notConfigured
    case serverError(String)
    case invalidResponse

    public var errorDescription: String? {
        switch self {
        case .notConfigured:
            return "Supabase URL and publishable key must be configured in Settings."
        case .serverError(let msg):
            return msg
        case .invalidResponse:
            return "Unexpected authentication server response."
        }
    }
}

public final class SupabaseAuthClient: @unchecked Sendable {
    private let session: URLSession
    public var supabaseURL: String
    public var publishableKey: String

    public init(
        supabaseURL: String = "",
        publishableKey: String = "",
        session: URLSession = .shared
    ) {
        self.supabaseURL = supabaseURL.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        self.publishableKey = publishableKey.trimmingCharacters(in: .whitespacesAndNewlines)
        self.session = session
    }

    public var isConfigured: Bool {
        !supabaseURL.isEmpty && !publishableKey.isEmpty
    }

    public func signUp(email: String, password: String, displayName: String) async throws -> AuthSession? {
        let body: [String: Any] = [
            "email": email,
            "password": password,
            "data": ["display_name": displayName]
        ]
        let data = try await postAuth(path: "/auth/v1/signup", body: body)
        return try parseSessionOrNil(data)
    }

    public func signIn(email: String, password: String) async throws -> AuthSession {
        let body: [String: Any] = [
            "email": email,
            "password": password
        ]
        let data = try await postAuth(path: "/auth/v1/token?grant_type=password", body: body)
        guard let parsed = try parseSessionOrNil(data) else {
            throw AuthClientError.invalidResponse
        }
        return parsed
    }

    public func refresh(refreshToken: String) async throws -> AuthSession {
        let body: [String: Any] = ["refresh_token": refreshToken]
        let data = try await postAuth(path: "/auth/v1/token?grant_type=refresh_token", body: body)
        guard let parsed = try parseSessionOrNil(data) else {
            throw AuthClientError.invalidResponse
        }
        return parsed
    }

    public func resetPassword(email: String) async throws {
        _ = try await postAuth(path: "/auth/v1/recover", body: ["email": email])
    }

    public func signOut(accessToken: String) async {
        guard isConfigured, let url = URL(string: "\(supabaseURL)/auth/v1/logout") else { return }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue(publishableKey, forHTTPHeaderField: "apikey")
        req.setValue("Bearer \(accessToken)", forHTTPHeaderField: "Authorization")
        _ = try? await session.data(for: req)
    }

    private func postAuth(path: String, body: [String: Any]) async throws -> Data {
        guard isConfigured, let url = URL(string: "\(supabaseURL)\(path)") else {
            throw AuthClientError.notConfigured
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue(publishableKey, forHTTPHeaderField: "apikey")
        req.httpBody = try JSONSerialization.data(withJSONObject: body)

        let (data, response) = try await session.data(for: req)
        guard let http = response as? HTTPURLResponse else {
            throw AuthClientError.invalidResponse
        }
        if !(200...299).contains(http.statusCode) {
            if let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                let msg = (json["msg"] as? String)
                    ?? (json["error_description"] as? String)
                    ?? (json["message"] as? String)
                    ?? "Authentication failed (\(http.statusCode))"
                throw AuthClientError.serverError(msg)
            }
            throw AuthClientError.serverError("Authentication failed (\(http.statusCode))")
        }
        return data
    }

    private func parseSessionOrNil(_ data: Data) throws -> AuthSession? {
        guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw AuthClientError.invalidResponse
        }
        guard let accessToken = json["access_token"] as? String,
              let refreshToken = json["refresh_token"] as? String,
              let user = json["user"] as? [String: Any],
              let userId = user["id"] as? String else {
            return nil
        }
        let email = (user["email"] as? String) ?? ""
        let expiresIn = (json["expires_in"] as? Double) ?? 3600
        return AuthSession(
            accessToken: accessToken,
            refreshToken: refreshToken,
            userId: userId,
            email: email,
            expiresAt: Date().addingTimeInterval(expiresIn)
        )
    }
}
