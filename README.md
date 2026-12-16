# IP 監測浮窗（IP Monitor Overlay）

**語言 / Language**：繁體中文 | [English](README.en.md)

輕量、無自建後端的雙平台行動端網路狀態浮窗工具，提供 **Android 原生懸浮窗** 與 **iOS 畫中畫（Picture-in-Picture, PiP）** 實作。預設不主動連線任何外部服務，使用者可依需求於當次執行期內自願開啟公網 IP、國家／ISP、TCP 連線延遲探測與本機 IP 變動紀錄／隱碼通知，並在切換至其他 App 時持續監看網路狀態。

## 用途與功能界線

- **雙樣式浮窗顯示**：
  - **簡潔模式（預設）**：單行顯示 `連線類型 · 公網 IP · 延遲`（合成範例：`Wi-Fi · 198.51.100.42 · 12 ms`）。
  - **完整模式**：顯示公網 IP、國家／ISP、連線類型與 VPN 狀態、內網 IP、TCP 延遲與上次 IP 變動時間。
- **三色狀態燈號**：
  - **綠色**：網路在線
  - **琥珀色**：最近 60 秒內公網 IP 發生變動
  - **紅色**：網路離線（系統無預設網路，或開啟延遲探測時連續 3 輪 TCP 探測失敗）
- **本機網路資訊**：啟動監測後，僅透過作業系統 API 讀取本機連線類型（Wi-Fi／行動網路／有線／無網路）、VPN 狀態（Android 依 `TRANSPORT_VPN`、iOS 由系統代理與介面名稱推測）與內網 IPv4。
- **不涵蓋範圍（界線）**：
  - 不提供 VPN、代理伺服器、流量加密或匿名隱身功能，不具匿名保證。
  - 無雲端帳號、無自建後端、無廣告或分析遙測 SDK。
  - 未上架 Google Play 或 App Store，不提供預簽章的正式發行安裝檔；雙端背景顯示受系統限制，商店審核與背景持續時間均未確認。

## 相容環境

| 平台 | 工具鏈與最低需求 | 專案位置與識別碼 |
| --- | --- | --- |
| **Android** | Android 8.0+（`minSdk = 26`、`compileSdk = 35`、`targetSdk = 35`）、JDK 17、Gradle 8.14.9（bin ZIP 具 SHA-256 與 CRC 核對，保留既有 Wrapper JAR）、AGP 8.13.0、Kotlin 2.2.20 | `android/`（`io.github.ipmonitor`，版本 `0.2.0`） |
| **iOS** | iOS 17.0+（iPhone）、支援專案 `objectVersion 77` 及 iOS 17 SDK 或更新版本的 Xcode（Swift 5，未測特定最低 Xcode 版本）、選用 XcodeGen（修改 `project.yml` 時） | `ios/`（`io.github.ipmonitor`，版本 `0.2.0`） |

> 介面文字目前為繁體中文。iOS 模擬器不支援完整的跨 App 畫中畫運作，實機背景更新亦受 iOS 系統排程與畫中畫存活狀態影響。

## 專案結構

```text
ip-status-overlay/
├── README.md                                  # 專案總覽與雙平台說明
├── LICENSE                                    # MIT 授權條款
├── .gitignore                                 # 排除建置產物與簽章金鑰
├── android/                                   # Android 原生專案（Gradle 8.14.9 / AGP 8.13.0 / Kotlin 2.2.20）
│   ├── README.md                              # Android 細部說明
│   ├── build.gradle.kts / settings.gradle.kts / gradle.properties
│   ├── gradlew / gradlew.bat / gradle/        # Gradle 8.14.9 Wrapper 與版本目錄（保留既有 Wrapper JAR）
│   ├── signing/keystore.properties.example    # 簽章設定參考範本（預設不自動讀取）
│   └── app/src/
│       ├── main/                              # AndroidManifest、Kotlin 原始碼與資源
│       └── test/java/io/github/ipmonitor/     # JUnit 4 離線單元測試
└── ios/                                       # iOS 原生專案（SwiftUI + PiP）
    ├── README.md                              # iOS 細部說明
    ├── project.yml                            # XcodeGen 專案設定（預設關閉簽章）
    ├── IPMonitor.xcodeproj/                   # Xcode 專案檔
    ├── Generated/Info.plist                   # Info.plist
    ├── PrivacyInfo.xcprivacy                  # Apple 隱私清單（UserDefaults CA92.1）
    ├── Sources/                               # Swift 原始碼
    └── Tests/IPMonitorTests.swift             # XCTest 離線單元測試
```

## 雙平台權限與浮窗機制

