import CoreImage
import Darwin
import Observation
import SwiftUI
import SystemConfiguration

struct WifiStatus: Decodable, Equatable, Sendable {
    var paired = false
    var unlinking = false
    var transfers = 0
    var invite = ""
    var confirm = ""
    var last = 0
    var port = 0
    var service = ""
    var busy = false
    var problem = ""
    var applied = 0
}

private struct WirelessAddress {
    let ip: String
    let mask: String

    // No SSID, location, default route or Internet connectivity required.
    static func current() -> Self? {
        guard let interfaces = SCNetworkInterfaceCopyAll() as? [SCNetworkInterface] else { return nil }
        let wifi = Set(interfaces.compactMap { interface -> String? in
            guard SCNetworkInterfaceGetInterfaceType(interface) as String? ==
                kSCNetworkInterfaceTypeIEEE80211 as String else { return nil }
            return SCNetworkInterfaceGetBSDName(interface) as String?
        })
        var first: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&first) == 0 else { return nil }
        defer { freeifaddrs(first) }
        var next = first
        while let here = next {
            let net = here.pointee
            next = net.ifa_next
            guard wifi.contains(String(cString: net.ifa_name)),
                net.ifa_flags & UInt32(IFF_UP | IFF_RUNNING) == UInt32(IFF_UP | IFF_RUNNING),
                let addr = net.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET),
                let mask = net.ifa_netmask, let ip = numeric(addr), let prefix = numeric(mask)
            else { continue }
            return Self(ip: ip, mask: prefix)
        }
        return nil
    }

    private static func numeric(_ address: UnsafePointer<sockaddr>) -> String? {
        var bytes = [CChar](repeating: 0, count: Int(NI_MAXHOST))
        guard getnameinfo(address, socklen_t(address.pointee.sa_len), &bytes, socklen_t(bytes.count),
            nil, 0, NI_NUMERICHOST) == 0 else { return nil }
        return String(decoding: bytes.prefix { $0 != 0 }.map { UInt8(bitPattern: $0) }, as: UTF8.self)
    }
}

@Observable @MainActor
final class WifiSync: NSObject, NetServiceDelegate {
    private(set) var state = WifiStatus()
    private(set) var working = false
    private(set) var finishing = false
    private(set) var success = false
    @ObservationIgnored private var animation: Task<Void, Never>?

    private func activity(_ next: WifiStatus) {
        guard next.paired && !next.unlinking && !next.busy && next.problem.isEmpty else {
            animation?.cancel()
            finishing = false
            success = false
            return
        }
        guard next.transfers != state.transfers else { return }
        animation?.cancel()
        success = false
        // Short transfers can begin and end between two polls.
        finishing = !state.busy
        animation = Task {
            if finishing { try? await Task.sleep(for: .milliseconds(650)) }
            guard !Task.isCancelled else { return }
            finishing = false
            success = true
            try? await Task.sleep(for: .seconds(1))
            if !Task.isCancelled { success = false }
        }
    }
    private(set) var issue = ""
    private(set) var discoveryIssue = false
    private(set) var connected = false
    @ObservationIgnored private var timer: Task<Void, Never>?
    @ObservationIgnored private var service: NetService?
    @ObservationIgnored private var received = 0
    @ObservationIgnored private var generation = 0
    @ObservationIgnored private var polled = false

    func resume(_ book: Notebook) {
        guard timer == nil, !book.closing else { return }
        polled = false
        timer = Task { [weak self, weak book] in
            while !Task.isCancelled {
                guard let self, let book else { break }
                if book.library != nil && (!polled || state.paired || state.port != 0) && !working {
                    await self.perform("status", book)
                }
                try? await Task.sleep(for: .milliseconds(state.confirm.isEmpty && state.invite.isEmpty ? 1800 : 550))
            }
        }
    }

    func stop(_ book: Notebook) async {
        generation += 1
        timer?.cancel()
        timer = nil
        stopAdvertising()
        working = false
        state.invite = ""
        state.confirm = ""
        state.port = 0
        state.busy = false
        activity(WifiStatus())
        try? await book.processor.apply("wifi", ["action": "stop"])
    }

    func run(_ action: String, _ book: Notebook) {
        Task { await perform(action, book) }
    }

    private func stopAdvertising() {
        service?.delegate = nil
        service?.stop()
        service = nil
        discoveryIssue = false
    }

