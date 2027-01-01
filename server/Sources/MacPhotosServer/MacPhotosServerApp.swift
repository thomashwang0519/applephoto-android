import SwiftUI
import AppKit
import Photos
import ServiceManagement
import PhotosServerCore

@MainActor
final class ServerViewModel: ObservableObject {
    @Published var isRunning: Bool = false
    @Published var errorMessage: String?
    @Published var authStatus: PHAuthorizationStatus
    @Published var lanIP: String = "127.0.0.1"
    @Published var tailscaleIP: String?
    @Published var currentPin: String
    @Published var pairedDevices: [PairedDevice] = []
    @Published var activeClients: [ActiveClientInfo] = []
    @Published var lastLibraryChangeAt: Date?
    @Published var lastChangeReason: String?
    @Published var qrImage: NSImage?
    @Published var launchAtLogin: Bool = false

    let port: UInt16 = 8765
    let serverName: String
    var certFingerprint: String { authManager.tlsCertificateFingerprint }
    private let authManager: AuthManager
    private let photoService: PhotoLibraryService
    private let server: PhotosHTTPServer
    private var wakeObserver: NSObjectProtocol?

    init() {
        self.serverName = Host.current().localizedName ?? "Mac"
        self.authManager = AuthManager()
        self.photoService = PhotoLibraryService()
        self.authStatus = photoService.authorizationStatus
        self.currentPin = authManager.currentPin
        self.server = PhotosHTTPServer(
            port: port,
            serverName: serverName,
            authManager: authManager,
            photoService: photoService
        )
        self.launchAtLogin = (SMAppService.mainApp.status == .enabled)

        server.onStateChanged = { [weak self] running, err in
            Task { @MainActor in
                self?.isRunning = running
                self?.errorMessage = err
                self?.refreshNetworkAndAuth()
            }
        }
        server.onClientsChanged = { [weak self] clients in
            Task { @MainActor in
                self?.activeClients = clients
                self?.pairedDevices = self?.authManager.pairedDevices ?? []
            }
        }
        server.onPairingUpdated = { [weak self] in
            Task { @MainActor in
                self?.refreshNetworkAndAuth()
            }
        }
        server.onNetworkChanged = { [weak self] in
            Task { @MainActor in
                self?.refreshNetworkAndAuth()
            }
        }
        server.onLibraryActivity = { [weak self] _, reason, date in
            Task { @MainActor in
                self?.lastLibraryChangeAt = date
                self?.lastChangeReason = reason
            }
        }

        wakeObserver = NSWorkspace.shared.notificationCenter.addObserver(
            forName: NSWorkspace.didWakeNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                self?.server.ensureHealthy()
                self?.refreshNetworkAndAuth()
            }
        }

        refreshNetworkAndAuth()
        startServer()
        if authStatus == .notDetermined {
            requestPhotosPermission()
        }
    }

    deinit {
        if let wakeObserver {
            NSWorkspace.shared.notificationCenter.removeObserver(wakeObserver)
        }
    }

    func startServer() {
        do {
            try server.start()
            isRunning = true
            errorMessage = nil
        } catch {
            isRunning = false
            errorMessage = error.localizedDescription
        }
    }

    func toggleServer() {
        if isRunning {
            server.stop()
        } else {
            startServer()
        }
    }

    func requestPhotosPermission() {
        NSApp.activate(ignoringOtherApps: true)
        Task {
            let status = await photoService.requestAuthorization()
            self.authStatus = status
        }
    }

    func rotatePin() {
        currentPin = authManager.rotatePin()
        rebuildQR()
    }

    func revokeAll() {
        authManager.revokeAllDevices()
        refreshNetworkAndAuth()
    }

    func refreshNetworkAndAuth() {
        let addrs = NetworkDiscovery.detectAddresses()
        lanIP = addrs.lanIP
        tailscaleIP = addrs.tailscaleIP
        currentPin = authManager.currentPin
        pairedDevices = authManager.pairedDevices
        authStatus = photoService.authorizationStatus
        rebuildQR()
    }

    func toggleLaunchAtLogin(_ enabled: Bool) {
        do {
            if enabled {
                try SMAppService.mainApp.register()
            } else {
                try SMAppService.mainApp.unregister()
            }
            launchAtLogin = (SMAppService.mainApp.status == .enabled)
        } catch {
            errorMessage = "자동 실행 설정 실패: \(error.localizedDescription)"
            launchAtLogin = (SMAppService.mainApp.status == .enabled)
        }
    }

    private func rebuildQR() {
        let payload = QRPairingPayload(
            name: serverName,
            host: lanIP,
            tailscaleHost: tailscaleIP,
            port: port,
            pin: currentPin,
            certFingerprint: authManager.tlsCertificateFingerprint
        )
        if let cgImage = NetworkDiscovery.makePairingQRImage(payload: payload) {
            qrImage = NSImage(cgImage: cgImage, size: NSSize(width: 170, height: 170))
        }
    }
}