| 項目 | Android（`android/`） | iOS（`ios/`） |
| --- | --- | --- |
| **浮窗機制** | 前景服務 `OverlayService`（`foregroundServiceType="specialUse"`）透過 `WindowManager` 掛載 `TYPE_APPLICATION_OVERLAY` 懸浮 View；完整模式點一下可收合／展開，拖曳移動，長按開啟設定頁 | `PiPManager` 透過 `AVPictureInPictureController`＋`AVSampleBufferDisplayLayer` 搭配 `PiPFrameRenderer` 即時合成視訊幀送入系統畫中畫；支援四角落拖曳、雙指縮放與邊緣暫時收起 |
| **必要權限／能力** | `SYSTEM_ALERT_WINDOW`（顯示在其他應用程式上層）、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE`、`INTERNET`、`ACCESS_NETWORK_STATE` | `UIBackgroundModes: [audio]` 搭配 `AVAudioSession(.playback, .mixWithOthers)`（供畫中畫背景維持，不輸出聲音） |
| **選用權限** | `POST_NOTIFICATIONS`（Android 13 / API 33+，供 IP 變動通知；拒絕不影響浮窗與本機紀錄） | `UNUserNotificationCenter` 本機通知（拒絕不影響畫中畫與本機紀錄） |
| **服務生命週期** | `START_NOT_STICKY`，不開機自啟；撤回懸浮窗權限時服務自動停止 | 須由使用者在 App 內點擊「開始監測」與「開啟畫中畫浮窗」；系統暫停 App 時查詢會一併暫停 |

## 外連開關、資料流與停止方式

### 1. 預設零外連與自願開啟（Opt-in）

雙平台皆採**預設零外連**設計，啟動 App 或啟動浮窗後不會主動查詢任何外部站點：

- 以下四項開關**預設皆為關閉**，且授權狀態**僅保留於當次執行記憶體**（不寫入 `SharedPreferences` 或 `UserDefaults`，重啟或升級後不會將舊版顯示偏好自動視為外查授權）：
  1. **查公網 IP**（`1.1.1.1`、`api.ipify.org`）
  2. **查國家與 ISP**（`ipinfo.io`、`ipwho.is`）——須先開啟「查公網 IP」才可啟用
  3. **測 TCP 延遲**（`1.1.1.1:443`、`8.8.8.8:443`）
  4. **IP 變動提醒與本機紀錄**——須先開啟「查公網 IP」才可啟用
- 關閉「查公網 IP」會自動連帶關閉「查國家與 ISP」與「IP 變動提醒與本機紀錄」。

### 2. 顯示開關與監測／停止方式

- **隱藏欄位不代表停止外查**：切換「顯示公網 IP、國家與 ISP」、「顯示連線類型、VPN 與內網 IP」、「顯示延遲」，或關閉 iOS 畫中畫浮窗，**僅影響畫面呈現，不會停止背景監測或外部查詢**。
- **即時停止個別外查**：運作中關閉任一外查開關會立即生效，透過內部代次（generation）取消並丟棄受影響的工作與舊結果，關閉後不再更新畫面或觸發新提醒（惟已送出的連線、已開始提交的紀錄與已送達通知無法收回）。
- **完整停止監測**：
  - **Android**：於主畫面點選「停止浮窗」，或由常駐前景通知點選「停止」，即停止 `OverlayService` 前景服務並移除懸浮窗（若於系統設定撤回懸浮窗權限亦會自動停止）。
  - **iOS**：於主畫面點選「停止監測」，即停止所有監測任務與網路監聽並清除即時狀態。
  - 注意：僅按停止而未結束 App 進程時，本次執行已勾選的外查開關仍暫留於記憶體，再次按啟動會沿用當次選項；徹底結束進程後所有外查開關會重設為關閉。

### 3. 查詢服務與對方可見資料

僅於使用者手動開啟對應外查開關時，App 才會直接向以下公開服務連線：

| 用途 | 主要端點 | 備援端點 | 對方服務可見資料與安全處理 |
| --- | --- | --- | --- |
| 公網 IP 查詢 | `https://1.1.1.1/cdn-cgi/trace` | `https://api.ipify.org` | 對方可見裝置出口公網 IP、請求時間與標準 HTTPS 連線資訊（代理、DNS 或網路業者亦可能觀察目的地）；可解析 IPv4 與 IPv6（IPv6 臨時位址輪替可能產生變動提醒）；關閉快取與 HTTP 重新導向（Android 未明確禁用 Cookie；iOS 將 `httpCookieStorage` 設為 `nil`），逾時 5 秒、回應上限 64 KiB，拒絕 NUL 與控制字元；未開啟地理查詢時會捨棄公網回應附帶的國碼 |
| 國家與 ISP 查詢 | `https://ipinfo.io/json` | `https://ipwho.is/` | 同上；查詢不附帶 IP 參數，僅在回傳 IP 與第一階段公網 IP 一致時才採用並去除 `ASxxxx` 前綴 |
| TCP 延遲探測 | `1.1.1.1:443` | `8.8.8.8:443` | 對方可見裝置出口公網 IP 與 TCP 連線時間（僅進行 TCP 連線測時，逾時 2 秒；連 3 輪失敗判離線，成功 1 輪恢復） |