    nonisolated func netService(_ sender: NetService, didNotPublish errorDict: [String: NSNumber]) {
        let token = ObjectIdentifier(sender)
        Task { @MainActor [weak self] in
            guard let self, let service, ObjectIdentifier(service) == token else { return }
            discoveryIssue = true
        }
    }

    private func advertise(_ next: WifiStatus) {
        if service?.port == next.port && service?.name == next.service { return }
        stopAdvertising()
        guard next.port > 0 && !next.service.isEmpty else { return }
        let announcement = NetService(domain: "local.", type: "_nab-sync._tcp.",
            name: next.service, port: Int32(next.port))
        service = announcement
        announcement.delegate = self
        announcement.publish(options: [.noAutoRename])
    }

    private func perform(_ action: String, _ book: Notebook) async {
        guard timer != nil, !book.closing else { return }
        if action != "status" { generation += 1; working = true; issue = "" }
        let epoch = generation
        defer { if epoch == generation { working = false } }
        #if NAB_TESTS
            let network: WirelessAddress? = WirelessAddress(ip: "127.0.0.1", mask: "255.0.0.0")
        #else
            let network = WirelessAddress.current()
        #endif
        if connected != (network != nil) { connected = network != nil }
        if action == "invite", network == nil {
            issue = "Подключи Mac к Wi-Fi."
            return
        }
        let allow: Bool
        switch book.dialog {
        case nil, .settings: allow = book.canEdit
        default: allow = false
        }
        let args: [String: Any] = [
            "action": action, "host": network?.ip ?? "", "mask": network?.mask ?? "",
            "available": allow, "pin": state.confirm,
        ]
        do {
            let next = try await book.processor.call("wifi", args, as: WifiStatus.self)
            guard epoch == generation, !Task.isCancelled else { return }
            polled = true
            if action == "status" && !state.invite.isEmpty && next.port == 0 && !next.paired {
                issue = "Срок действия QR-кода истёк."
            }
            if !next.problem.isEmpty || next.paired || state.paired, issue != next.problem { issue = next.problem }
            if state != next {
                activity(next)
                state = next
            }
            if action == "refresh" && discoveryIssue { stopAdvertising() }
            #if !NAB_TESTS
                advertise(next)
            #endif
            if received != next.applied && allow {
                try await book.reloadAfterExchange()
                received = next.applied
            }
        } catch {
            guard epoch == generation, !Task.isCancelled else { return }
            issue = error.localizedDescription
        }
    }
}

struct WifiButton: View {
    @Environment(Notebook.self) var book
    @ViewState private var details = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let link = book.wifi
        let state = link.state
        let warning = !link.issue.isEmpty || link.discoveryIssue
        let moving = state.busy || link.finishing
        let symbol = state.unlinking ? "hourglass" : warning ? "exclamationmark.triangle" :
            (state.paired && !link.connected ? "wifi.slash" : link.success ? "checkmark" :
             moving && reduceMotion ? "arrow.up.arrow.down" : "arrow.triangle.2.circlepath")
        Button { details.toggle() } label: {
            Image(systemName: symbol)
                .symbolEffect(.rotate, options: .repeating, isActive: moving && !reduceMotion)
                .frame(width: 26, height: 26).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .foregroundStyle(warning || state.unlinking ? Color.warn : Color.pine)
        .accessibilityLabel(tr("Синхронизация по Wi-Fi"))
        #if NAB_TESTS
            .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { NativeTests.wifiButton = $0 }
        #endif
        .accessibilityValue(state.unlinking ? tr("Ожидаем разрыва") : moving ? tr("Обмен") :
            warning ? tr("Ошибка") : state.paired ? tr("Телефон связан") : tr("Связать телефон"))
        .help(state.paired ? tr("Синхронизация по Wi-Fi") : tr("Связать телефон"))
        .popover(isPresented: $details) {
            WifiDetails().environment(book)
        }
        .onChange(of: details) { _, open in
            if !state.paired { link.run(open ? "invite" : "cancel", book) }
        }
        .onChange(of: state.paired) { wasPaired, paired in
            if wasPaired && !paired { details = false }
        }
        .onDisappear {
            if details && !state.paired { link.run("cancel", book) }
        }
    }
}