struct MenuBarPopoverView: View {
    @ObservedObject var vm: ServerViewModel

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Circle()
                    .fill(vm.isRunning ? Color.green : Color.red)
                    .frame(width: 9, height: 9)
                Text(vm.serverName)
                    .font(.headline)
                Spacer()
                Button(vm.isRunning ? "중지" : "시작") {
                    vm.toggleServer()
                }
                .controlSize(.small)
            }

            if let err = vm.errorMessage {
                Text(err)
                    .font(.caption)
                    .foregroundStyle(.red)
            }

            permissionBanner

            Divider()

            VStack(alignment: .center, spacing: 8) {
                Text("안드로이드 앱 페어링")
                    .font(.subheadline.weight(.semibold))

                if let qr = vm.qrImage {
                    Image(nsImage: qr)
                        .interpolation(.none)
                        .resizable()
                        .frame(width: 156, height: 156)
                        .padding(8)
                        .background(Color.white)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                }

                HStack(spacing: 8) {
                    Text("PIN: \(vm.currentPin)")
                        .font(.system(.title3, design: .monospaced).weight(.bold))
                    Button("새로고침") {
                        vm.refreshNetworkAndAuth()
                        vm.rotatePin()
                    }
                    .controlSize(.small)
                }
            }
            .frame(maxWidth: .infinity)

            VStack(alignment: .leading, spacing: 4) {
                LabeledContent("로컬 Wi-Fi") {
                    Text("\(vm.lanIP):\(vm.port)")
                        .font(.system(.caption, design: .monospaced))
                        .textSelection(.enabled)
                }
                if let ts = vm.tailscaleIP {
                    LabeledContent("Tailscale") {
                        Text("\(ts):\(vm.port)")
                            .font(.system(.caption, design: .monospaced))
                            .textSelection(.enabled)
                    }
                }
                LabeledContent("전송 보안") {
                    Text("HTTPS · 지문 \(String(vm.certFingerprint.prefix(12)))")
                        .font(.system(.caption2, design: .monospaced))
                        .foregroundStyle(.secondary)
                        .textSelection(.enabled)
                }
                LabeledContent("페어링된 기기") {
                    Text("\(vm.pairedDevices.count)대")
                        .font(.caption)
                }
                LabeledContent("실시간 접속") {
                    let liveCount = vm.activeClients.filter(\.isLiveStream).count
                    HStack(spacing: 4) {
                        Circle()
                            .fill(liveCount > 0 ? Color.green : Color.secondary.opacity(0.45))
                            .frame(width: 7, height: 7)
                        Text(liveCount > 0 ? "\(liveCount)대 실시간 연결됨" : "대기 중")
                            .font(.caption)
                            .foregroundStyle(liveCount > 0 ? .green : .secondary)
                    }
                }
                if let lastChange = vm.lastLibraryChangeAt {
                    LabeledContent("최근 변경 감지") {
                        Text(lastChange, style: .time)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
            }

            if !vm.activeClients.isEmpty {
                VStack(alignment: .leading, spacing: 4) {
                    ForEach(vm.activeClients) { client in
                        HStack(spacing: 6) {
                            Circle()
                                .fill(client.isLiveStream ? Color.green : Color.blue)
                                .frame(width: 6, height: 6)
                            Text(client.deviceName)
                                .font(.caption.weight(.medium))
                                .lineLimit(1)
                            Spacer()
                            Text(client.isLiveStream ? "실시간" : "최근 동기화")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
                .padding(8)
                .background(Color.primary.opacity(0.05))
                .clipShape(RoundedRectangle(cornerRadius: 8))
            }

            if !vm.pairedDevices.isEmpty {
                Button("연결된 모든 기기 해제", role: .destructive) {
                    vm.revokeAll()
                }
                .controlSize(.small)
            }

            Divider()

            Toggle(
                "로그인 시 자동 실행",
                isOn: Binding(
                    get: { vm.launchAtLogin },
                    set: { vm.toggleLaunchAtLogin($0) }
                )
            )
            .font(.caption)

            HStack {
                Spacer()
                Button("종료") {
                    NSApplication.shared.terminate(nil)
                }
                .controlSize(.small)
            }
        }
        .padding(16)
        .frame(width: 300)
        .onAppear {
            vm.refreshNetworkAndAuth()
        }
    }

    @ViewBuilder
    private var permissionBanner: some View {
        switch vm.authStatus {
        case .authorized, .limited:
            Label("맥 사진 보관함 연동됨", systemImage: "checkmark.seal.fill")
                .font(.caption)
                .foregroundStyle(.green)
        case .notDetermined:
            HStack {
                Text("사진 보관함 권한 필요")
                    .font(.caption)
                Spacer()
                Button("권한 허용") {
                    vm.requestPhotosPermission()
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.small)
            }
        default:
            Text("시스템 설정 > 개인정보 보호 및 보안 > 사진에서 권한을 허용해 주세요.")
                .font(.caption)
                .foregroundStyle(.orange)
        }
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.accessory)
    }
}

@main
struct MacPhotosServerApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) var appDelegate
    @StateObject private var vm = ServerViewModel()

    var body: some Scene {
        MenuBarExtra("Mac Photos Server", systemImage: "photo.on.rectangle.angled") {
            MenuBarPopoverView(vm: vm)
        }
        .menuBarExtraStyle(.window)
    }
}
