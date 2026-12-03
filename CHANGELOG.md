# 版本紀錄

## 2026-12-01 — 車載平板跨日離線刷卡

- 新增本車離線快照，同步現行及已排定的班次、車輛指派、固定／住宿乘客資格及當日登記狀態，按內容版本下載。舊版單日 API 仍可使用。
- Android 依越南營運日期、班次時段及乘客資格有效期離線判定。每日登記未同步或班次重疊時顯示人工確認。
- Room 原地升級保留既有待上傳資料。名單與補傳各自重試，取消定期刪除未上傳 GPS，儲存空間不足時提醒並優先保留刷卡。
- LOCAL 後端已套用 V20，健康狀態 UP。Bus03 專用名單 API 實測 200，版本未變時回傳 304。後端完整測試未執行。
- Android 40 項單元測試通過。LOCAL debug APK 0.2.0-demo（versionCode 2）已原地更新 Bus03（R83X7048A2V），並確認平板在 12 月 1 日 16:38 儲存版本 22 的離線名單，含 Ecopark 及 503824 到 2027-12-01 的資格。更新後確認既有 18 筆刷卡仍保留在待補傳佇列。平板後續離線，尚未完成補傳及實體刷卡驗證。

## 2026-11-14 — 移除舊版車輛乘客權限

- 確認 LOCAL 舊 bus_employee_permission 表無其他資料表的外鍵或視圖依賴，透過 V19 刪除舊權限表；不使用 CASCADE，保留原有刷卡事件與快照。
- 移除車輛乘客權限的查詢、單人／批次加入及移除 API，清除對應 JPA 實體、Repository 與服務方法；移除 BusUpdateInput.clearPermissions、BusView.permissionCount 及後台舊權限選項。
- 員工異動仍會更新相關班次車輛設定版本。Android 現行 /api/device/v1/permissions 班次同步入口、本機快取及歷史升級路徑保留，無須更新 APK。
- LOCAL 後端 38 項測試、前端 TypeScript 檢查及 Vite 建置通過。已套用 V19 並重啟後端；健康狀態 UP，實際 Swagger 已無舊車輛權限入口，移除前後均為 91 筆刷卡紀錄。

## 2026-11-14 — 清理舊路線 API 與班次契約

- 移除 Routes 管理、站點與 Routes 關聯查詢、Buses 綁定 Routes 的 API，並清除後台已停用的路線編輯元件及呼叫。
- 班次建立／編輯改用必填且有順序的 stopIds，不再接受 routeId 選路線模式或 weekdays 設定；班次列表與明細不再回傳舊欄位。歷史及平板仍依賴的內部路線資料保留，無資料庫結構變更。
- fixed-members 改為 PUT /api/admin/v1/planning/shifts/{id}/passengers，後台同步改用新名稱；舊路徑移除。
- LOCAL 後端 38 項測試、前端 TypeScript 檢查與 Vite 建置通過。已重啟本機後端並確認健康狀態 UP、Swagger 200，實際 OpenAPI 不再包含指定舊入口及欄位，passengers 同時提供 GET／PUT。

## 2026-11-14 — Android 前景螢幕常亮

- Bus Tracking 主畫面顯示時保持螢幕亮起，避免閒置自動熄屏及鎖定；切換至背景後依 Android 原有設定處理，仍可按電源鍵手動鎖定。
- LOCAL 使用既有 .env.android-usb 與 Java 21 完成 APK 建置，版本為 0.1.0-demo（versionCode 1）；未修改版本及環境設定。尚未執行單元測試；ADB 未偵測到平板，安裝及實機常亮驗證待完成。

## 2026-11-13 — Android 橫向刷卡介面

