# IP 監測浮窗（iOS）

iOS 原生畫中畫（Picture-in-Picture, PiP）網路狀態監測工具；採用 SwiftUI、Network.framework 與 `AVPictureInPictureController`＋`AVSampleBufferDisplayLayer` 即時合成畫面幀，支援 iOS 17.0 以上之 iPhone 裝置。

## 環境需求

- **iOS**：17.0+（iPhone）
- **Xcode**：需支援 objectVersion 77 的專案格式（Swift 5 語言模式）
- **XcodeGen**（選用，修改 `project.yml` 後重產 `.xcodeproj` 時使用），版本未固定

預設 Bundle Identifier：

- App：`io.github.ipmonitor`
- 單元測試：`io.github.ipmonitor.tests`

> `project.yml` 中的 `DEVELOPMENT_TEAM` 預設留空；實際簽章前請在 Xcode 中選擇您自己的開發團隊，並依需求調整 Bundle ID 以避免與其他帳號衝突。

## 重新產生 Xcode 專案（選用）

本目錄已提供由乾淨 `project.yml` 產生的 `IPMonitor.xcodeproj` 與 `Generated/Info.plist`。若您修改了 `project.yml`（例如更換 Bundle ID 或填入自己的 `DEVELOPMENT_TEAM`），可於 `ios/` 目錄重新產生：

```sh
xcodegen generate
```

## 使用與資料保護

按「開始監測」才會讀本機狀態。公網、地理、TCP 和提醒預設關閉且只保留至程序結束。關閉 PiP 只收起浮窗，請按「停止監測」中止工作。隱藏欄位不會停查。收件方及備份例外見[總說明](../README.md)。

啟用提醒後即使拒絕通知仍會保存完整歷史。歷史預設隱藏、排除備份並採完整檔案保護。鎖定後可能讀寫失敗，請解鎖後按「重新讀取紀錄」。損壞時不接受新增或清空，請保留原檔供救援。

## 建置與實機安裝

以下安裝與發行流程未實測。專案預設禁止簽章。實機前先在自己的副本移除 `CODE_SIGNING_ALLOWED = NO` 與空白簽章身分覆寫，切換簽章方式，並同步調整 project.yml。PrivacyInfo.xcprivacy 僅列 App 自有 UserDefaults 使用理由草案，公開前須確認成品、第三方資料處理、PiP 背景用途與 IPv6-only 行為。

### 方式一｜免費 Apple 帳號接 Mac 直裝（Personal Team）

1. 使用 Xcode 開啟 `IPMonitor.xcodeproj`，於 **Xcode → Settings → Accounts** 登入您的 Apple 帳號。
2. 選取 `IPMonitor` target，切換至 **Signing & Capabilities**：
   - 勾選 **Automatically manage signing**。
   - 將 **Team** 設為您的 **Personal Team**。
   - 若提示 Bundle Identifier 已被佔用，將 `io.github.ipmonitor` 修改為您的專屬反向網域名稱（例如 `com.yourname.ipmonitor`）。
3. 以 USB 連接 iPhone，解鎖並信任 Mac；於 iPhone 的 **設定 → 隱私權與安全性 → 開發者模式** 啟用開發者模式（初次開啟需重開機）。
4. 在 Xcode 執行目的地選擇您的 iPhone，按下 **Run（⌘R）**。

### 方式二｜Apple Developer Program / TestFlight 內部測試

1. 在 Xcode 將 **Team** 切為付費開發團隊並保留自動簽章（或於 `project.yml` 設定您的 `DEVELOPMENT_TEAM` 與專屬 `PRODUCT_BUNDLE_IDENTIFIER` 後重跑 `xcodegen generate`）。
2. 於 App Store Connect 建立對應 Bundle ID 的 App 記錄；版號與 Build 由 `MARKETING_VERSION` 與 `CURRENT_PROJECT_VERSION` 管理，每次上傳前遞增 Build。
3. 執行目的地選擇 **Any iOS Device (arm64)**，執行 **Product → Archive**，透過 Organizer 上傳至 TestFlight 內部測試群組。

## 畫中畫（PiP）架構說明

因 iOS 不允許第三方 App 在其他 App 上層繪製任意系統視窗，本工具改採系統原生的畫中畫管線實作跨 App 懸浮顯示：

- **`PiPFrameRenderer`**：於 `CVPixelBuffer`（`32BGRA`）透過 `CGContext` 與 `UIGraphicsPushContext` 繪製深色背景、狀態燈號（綠：在線、琥珀：60 秒內 IP 變動、紅：離線）與單行「簡潔」或詳細「完整」狀態文字，再封裝為帶 `kCMSampleAttachmentKey_DisplayImmediately` 標記的 `CMSampleBuffer`。
- **`PiPManager`**：以 `AVSampleBufferDisplayLayer` 作為 `AVPictureInPictureController.ContentSource` 並實作 `AVPictureInPictureSampleBufferPlaybackDelegate`（回傳無限播放時間範圍以模擬即時視訊串流），搭配 `AVAudioSession`（`.playback` + `.mixWithOthers`）與 `UIBackgroundModes: [audio]` 啟用畫中畫；在狀態／設定變動時推送新幀，PiP 啟用時才每秒重繪。
- **`MonitorEngine` & `NetworkMonitor`**：以 `NWPathMonitor` 監聽網路路徑變化（1.5 秒 debounce），從 `CFNetworkCopySystemProxySettings` 推測 VPN 介面（`utun`/`tun`/`ipsec` 等），以 `getifaddrs` 取得 `en0`/`pdp_ip0` 內網 IPv4，並以 `NWConnection` 對 `1.1.1.1:443`／`8.8.8.8:443` 執行 TCP 連線延遲探測（連續 3 輪失敗判離線）。
- **`PublicIPClient` & `IPHistoryStore`**：選用與 Android 版一致的公網查詢順序（`1.1.1.1/cdn-cgi/trace` → `api.ipify.org`，中繼資料 `ipinfo.io/json` → `ipwho.is/`），並以原子寫入保存最近 50 筆 IP 變動紀錄於 `Application Support/IPMonitor/history.json`。

> **系統限制提醒**：iOS 模擬器不支援畫中畫或僅限預覽；實機背景更新亦會受 iOS 排程與畫中畫存活狀態影響。

## 單元測試

`Tests/IPMonitorTests.swift`（XCTest）涵蓋公網解析、ISP AS 編號剝離、國碼繁中轉換、IP 變動偵測、50 筆歷史紀錄持久化、3 輪失敗斷線與恢復、預設設定持久化及簡潔模式文字排版。

請使用全新隔離測試容器，測試會使用 App host 並保留合成檔案。以下方式未實測。於 Xcode 按 **⌘U** 或執行：

```sh
xcodebuild test -project IPMonitor.xcodeproj -scheme IPMonitor -destination 'platform=iOS Simulator,name=iPhone 16' CODE_SIGNING_ALLOWED=NO
```
