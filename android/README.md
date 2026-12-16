# IP 監測浮窗（Android）

Android 原生懸浮窗網路狀態監測工具；採用 Kotlin、XML View 與單一 `app` 模組實作（無 Jetpack Compose），最低支援 Android 8.0（API 26），目標 SDK 為 API 35。

## 工具鏈與環境需求

- **JDK**：17
- **Gradle**：8.14.9（已內含 Gradle Wrapper）
- **Android Gradle Plugin**：8.13.0
- **Kotlin**：2.2.20
- **Android SDK**：`compileSdk = 35`、`targetSdk = 35`、`minSdk = 26`

## 建置與單元測試

Wrapper 設定指定 Gradle **8.14.9**。官方 [發行校驗表](https://gradle.org/release-checksums/) 與 [bin ZIP 雜湊](https://services.gradle.org/distributions/gradle-8.14.9-bin.zip.sha256) 對應下列 SHA-256，下載的發行包已逐位元計算確認。

```text
a74b0d619ee5e00f660528209c00d653b176ff2bdd98f449573c5817c74cb8ff
```

沿用啟動腳本及 Wrapper JAR，保留 Apache-2.0 聲明與 JAR 內授權。JAR 雜湊 `621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8` 與官方 9.9.x 部分版本相同。它負責啟動發行包，不能據此推斷建置使用 9.9.x，也不同於 8.14.9 包內附的 Wrapper。發行 ZIP 的校驗不涵蓋已解壓快取或第三方依賴。

本版採用三則公告的 8.x 修補版本交集，涵蓋 [TLS 失敗後跨倉庫解析](https://github.com/gradle/gradle/security/advisories/GHSA-j5m7-59rp-24f5)、[版本目錄](https://github.com/gradle/gradle/security/advisories/GHSA-3cfg-jpcr-gfp3) 和 [預編譯 Kotlin DSL 外掛](https://github.com/gradle/gradle/security/advisories/GHSA-586q-8676-p43g)。專案使用多倉庫與本地版本目錄，未見外部目錄或預編譯外掛。未建立可信完整依賴校驗或鎖檔。

[AGP 8.13.0 發行公告](https://developer.android.com/build/releases/agp-8-13-0-release-notes) 列出的最低 Gradle 為 8.13，JDK 17 與 Build Tools 35.0.0 符合所列需求。這不保證本組合可完成全套建置。完整的 AGP、Kotlin、簽章與裝置行為仍須個別驗證。

僅在無金鑰、已備妥可信發行檔和依賴的隔離環境下，設定 `JAVA_HOME` 與 `ANDROID_HOME` 後才嘗試以下命令。離線選項無法阻止 Wrapper 首次下載；未實測此 Gradle 流程。

```sh
sh gradlew --offline --no-daemon testDebugUnitTest assembleRelease
```

Release 未設簽章，建置不檢查或載入 `signing/keystore.properties`。不要把金鑰放在此目錄。發行時另行管理簽章與識別碼，覆蓋更新前核對原簽章與版號。Debug 可能使用偵錯金鑰。

## 使用方式

浮窗樣式預設為「簡潔」，僅顯示單行 `連線類型 · IP · 延遲`；切換為「完整」後可點擊收合或展開詳細資訊。

1. 安裝並開啟 App，點選「允許顯示在其他應用程式上層」授予 `SYSTEM_ALERT_WINDOW` 權限。
2. Android 13（API 33）以上可點選「允許 IP 變動通知」授予 `POST_NOTIFICATIONS` 權限；拒絕不影響浮窗顯示，但不會彈出變動通知。
3. 點選「啟動浮窗」。完整模式下單擊切換收合／展開，拖曳可移動位置，長按可返回設定頁。
4. 可從主畫面或常駐前景通知點選「停止」，結束前景服務並移除浮窗。

預設只監看本機，公網、地理、TCP 和提醒需分別選用、公網 IP 輪詢 30 秒、延遲輪詢 5 秒、透明度 `0.85`、文字中、簡潔樣式。外查和提醒只存在目前程序。其餘偏好寫入 `SharedPreferences`（Manifest 已設 `allowBackup="false"`）。

完整收件方、停止與備份限制見[總說明](../README.md)。隱藏即時欄位不會停查。通知隱碼，拒絕通知仍會保留主動開啟的變動紀錄。雲端與裝置移轉排除規則尚未實機驗證。specialUse 用途與耗電須另行送審和測量。

## 架構與技術細節

- **前景服務與狀態共用**：`OverlayService`（`foregroundServiceType="specialUse"`）透過 `WindowManager` 掛載 `TYPE_APPLICATION_OVERLAY` 視窗並持有 `MonitorEngine`；`MainActivity` 與 `OverlayService` 透過進程內單例 `MonitorRuntime` 共用唯讀 `StateFlow`。關閉設定頁不中斷監測，服務採 `START_NOT_STICKY`、不開機自啟。
- **自選公網與地理資訊查詢**：
  - 第一階段：先取 `https://1.1.1.1/cdn-cgi/trace`，失敗則退回 `https://api.ipify.org`，可能回傳 IPv6。
  - 另開地理後第二階段（首次、IP 變動或缺少國碼／ISP 時）查詢 `https://ipinfo.io/json`，失敗或回傳 IP 不符時退回 `https://ipwho.is/`；查詢不帶 IP 參數，僅在回傳 IP 與第一階段一致時採用，並將 `ASxxxx` 前綴自 ISP 名稱去除。
  - 每個 HTTP 連線與讀取均設 5 秒逾時，且限制回應不超過 64 KiB。
- **延遲探測與斷線判定**：對 `1.1.1.1:443` 進行 TCP 連線測時（逾時 2 秒），失敗才嘗試 `8.8.8.8:443`。連續三輪皆失敗判為離線，成功一輪即恢復；若系統無預設網路則立即顯示離線。
- **網路切換防抖與序列化**：`NetworkMonitor` 透過 `ConnectivityManager.NetworkCallback` 偵測連線類型、VPN 狀態、內網 IPv4 與預設 `Network` 切換，經 1.5 秒 debounce 後透過 `Mutex` 序列化重查；查詢中途若網路版本變更會丟棄過期結果。
- **歷史紀錄**：存放於 `filesDir/ip-history.json`，保留最近 50 筆，以暫存檔 `fsync` 後 rename 寫入；若遇損壞 JSON 不會覆寫原檔，直到使用者手動確認清空。

## 單元測試

`app/src/test/java/io/github/ipmonitor/MonitorLogicTest.kt`（JUnit 4）涵蓋：

- IP 變動判定邏輯（首次取得與失敗不計變動）
- 連續 3 輪探測失敗判定離線與恢復／切網重置
- IPv4／IPv6 驗證、Cloudflare trace、ipify、ipinfo、ipwho 解析與錯誤防禦
- 備援端點順序、同 IP 中繼資料快取、IP 不一致捨棄機制
- 歷史紀錄 50 筆上限與損壞檔保護
- 簡潔模式與精簡模式文字排版規則