- 採用 FIH 原始 Logo 與深藍品牌色，固定橫向；系統狀態與刷卡區依 22%／78% 分配可用寬度。
- 新增待機、成功、拒絕及黃色提醒畫面，保留授權資料未就緒與班次名單提醒、提示音和五秒復原。
- 顯示實際網路驗證、GPS 開關／權限、讀卡機狀態、授權資料同步時間與待上傳筆數；裝置細節改為點擊查看。
- LOCAL 使用既有 .env.android-usb 與 Java 21 完成 APK 建置，38 項 Android 單元測試通過；APK 版本為 0.1.0-demo（versionCode 1），已透過 Wi-Fi ADB 更新安裝至 Samsung SM-X110（R83X7048A2V），設定既有 8080 reverse 通道並確認橫向待機畫面、22%／78% 版面正常，啟動檢查未見 AndroidRuntime 崩潰。實際刷卡成功／拒絕尚未驗證。未修改環境設定值。


## 2026-11-13 — 班次名單彈窗與住宿篩選

- Dispatch 選取 View a shift roster 後，以彈出視窗顯示班次資訊、停靠順序及乘客名單，保留原有批次加入與名單維護功能。
- 移除獨立的 Change vehicle assignment 與 Fleet from selected date 表單，車輛配置統一透過班次 Edit 修改。
- Accommodation 新增工號／姓名／住宿地點搜尋、住宿地點與 Active／Ended 篩選，以及清除篩選與符合筆數顯示。
- 前端 TypeScript 檢查及 Vite 建置通過；LOCAL 畫面驗證班次名單彈窗開關、12 人資料載入、搜尋及組合篩選正常。本次僅修改管理後台，無資料庫變更。

## 2026-11-12 — 十進位員工卡號比對

- Excel 匯入及 employee.card_sn 保留十進位。V18 增加格式標記，原始 SEC 工作簿核對後僅將相符的 869 筆既有卡號標記為 DECIMAL。
- Android 依卡號格式將讀卡機 HF UID 的 SEC 位元組順序轉為無號十進位後比較。503824 的 B269EF4D 對應資料庫 1307535794；原始刷卡紀錄保留讀卡值。
- 匯入接受精確的十進位文字／安全整數儲存格，檢查正規化重複卡號及跨格式卡號衝突，FTP 與一般匯入共用相同規則。
- 後端 36 項、Android 38 項測試全部通過。LOCAL 已套用 V18、重啟後端，APK 0.1.0-demo（versionCode 1）已安裝至 R83X7048A2V，平板設定版本 19 確認同步成功。讀卡機未連接，實際刷卡仍待驗證。


## 2026-11-12 — 班次編輯

- Dispatch 每班新增 Edit，載入原名稱、Trip type、停靠順序、時間與車輛；可指定修改生效日期及有效迄日。
- V17 保留被取代的原班次與歷史，延續未來乘客來源及有效期；已有刷卡紀錄的期間禁止改寫，離線待回傳事件仍能對應原班次 ID。
- LOCAL 已套用 V17，完整後端 34 項測試及前端檢查／建置通過。後端已重啟，編輯 API 與現行網站確認正常。


## 2026-11-12 — PM5 輪詢與同卡間隔

- USB 讀卡輪詢以 200 ms 為目標週期，扣除實際 USB 處理時間後再等待；韌體回覆時間可能延長週期。
- 同一卡片接受間隔至少 1 秒，包含持續放置及移開後再感應；不同卡可立即接受。
- Android 35 項單元測試全部通過。0.1.0-demo（versionCode 1）APK 已更新至 R83X7048A2V 並確認啟動。讀卡機尚未接上，實際 RF 延遲待驗證。
- 同步仍受本機 Windows 程式控管阻擋未簽章 PostgreSQL 影響，事件 3077；Smart App Control 狀態為 Enforce。


## 2026-11-12 — 班次停靠順序

