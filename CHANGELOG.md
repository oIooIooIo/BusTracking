# 版本紀錄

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