struct WifiDetails: View {
    @Environment(Notebook.self) var book
    @ViewState private var confirmForget = false
    @ViewState private var localOnly = false

    static func qr(_ invite: String) -> CGImage? {
        guard let generator = CIFilter(name: "CIQRCodeGenerator") else { return nil }
        generator.setValue(Data(invite.utf8), forKey: "inputMessage")
        generator.setValue("M", forKey: "inputCorrectionLevel")
        guard let raw = generator.outputImage else { return nil }
        let image = raw.transformed(by: CGAffineTransform(scaleX: 5, y: 5))
        return CIContext().createCGImage(image, from: image.extent)
    }

    var body: some View {
        let link = book.wifi
        let status = link.state
        VStack(alignment: .leading, spacing: 14) {
            if status.paired {
                if status.unlinking {
                    Label(tr("Обмен остановлен"), systemImage: "hourglass").font(.headline)
                    Text(tr("Ждём телефон для разрыва пары.")).foregroundStyle(Color.dimmed)
                    Button(tr("Забыть только здесь"), role: .destructive) {
                        localOnly = true
                        confirmForget = true
                    }
                } else {
                    Label(tr("Синхронизация"), systemImage: "wifi").font(.headline)
                    if status.last > 0 {
                        let date = Date(timeIntervalSince1970: Double(status.last) / 1000)
                        let style = Date.FormatStyle(date: .abbreviated, time: .shortened)
                            .locale(UIString.shared.locale)
                        Text(tr("Последний обмен · %@", date.formatted(style)))
                            .foregroundStyle(Color.dimmed)
                    } else {
                        Text(tr("Открой приложение на телефоне.")).foregroundStyle(Color.dimmed)
                    }
                    if !link.connected { Text(tr("Подключи Mac к Wi-Fi.")).foregroundStyle(Color.warn) }
                    HStack {
                        Button(tr("Обновить сейчас")) { link.run("refresh", book) }
                            .disabled(!link.connected || link.working || status.busy)
                        Spacer()
                        Button(tr("Разорвать пару"), role: .destructive) {
                            localOnly = false
                            confirmForget = true
                        }.disabled(link.working)
                    }
                }
            } else if !status.confirm.isEmpty {
                Text(tr("Сверь код с телефоном")).font(.headline)
                Text(status.confirm.prefix(4) + " " + status.confirm.suffix(4))
                    .font(.system(size: 28, weight: .medium, design: .monospaced))
                Text(tr("Общий архив и корзина")).foregroundStyle(Color.dimmed)
                HStack {
                    Button(tr("Отмена")) { link.run("cancel", book) }
                    Spacer()
                    Button(tr("Код совпадает")) { link.run("confirm", book) }
                        .buttonStyle(.borderedProminent).disabled(link.working)
                }
            } else if !status.invite.isEmpty, let image = Self.qr(status.invite) {
                Text(tr("Связать телефон")).font(.headline).frame(maxWidth: .infinity)
                Image(decorative: image, scale: 1).interpolation(.none).resizable().scaledToFit()
                    .frame(width: 245, height: 245).padding(20).background(.white, in: RoundedRectangle(cornerRadius: 10))
                    .frame(maxWidth: .infinity).accessibilityLabel(tr("Одноразовый QR-код"))
            } else if link.working {
                ProgressView().controlSize(.small)
            } else {
                Button(tr("Новый QR-код")) { link.run("invite", book) }
            }
            if !link.issue.isEmpty {
                Text(tr(link.issue)).foregroundStyle(Color.warn)
            } else if link.discoveryIssue {
                Text(tr("Автопоиск недоступен. Проверь доступ к локальной сети в настройках macOS."))
                    .foregroundStyle(Color.warn)
            }
        }
        .fixedSize(horizontal: false, vertical: true).padding(20).frame(width: 360)
        .alert(localOnly ? tr("Забыть только здесь?") : tr("Разорвать пару?"), isPresented: $confirmForget) {
            Button(tr("Отмена"), role: .cancel) {}
            Button(localOnly ? tr("Забыть") : tr("Разорвать"), role: .destructive) {
                link.run(localOnly ? "forget" : "unlink", book)
            }
        } message: {
            Text(localOnly ? tr("На телефоне пару нужно будет удалить вручную.") : tr("Оба архива сохранятся."))
        }
    }
}