- Stops 獨立入口，Dispatch 直接選擇停靠站並調整順序，移除 Routes 導航及排班選路線步驟。
- 新增班次站點順序與名稱快照，V14 將轉入既有班次站點。批次加入與登記比對讀取班次站點。
- 支援複製原班次站點與時間為新班次草稿，再選車輛與乘客。
- LOCAL 已套用 V14，完整後端 19 項測試與前端建置通過，後端已重啟。Android 新增班次與停靠順序顯示，Android 34 項單元測試全部通過，已建置 LOCAL debug APK 0.1.0-demo（versionCode 1），已安裝至 Galaxy Tab A9（R83X7048A2V），啟動與 USB 8080 轉送確認正常。實機顯示讀卡機未連接，平板時間約慢 7 分鐘；Windows Code Integrity 3077 阻擋 PostgreSQL，故本次同步與實體刷卡驗證未完成。原設定位置的 Android SDK 已恢復。


## 2026-11-12 — 路線權限移除與 Boarding 整合

- Dispatch 使用 Trip type，支援依住宿地點及飯店／時段的每日登記群組，批次加入新班次或既有班次。
- Routes 移除 Allowed employees、路線乘客批次載入及舊版員工路線 Excel 匯入。V13 刪除 route_employee_permission 表。
- Boarding 統一提供 Boarding records 與 Registration comparison，Ride planning 專注需求及排班。
- LOCAL 已套用 V13，完整後端 18 項測試全部通過，前端檢查及建置通過。後端已重啟，現行網站及比較介面回應正常。


## 2026-11-12 — Dispatch 權限與住宿到期

- Buses 移除路線綁定操作，Fixed passengers 改稱 Passengers。平板依 Dispatch 班次名單判斷，舊車輛路線關聯資料保留供歷史查核。
- 每日越南時間 00:01 檢查已到期或提前結束的住宿，撤銷員工所有現行與未來班次名單資格並保留歷史；服務啟動時補查。已有接續且當天有效住宿的員工維持資格。
- LOCAL 已套用 V12，三項整合測試通過，包含一年期班次手動乘客到期撤銷、重複執行、員工停用與多車共用名單。管理後台建置通過。

## 2026-11-11 — 站點與提前結束乘車資格

- 時間選項改為獨立維護，登記與乘車地點名單可選任何啟用站點。
- 乘車地點名單增加逐列編輯和提前結束操作，結束後保留歷史並更新車載名單判斷。
- 管理後台 TypeScript 檢查與建置通過。LOCAL 已套用 V11，兩項排班整合測試通過，包含提前結束住宿後移除平板名單。後端已重啟，網站確認載入 Accommodation 與 End now。

## 2026-11-10 — GA 乘車登記與班次名單

- 管理後台新增 Ride planning，支援有效期乘車地點名單、當日 15:00 截止登記、需求統計、固定與單日班次、多車共用名單及刷卡比對。
- 車載平板依當日車輛班次核對乘客，將搭車權限、名單結果、實際班次與車輛分別記錄。
- LOCAL 後端編譯、管理後台建置及 Android 的 34 項單元測試通過。已建置 debug APK `0.1.0-demo`（versionCode 1），本次未安裝至實機。


## 2026-10-31 — Android NFC-PM5 整合與 Windows 開發移轉

本次已安裝的 APK 為 `0.1.0-demo`（`versionCode = 1`）。以下紀錄對應本次
原始碼提交，沒有將未變更的 APK 版本號描述為新版本號。

### 新增與調整

- 整合本次實機 NFC-PM5／CYB-TCC USB HID 讀卡機（VID `0483`、PID `4343`）。
- 支援 13.56MHz ISO14443A 卡的 4／7／10-byte UID，以及 125kHz EM ID 卡的
  40-bit 卡號；卡號採大寫十六進位，保留前導與尾端零。
- 加入 USB 授權、連線狀態、拔插恢復、封包長度與校驗檢查，以及同卡重複讀取抑制。
- 將 USB 讀卡結果接入既有離線乘車權限、刷卡事件、定位及同步流程。
- 關閉 Lock Task 與強制 Home launcher，清除舊版保留的鎖定政策；保留
  Device Owner 設備識別、開機自動啟動與背景工作。