> **隱私界線**：本 App 不將歷史、內網 IP 或 VPN 狀態當作請求參數，亦不附帶帳號或自訂追蹤識別碼，但未查證且無法控制上述第三方服務的伺服器日誌、配額、條款或資料保留政策。頻繁查詢與浮窗更新亦會耗電與消耗流量。請勿將本工具視為匿名化或防追蹤工具。

## 通知、本機歷史與備份保護

- **通知預設隱碼**：開啟「IP 變動提醒與本機紀錄」後，系統通知僅顯示「公網 IP 已變動／位址已隱藏」（iOS 為「位址已隱藏，請在 App 內查看。」），不在通知橫幅或鎖定畫面直接暴露實際 IP。
- **本機 50 筆歷史紀錄**：只要開啟「IP 變動提醒與本機紀錄」（即使使用者拒絕系統通知權限），偵測到 IP 變動時仍會於 App 沙盒內保存最近 50 筆完整變動紀錄（時間、舊 IP、新 IP、國家、ISP、連線類型、VPN 狀態）。兩端均以純 JSON 儲存，未另加應用層加密。App 內預設收合紀錄，須手動切換「顯示完整紀錄」才展開（iOS 切離前景時自動收回；分享螢幕前請先隱藏敏感欄位並收起歷史）。停用提醒不會刪除既有歷史，清空只處理目前歷史檔（不撤回通知、截圖、既有備份或第三方紀錄），歷史寫入失敗時仍可能收到隱碼通知。
- **寫入安全與壞檔保護**：
  - **Android**：存於應用程式私有目錄 `filesDir/ip-history.json`，寫入時採暫存檔 `fsync` 後原子 rename；若讀取失敗或 JSON 損壞，拒絕新增並保留原檔不覆蓋，直到使用者主動確認「清空紀錄」。
  - **iOS**：存於 `Application Support/IPMonitor/history.json`，寫入採 `[.atomic, .completeFileProtection]`；裝置鎖定期間可能無法存取。**初讀失敗時會保留原檔並鎖定寫入與清空**，請先解鎖裝置後按「重新讀取紀錄」解鎖；若檔案持續損壞請保留原檔並先進行資料救援。
- **系統備份排除**：
  - **Android**：`AndroidManifest.xml` 設定 `android:allowBackup="false"`、`android:usesCleartextTraffic="false"`，並透過 `backup_rules.xml` 與 `data_extraction_rules.xml` 排除所有雲端備份與裝置轉移網域（各裝置廠商實作可能不同）。
  - **iOS**：對歷史目錄與檔案設定 `isExcludedFromBackup = true`（排除 iCloud／本機備份）與 `FileProtectionType.complete`（裝置鎖定時加密保護）；一般顯示設定（`UserDefaults`）仍可能由系統備份。
  - **實機待驗證提醒**：兩平台的備份排除、鎖定保護與背景停止行為均尚未經實機完整驗證。

## 安裝、建置與離線測試

### Android 離線單元測試與無簽章建置

詳細說明另見 [android/README.md](android/README.md)。先準備 JDK 17 與 Android SDK 35（設定 `JAVA_HOME` 與 `ANDROID_HOME`）。

- **Wrapper 與發行檔說明**：`android/gradle/wrapper/gradle-wrapper.properties` 指定 Gradle **8.14.9**，官方 bin ZIP 的 SHA-256（`a74b0d619ee5e00f660528209c00d653b176ff2bdd98f449573c5817c74cb8ff`）與 CRC 均已核對；啟動腳本與既有 Wrapper JAR 維持原樣並保留 Apache-2.0 授權。請注意，發行 ZIP 校驗不涵蓋已解壓快取或第三方依賴，且專案未建立完整依賴校驗或鎖檔。
- **建置限制與未實測聲明**：**本次未完成 Gradle 建置與此命令實測**，完整的 AGP 8.13.0、Kotlin 2.2.20、簽章與實機行為仍須個別驗證。僅建議在無金鑰、已備妥可信發行檔與依賴快取的隔離環境下嘗試以下指令；若本地快取缺少發行檔，`--offline` 無法阻止 Wrapper 觸發首次下載：

