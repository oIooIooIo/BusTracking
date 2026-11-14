# GA 排班與登記

管理後台的 **Ride planning** 使用營運日期查看乘車需求、班次與刷卡比對。後端以越南當地時間判斷登記截止與班次，班次辨認時段包含開始時間，在結束時間截止。

## GA 操作

1. 在獨立 **Stops** 頁面維護乘車地點，於 **Departure times** 維護共用的下班時間選項。所有啟用站點都能搭配任一啟用的時間選項。
2. 在 **Accommodation** 選員工、乘車站點和有效起訖日。迄日當天仍有效。每列的 **Edit** 可修改地點與日期，**End now** 可立即結束這筆資格，歷史紀錄保留。平板收到同步更新後會套用。
3. 在 **Daily registrations** 查看或代為填寫當天登記。員工資料取自現有主檔，同一人同一天再送出會更新原登記。15:00 起停止修改。
4. 在 **Dispatch** 建立長期或單日班次。選 Trip type，逐站加入停靠地點並用上下按鈕調整順序，再選車輛、發車及辨認時間。班次在有效日期內每天適用。可直接選擇乘客，上班可依乘車站點批次加入。下班可合併多組已截止的登記，班次須依序經過其上、下車站。
5. 同一班可配置多車，乘客任搭其中一台都屬班次相符。透過班次 **Edit** 調整車輛及生效日期；選取 **View a shift roster** 後，在彈出視窗查看停靠順序與乘客，並依住宿地點或登記群組批次加入、維護名單。
6. 車載平板下載當天班次。排班臨時更新時可使用平板既有手動同步。離線辨認依最後下載的資料，過期的班次名單提示權限待核對。
7. 在 **Boarding → Registration comparison** 對照截止時的需求、實際車輛和班次。無大巴刷卡紀錄只表示系統沒收到該員工的上車紀錄。

## 台北 IT 對接範圍

Accommodation 名單可依工號、姓名或住宿地點搜尋，並同時套用住宿地點及 Active／Ended 篩選；**Clear filters** 清除所有條件。篩選顯示目前營運日期查得的紀錄。

目前管理介面在 `/api/admin/v1/planning`，僅限現有管理員身分。這些介面供 GA 使用；員工 App 的登入及員工端路由等待兩端確認身分驗證方案。員工端接入時，後端應由驗證完成的身分取得員工 ID，呼叫共用的 `RideRegistrationService.register`。

登記所需的行程資料為營運日期、上車站 ID、目的站 ID、預計搭車時間及專案名稱。工號、姓名和部門由後端從員工主檔保存當時的值。GA 目前可透過下列操作檢查資料流程。

| 操作 | 管理端介面 |
|---|---|
| 取得時間選項 | GET /options |
| 取得啟用的住宿乘車站 ID | GET /pickup-stops |
| 查看當日登記 | GET /registrations?date=YYYY-MM-DD |
| 登記或改班 | PUT /registrations/YYYY-MM-DD |
| 查看當日班次 | GET /shifts?date=YYYY-MM-DD |
| 查詢登記與刷卡比對 | GET /reconciliation?date=YYYY-MM-DD |

既有班次可在 Dispatch 選取後，依 Accommodation 地點或當日登記的飯店與時段批次加入乘客。Stops 提供地點管理，站點順序由各班次保存；原 Allowed employees 及其舊版員工路線 Excel 匯入入口隨權限表移除。

班次保存各自的站點順序。可選既有班次並按 **Copy as new shift**，複製站點與時間，再選日期、車輛及乘客後儲存。Android 同步當日班次、停靠順序與乘客核對結果，離線使用最後一次下載的資料。

## 班次 API 契約

- 建立／編輯班次一律傳入有順序的 `stopIds`，至少兩站且不可重複；不再提供 `routeId` 或 `weekdays`。有效起訖日內每天適用，班次明細及列表也不再回傳這兩項舊設定。
- 查詢乘客使用 `GET /api/admin/v1/planning/shifts/{id}/passengers?date=YYYY-MM-DD`；加入／移除乘客使用同一路徑的 `PUT`，內容為 `start`、`employeeIds`、`include`。舊 `fixed-members` 路徑已移除。
- 舊 Routes 管理、站點查詢關聯 Routes、Buses 綁定 Routes 的管理 API 已移除。歷史路線識別資料保留供既有班次、平板及刷卡紀錄對應。
- 舊車輛乘客權限管理 API 及 `bus_employee_permission` 表已移除；Buses 不再提供 `clearPermissions` 或 `permissionCount`。授權統一由班次乘客名單提供，員工狀態異動仍會更新相關車輛的設定版本。
- `/api/device/v1/permissions` 是 Android 同步當日班次的現行入口，會保留。Android 本機快取及舊資料庫升級紀錄與已移除的伺服器權限表不同，既有刷卡紀錄不受此移除影響。
