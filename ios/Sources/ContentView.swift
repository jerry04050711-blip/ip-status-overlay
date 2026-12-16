import SwiftUI

struct ContentView: View {
    @ObservedObject var engine: MonitorEngine
    @ObservedObject var settings: AppSettings
    @ObservedObject var pip: PiPManager
    @Environment(\.scenePhase) private var scenePhase
    @State private var revealHistory = false
    @State private var confirmsClear = false
    var body: some View {
        NavigationStack {
            Form {
                Section("監測與外部連線") {
                    Text("啟動後讀取本機網路。外查對方看得到出口 IP 與時間。運作中切換會立即生效，停止後本次選項仍保留。")
                    Toggle("查公網 IP（1.1.1.1、api.ipify.org）", isOn: $settings.queryIP)
                    Toggle("查國家與 ISP（ipinfo.io、ipwho.is）", isOn: $settings.queryGeo)
                        .disabled(!settings.queryIP)
                    Toggle("測 TCP 延遲（1.1.1.1、8.8.8.8）", isOn: $settings.probeLatency)
                    Toggle("IP 變動提醒與本機紀錄", isOn: $settings.ipChangeAlert)
                        .disabled(!settings.queryIP)
                    Text("拒絕通知仍會記錄完整位址等最近 50 筆，歷史排除系統備份。關閉畫中畫或隱藏欄位不停止監測。")
                    Button(engine.started ? "停止監測" : "開始監測") {
                        if engine.started { engine.stop() } else { engine.start() }
                    }
                }
                Section("浮窗預覽") {
                    PiPHostView(manager: pip)
                        .frame(height: 215)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                    Button(pip.isActive ? "關閉畫中畫浮窗" : "開啟畫中畫浮窗") { pip.toggle() }
                        .disabled(!pip.isSupported)
                    if !pip.isSupported {
                        Text("此裝置不支援畫中畫").foregroundStyle(.secondary)
                    } else {
                        Text(pip.isActive ? "畫中畫浮窗已開啟" : pip.isPossible ? "畫中畫已就緒" : "正在準備畫中畫預覽…")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    if let error = pip.errorMessage { Text(error).foregroundStyle(.red) }
                }
                Section("即時狀態") {
                    HStack {
                        Circle().fill(Color(uiColor: DisplayContent.color(state: engine.state, settings: settings)))
                            .frame(width: 10, height: 10)
                        Text(!engine.started ? "監測已停止" : engine.state.online ? "網路在線" : "網路離線")
                    }
                    ForEach(Array(DisplayContent.lines(state: engine.state, settings: settings).enumerated()), id: \.offset) { _, line in
                        Text(line).font(.system(.callout, design: .monospaced)).textSelection(.enabled)
                    }
                    Text("更新時間：\(engine.state.lastUpdated.formatted(date: .omitted, time: .standard))")
                        .font(.caption).foregroundStyle(.secondary)
                    if engine.started && settings.queryIP {
                        Text(engine.state.ipCheckedAt.map { "公網查詢完成 " + $0.formatted(date: .omitted, time: .standard) }
                            ?? "尚無有效公網資料，等待重查").font(.caption)
                    }
                    if let message = engine.message { Text(message).foregroundStyle(.red) }
                }
                Section("功能與浮窗設定") {
                    Picker("浮窗樣式", selection: $settings.overlayStyle) {
                        ForEach(OverlayStyle.allCases, id: \.self) { Text($0.title).tag($0) }
                    }.pickerStyle(.segmented)
                    Toggle("顯示公網 IP、國家與 ISP", isOn: $settings.showPublicIP)
                    Toggle("顯示連線類型、VPN 與內網 IP", isOn: $settings.showConnInfo)
                    Toggle("顯示延遲", isOn: $settings.showLatency)
                    if settings.ipChangeAlert && engine.notificationDenied {
                        Text("通知權限已被拒絕。請到 iPhone「設定」→「通知」→「IP 監測浮窗」開啟；變色與紀錄仍會運作。")
                            .font(.caption).foregroundStyle(.orange)
                    }
                    Picker("公網 IP 查詢間隔", selection: $settings.ipPollSeconds) {
                        ForEach([15, 30, 60, 120], id: \.self) { Text("\($0) 秒").tag($0) }
                    }
                    Picker("延遲探測間隔", selection: $settings.latencyPollSeconds) {
                        ForEach([3, 5, 10], id: \.self) { Text("\($0) 秒").tag($0) }
                    }
                    Picker("浮窗文字大小", selection: $settings.textSize) {
                        ForEach(WindowTextSize.allCases, id: \.self) { Text($0.title).tag($0) }
                    }
                }
                Section {
                    Button("重新讀取紀錄") { engine.reloadHistory() }
                    Toggle("顯示完整紀錄", isOn: $revealHistory)
                    if engine.history.isEmpty { Text("尚無 IP 變動紀錄").foregroundStyle(.secondary) }
                    ForEach(revealHistory ? Array(engine.history.reversed()) : []) { entry in
                        VStack(alignment: .leading, spacing: 5) {
                            Text(entry.time.formatted(date: .abbreviated, time: .standard)).font(.caption).foregroundStyle(.secondary)
                            Text("\(entry.oldIP) → \(entry.newIP)").font(.system(.callout, design: .monospaced)).textSelection(.enabled)
                            Text("\(entry.country ?? "國家未知")／\(entry.isp ?? "ISP 未知")")
                            Text("\(entry.connType.title) · VPN \(entry.vpnActive ? "開" : "關")").font(.caption)
                        }
                    }
                    Button("清空紀錄", role: .destructive) { confirmsClear = true }.disabled(engine.history.isEmpty)
                } header: { Text("IP 變動紀錄（最近 50 筆）") }
                Section("使用說明") {
                    Text("開啟浮窗後回主畫面或切到其他 App，浮窗會留在畫面上。可拖到四個角落、用雙指縮放，也可暫時滑到螢幕邊緣收起。")
                    Text("綠色表示在線、琥珀色表示最近 60 秒內 IP 變動、紅色表示離線。VPN 狀態由系統網路介面推測。")
                    Text("背景更新受 iOS 排程與畫中畫執行狀態影響；系統暫停 App 時，查詢與更新也會暫停。")
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            .navigationTitle("IP 監測浮窗")
            .confirmationDialog("確定清空所有 IP 變動紀錄？", isPresented: $confirmsClear, titleVisibility: .visible) {
                Button("清空紀錄", role: .destructive) { engine.clearHistory() }
                Button("取消", role: .cancel) {}
            }
        }
        .task { pip.bind(engine: engine, settings: settings) }
        .onChange(of: scenePhase) { _, phase in
            if phase != .active { revealHistory = false }
            if phase == .active { Task { await engine.refreshNotificationStatus() } }
        }
    }
}