```sh
cd android
sh gradlew --offline --no-daemon testDebugUnitTest assembleRelease
```

- **設計預期（未經本次 Gradle 建置實測）**：
  - `testDebugUnitTest` 對應 `MonitorLogicTest.kt`（離線 JUnit 4 測試，不連線真實外站），涵蓋 IP 變動判定、3 輪失敗斷線與恢復、IPv4／IPv6 驗證與回應清洗、備援順序、50 筆歷史上限與壞檔保護、簡潔／完整排版。
  - `assembleRelease` 產出未簽章的 Release APK（`app/build.gradle.kts` 預設 `signingConfig = null`，建置不檢查亦不載入 `signing/keystore.properties`；正式簽章須由發行者於專案外以自有金鑰庫處理，切勿將任何金鑰放進專案目錄或提交至版本庫）。

### iOS 離線單元測試與建置

詳細說明另見 [ios/README.md](ios/README.md)。於 macOS 搭配支援專案 `objectVersion 77` 及 iOS 17 SDK 或更新版本的 Xcode 執行離線模擬器測試（不需簽章）：

```sh
cd ios
xcodebuild test -project IPMonitor.xcodeproj -scheme IPMonitor \
  -destination 'platform=iOS Simulator,name=iPhone 16' CODE_SIGNING_ALLOWED=NO
```

- **預期結果**：執行 `Tests/IPMonitorTests.swift`（離線 XCTest），驗證公網回應解析、惡意控制字元與長度上限防護、ISP／國碼轉換、IP 變動偵測、50 筆歷史與初讀失敗鎖寫保護、3 輪失敗斷線與恢復。
- **實機安裝**：`ios/project.yml` 預設 `CODE_SIGNING_ALLOWED: 'NO'` 且 `DEVELOPMENT_TEAM: ''`。安裝至實機前，請以 Xcode 開啟 `ios/IPMonitor.xcodeproj`，於 `IPMonitor` target 的 **Signing & Capabilities** 選擇您的開發團隊並調整為專屬 Bundle Identifier。若修改了 `project.yml`，可先執行 `xcodegen generate`。

### 合成畫面輸出範例

在開啟對應外查並取得合成資料（RFC 5737 文件範例位址 `198.51.100.42`）時的預期浮窗呈現：

- **簡潔模式**：`Wi-Fi · 198.51.100.42 · 12 ms`
- **完整模式（展開）**：顯示公網 IP `198.51.100.42`、國家／ISP、連線類型與 VPN 開／關、內網 IP、延遲 `12 ms` 與上次變動時間。

## 問題排除

| 現象 | 可能原因 | 建議處置 |
| --- | --- | --- |
| 啟動浮窗／監測後，公網 IP 與延遲顯示「等待查詢」或 `-- ms` | 外查開關預設全部關閉，以確保零預設外連 | 於主畫面依需求手動開啟「查公網 IP」、「查國家與 ISP」或「測 TCP 延遲」 |
| 「查國家與 ISP」或「IP 變動提醒與紀錄」無法開啟 | 兩項功能皆相依於「查公網 IP」 | 先開啟「查公網 IP」後再啟用 |
| Android 點擊啟動無反應或提示需要權限 | 尚未授予「顯示在其他應用程式上層」權限，或系統背景限制阻擋前景服務 | 點選「允許顯示在其他應用程式上層」授權，並檢查裝置省電／背景限制設定 |
| iOS 提示「此裝置不支援畫中畫」或背景停止更新 | 在模擬器執行、系統關閉畫中畫功能，或 iOS 背景暫停了 App | 請於 iPhone 實機測試，並確認系統「設定 → 一般 → 畫中畫」已開啟 |
| 歷史區塊顯示讀寫失敗並保留原始檔案 | 歷史 JSON 檔案損壞或權限異常，防呆機制拒絕覆蓋 | iOS 請排除異常後點「重新讀取紀錄」解鎖；若不需保留舊檔，Android 可於確認後點「清空紀錄」 |
| 拒絕通知權限後歷史仍有新紀錄 | 設計上通知權限僅控制系統推播，不影響已開啟的本機紀錄 | 若不希望記錄任何變動，請關閉「IP 變動提醒與本機紀錄」 |

## 授權條款

專案原始碼採用 [MIT License](LICENSE) 授權。

Android 目錄隨附之 Gradle 啟動腳本與 Wrapper JAR 另採 **Apache-2.0** 授權，散佈時請保留腳本內聲明與 JAR 中的 `META-INF/LICENSE`。公開或散布前，仍須自行確認圖示、向量資源、外部服務使用條款、第三方二進位授權與套件識別碼歸屬。
