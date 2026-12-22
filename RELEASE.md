# Emula TW 1.0.7-wear-tw.2｜Wear OS 繁體中文版

以 [Emula](https://github.com/ch3sh1re/Emula) 為基礎的社群修改版，適用於具備相容 NFC 介面的 Wear OS 手錶。

## 本次更新

- **新增自訂星期切換**：每張卡片可獨立設定固定時間及星期一至日，支援平日、週末、每天或自訂星期組合。
  - 例如：Office 卡片設定週一至週五 08:00，Home 卡片設定每天 18:00，週末便不會自動切換成 Office。
  - 原有每日排程會保留；單次執行仍可使用。同一時間、星期重疊的不同卡片排程不允許儲存。
- 修正定時切換後重新進入 App 時，啟用中的卡片可能被取消的問題。保留原有安全還原機制。
- 單次排程結束後保留原設定時間，方便再次安排，但不會自動重複執行。

## 安裝與更新

請下載附件中的 **Emula-TW-wear.apk**。首次安裝需要電腦、無線偵錯及一次性 ADB 授權。請依照[繁體中文安裝教學](https://github.com/xangin/Emula/blob/wear-tw-v1.0.7-2/wear/README.md)操作。

套件名稱為 `io.github.xangin.emula.wear`。此版延用上一版簽章，已安裝 Emula TW 的使用者建議先停止模擬，再以 `adb install -r Emula-TW-wear.apk` 覆蓋更新，無須先解除安裝。

相容性依手錶韌體和讀卡機而異。請僅使用有權使用的卡片。

## 原始碼與授權

本版依 GNU GPL 第 3 版發布。可在本頁下載對應版本的原始碼。感謝原作者 ch3sh1re。

## 檔案驗證

APK 的 SHA-256 校驗值如下。

```text
8266dfa891639d476b7f27b86fd8b223f0721b62bada9204c4d13bd912d981ea  Emula-TW-wear.apk
```