- Samsung 平板不再啟動 Cardlan 618K 專用讀卡器；該路徑保留給舊 QCM2290 設備。
- 新增 Windows PowerShell LOCAL Android 建置入口及只讀 Windows HID 診斷工具。
  建置入口使用既有核准環境檔與指定 Java 21，支援選定單元測試。

### 一併保留的 Ubuntu 工作目錄調整

- 將權限快照同步拆為 `PermissionSyncWorker`，每四小時刷新；啟動、開機及
  網路恢復時檢查是否到期，手動同步先刷新權限再上傳佇列。
- GPS 記錄間隔由 10 秒改為 30 秒。以上調整在本次 Windows 開發前已存在，
  已包含於本次建置與安裝的 APK。

### 已完成驗證

- `Pm5ProtocolTest`：16 項測試通過，涵蓋分段封包、校驗失敗、UID 長度與零值、
  低頻位元組順序、實機頻率中繼資料及防重複刷卡狀態。
- LOCAL debug APK 建置成功，沿用原 Linux debug 簽章金鑰覆蓋安裝。
- Samsung Galaxy Tab A9（SM-X110、Android 14）可開啟 App 並返回 Samsung 桌面。
- Windows HID 只讀探測成功讀取兩種實卡，並觀察到移卡後的無卡回應。
- 擁有者確認：讀卡機透過 Hub 接上平板後，兩種卡均顯示正確卡號。

### 驗證範圍與後續事項

- 本次只執行指定的 NFC 封包單元測試，未執行全部 Android／後端測試。
- 尚未完成車上長時間供電、反覆拔插、USB 拒絕授權與實機防重複刷卡壓力驗證。
- HID／Indala 等其他低頻編碼及 ISO14443B／ISO15693 不在目前已驗證範圍。
- 詳細硬體與協定說明見 [NFC-PM5 整合紀錄](docs/nfc-pm5-integration.md)。

## 2026-11-12 - Employee Excel and FTP sync implementation (not activated)

- Added explicit Excel column mapping, administrator preview/import API, whole-file validation and transactional employee upserts. Existing IDs, absent employees and unmapped active status are preserved; changed data invalidates bus configuration snapshots.
- Added passive FTP/FTPS latest-file download, size/freshness/stability checks, monotonic source checkpoint and V15 sync history migration. Added daily scheduler registration component; startup/environment wiring remains pending owner-supplied settings and approval.
- Added parser/FTP selection unit tests and employee import integration tests. No build or tests executed; no database migration, import, FTP connection, deployment or APK change performed. Reviewed source and ran git diff --check (no whitespace errors; existing line-ending warnings).
- Actual NNN to SEC.xlsx header mapping remains unverified because attachment contents could not be read. See docs/employee-ftp-sync.md for limits, proposed configuration and verification commands.

## 2026-11-12 - Employee import defaults confirmed

- New employees default to active when newEmployeeActive is omitted or null; explicit source status still takes precedence and existing unmapped status is retained.
- FTP synchronization remains unregistered and disabled at the owner's request while the supplier integration is unfinished.
- No tests, build, FTP connection, database import or environment configuration changes performed.

## 2026-11-12 - SEC workbook LOCAL import preparation

- Read docs/NNN to SEC.xlsx: CHINA 753 and TAIWAN 116 employees; 869 distinct employee IDs and cards. Found four blank departments and 108 department paths longer than 100 characters.
- Added a LOCAL-only transactional one-time import command with ID/name/card mapping, exact numeric identifier conversion, conflict checks, retained existing status, new active employees and post-write comparison before commit.
- Added V16 and backend length alignment to retain complete department paths (255 characters). The import command applies the same compatible widening inside its transaction.
- LOCAL socket connections were denied by the execution environment (Windows 10013). No import, schema migration, build, test, backend restart or FTP activation performed. Importer source reviewed only; execution remains outstanding.
