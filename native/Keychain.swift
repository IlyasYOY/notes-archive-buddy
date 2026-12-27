import Foundation
import Security

// Keep the local Mac client isolated from the installed menu bar app.
#if NAB_LOCAL
let service = "Notes Archive Buddy Local"
#else
let service = "Notes Archive Buddy"
#endif
#if KEYCHAIN_TEST
let account = "test-" + UUID().uuidString
#else
let pairing = CommandLine.arguments.count == 2 && CommandLine.arguments[1].hasPrefix("wifi-")
let account = pairing ? "Wi-Fi pairing" : "OpenAI API"
#endif
let item: [String: Any] = [
    kSecClass as String: kSecClassGenericPassword,
    kSecAttrService as String: service,
    kSecAttrAccount as String: account,
    kSecAttrSynchronizable as String: false,
]

func find(_ read: Bool) -> (OSStatus, Data?) {
    var query = item
    query[kSecMatchLimit as String] = kSecMatchLimitOne
    if read { query[kSecReturnData as String] = true }
    var result: CFTypeRef?
    let status = SecItemCopyMatching(query as CFDictionary, &result)
    return (status, result as? Data)
}

func save(_ data: Data) -> OSStatus {
    let changes = [kSecValueData as String: data]
    var fields = item
    fields[kSecAttrLabel as String] = service + " · " + account
    fields[kSecValueData as String] = data
    let status = SecItemAdd(fields as CFDictionary, nil)
    guard status == errSecDuplicateItem else { return status }
    return SecItemUpdate(item as CFDictionary, changes as CFDictionary)
}

#if KEYCHAIN_TEST
func smokeTest() -> Bool {
    guard find(false).0 == errSecItemNotFound else { return false }
    let first = Data(UUID().uuidString.utf8), next = Data(UUID().uuidString.utf8)
    guard save(first) == errSecSuccess else { return false }
    let passed = find(false).0 == errSecSuccess && find(false).1 == nil
        && find(true).1 == first && save(next) == errSecSuccess && find(true).1 == next
    return SecItemDelete(item as CFDictionary) == errSecSuccess && passed
        && find(false).0 == errSecItemNotFound
}
exit(smokeTest() ? 0 : 1)
#else
guard CommandLine.arguments.count == 2 else { exit(1) }
let operation = pairing ? String(CommandLine.arguments[1].dropFirst(5)) : CommandLine.arguments[1]
switch operation {
case "forget" where pairing:
    let status = SecItemDelete(item as CFDictionary)
    exit(status == errSecSuccess || status == errSecItemNotFound ? 0 : 1)
case "status", "read":
    let (status, value) = find(operation == "read")
    if status == errSecItemNotFound { exit(2) }
    guard status == errSecSuccess else { exit(1) }
    if operation == "read" {
        guard let value = value else { exit(1) }
        FileHandle.standardOutput.write(value)
    }
case "save":
    let data = FileHandle.standardInput.readDataToEndOfFile()
    guard !data.isEmpty, data.count <= (pairing ? 16384 : 1024), save(data) == errSecSuccess else { exit(1) }
default: exit(1)
}
#endif
