import CryptoKit
import Foundation

public enum CryptoError: Error, LocalizedError {
    case invalidBase64
    case invalidKeyLength
    case invalidCiphertext
    case authenticationFailed

    public var errorDescription: String? {
        switch self {
        case .invalidBase64: return "Malformed base64 cryptographic input"
        case .invalidKeyLength: return "Unexpected key byte length"
        case .invalidCiphertext: return "Ciphertext payload too short or corrupted"
        case .authenticationFailed: return "AES-GCM authentication failed"
        }
    }
}

public struct EncryptedPayload: Equatable, Sendable {
    public let ciphertextAndTag: Data
    public let nonceBase64: String

    public var ciphertextBase64: String {
        ciphertextAndTag.base64EncodedString()
    }
}

public enum CryptoEngine {
    public static func generateX25519KeyPair() -> (privateKeyData: Data, publicKeyBase64: String) {
        let priv = Curve25519.KeyAgreement.PrivateKey()
        return (priv.rawRepresentation, priv.publicKey.rawRepresentation.base64EncodedString())
    }

    public static func generateRandomVaultKey() -> Data {
        var bytes = [UInt8](repeating: 0, count: 32)
        let status = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        if status == errSecSuccess {
            return Data(bytes)
        }
        return Data(SymmetricKey(size: .bits256).withUnsafeBytes { Array($0) })
    }

    public static func deriveWrapKey(
        privateKeyData: Data,
        peerPublicKeyBase64: String,
        pairingId: String
    ) throws -> SymmetricKey {
        guard let peerRaw = Data(base64Encoded: peerPublicKeyBase64), peerRaw.count == 32 else {
            throw CryptoError.invalidKeyLength
        }
        let priv = try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: privateKeyData)
        let peerPub = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: peerRaw)
        let sharedSecret = try priv.sharedSecretFromKeyAgreement(with: peerPub)
        let salt = Data(pairingId.utf8)
        let info = Data("universalsync-key-wrap-v1".utf8)
        return sharedSecret.hkdfDerivedSymmetricKey(
            using: SHA256.self,
            salt: salt,
            sharedInfo: info,
            outputByteCount: 32
        )
    }

    public static func wrapVaultKey(
        vaultKey: Data,
        myPrivateKeyData: Data,
        peerPublicKeyBase64: String,
        pairingId: String,
        senderDeviceId: String,
        targetDeviceId: String,
        keyVersion: Int
    ) throws -> (wrappedVaultKeyBase64: String, wrapNonceBase64: String) {
        let wrapKey = try deriveWrapKey(
            privateKeyData: myPrivateKeyData,
            peerPublicKeyBase64: peerPublicKeyBase64,
            pairingId: pairingId
        )
        let aad = Data("\(pairingId)|\(senderDeviceId)|\(targetDeviceId)|\(keyVersion)".utf8)
        let sealed = try encryptAesGcm(key: wrapKey, plaintext: vaultKey, aad: aad)
        return (sealed.ciphertextBase64, sealed.nonceBase64)
    }

    public static func unwrapVaultKey(
        wrappedVaultKeyBase64: String,
        wrapNonceBase64: String,
        myPrivateKeyData: Data,
        senderPublicKeyBase64: String,
        pairingId: String,
        senderDeviceId: String,
        targetDeviceId: String,
        keyVersion: Int
    ) throws -> Data {
        guard let cipherData = Data(base64Encoded: wrappedVaultKeyBase64) else {
            throw CryptoError.invalidBase64
        }
        let wrapKey = try deriveWrapKey(
            privateKeyData: myPrivateKeyData,
            peerPublicKeyBase64: senderPublicKeyBase64,
            pairingId: pairingId
        )
        let aad = Data("\(pairingId)|\(senderDeviceId)|\(targetDeviceId)|\(keyVersion)".utf8)
        return try decryptAesGcm(key: wrapKey, combinedCipherAndTag: cipherData, nonceBase64: wrapNonceBase64, aad: aad)
    }

    public static func deriveItemKey(vaultKey: Data, itemId: String) throws -> SymmetricKey {
        guard vaultKey.count == 32 else { throw CryptoError.invalidKeyLength }
        return HKDF<SHA256>.deriveKey(
            inputKeyMaterial: SymmetricKey(data: vaultKey),
            salt: Data(itemId.utf8),
            info: Data("universalsync-item-v1".utf8),
            outputByteCount: 32
        )
    }

    public static func computeDedupHash(vaultKey: Data, contentType: ClipboardContentType, plaintext: Data) throws -> String {
        guard vaultKey.count == 32 else { throw CryptoError.invalidKeyLength }
        let dedupKey = HKDF<SHA256>.deriveKey(
            inputKeyMaterial: SymmetricKey(data: vaultKey),
            salt: Data(),
            info: Data("universalsync-dedup-v1".utf8),
            outputByteCount: 32
        )
        var mac = HMAC<SHA256>(key: dedupKey)
        mac.update(data: Data("\(contentType.rawValue):".utf8))
        mac.update(data: plaintext)
        let code = mac.finalize()
        return code.map { String(format: "%02x", $0) }.joined()
    }

    public static func buildClipboardAad(
        itemId: String,
        userId: String,
        sourceDeviceId: String,
        contentType: ClipboardContentType,
        keyVersion: Int
    ) -> Data {
        Data("\(itemId)|\(userId)|\(sourceDeviceId)|\(contentType.rawValue)|\(keyVersion)".utf8)
    }

    public static func encryptClipboardData(
        vaultKey: Data,
        plaintext: Data,
        itemId: String,
        userId: String,
        sourceDeviceId: String,
        contentType: ClipboardContentType,
        keyVersion: Int
    ) throws -> EncryptedPayload {
        let itemKey = try deriveItemKey(vaultKey: vaultKey, itemId: itemId)
        let aad = buildClipboardAad(
            itemId: itemId,
            userId: userId,
            sourceDeviceId: sourceDeviceId,
            contentType: contentType,
            keyVersion: keyVersion
        )
        return try encryptAesGcm(key: itemKey, plaintext: plaintext, aad: aad)
    }

    public static func decryptClipboardData(
        vaultKey: Data,
        combinedCipherAndTag: Data,
        nonceBase64: String,
        itemId: String,
        userId: String,
        sourceDeviceId: String,
        contentType: ClipboardContentType,
        keyVersion: Int
    ) throws -> Data {
        let itemKey = try deriveItemKey(vaultKey: vaultKey, itemId: itemId)
        let aad = buildClipboardAad(
            itemId: itemId,
            userId: userId,
            sourceDeviceId: sourceDeviceId,
            contentType: contentType,
            keyVersion: keyVersion
        )
        return try decryptAesGcm(
            key: itemKey,
            combinedCipherAndTag: combinedCipherAndTag,
            nonceBase64: nonceBase64,
            aad: aad
        )
    }

    public static func sha256Hex(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    public static func encryptAesGcm(key: SymmetricKey, plaintext: Data, aad: Data) throws -> EncryptedPayload {
        let nonce = AES.GCM.Nonce()
        let sealed = try AES.GCM.seal(plaintext, using: key, nonce: nonce, authenticating: aad)
        var combined = Data()
        combined.append(sealed.ciphertext)
        combined.append(sealed.tag)
        return EncryptedPayload(
            ciphertextAndTag: combined,
            nonceBase64: Data(nonce).base64EncodedString()
        )
    }

    public static func decryptAesGcm(
        key: SymmetricKey,
        combinedCipherAndTag: Data,
        nonceBase64: String,
        aad: Data
    ) throws -> Data {
        guard let nonceData = Data(base64Encoded: nonceBase64), nonceData.count == 12 else {
            throw CryptoError.invalidBase64
        }
        guard combinedCipherAndTag.count >= 16 else {
            throw CryptoError.invalidCiphertext
        }
        let ctCount = combinedCipherAndTag.count - 16
        let ciphertext = combinedCipherAndTag.prefix(ctCount)
        let tag = combinedCipherAndTag.suffix(16)
        let nonce = try AES.GCM.Nonce(data: nonceData)
        let box = try AES.GCM.SealedBox(nonce: nonce, ciphertext: ciphertext, tag: tag)
        do {
            return try AES.GCM.open(box, using: key, authenticating: aad)
        } catch {
            throw CryptoError.authenticationFailed
        }
    }
}
