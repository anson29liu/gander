# Gander Office

輕量、離線的 Word / Excel / PowerPoint 閱讀器（Android）。
文件永遠離線讀取。只有你手動按檢查更新時才連網。

- 開啟 Word（`.doc`、`.docx`）、Excel（`.xls`、`.xlsx`，含加密檔案輸入密碼開啟）、
  PowerPoint（`.ppt`、`.pptx`），在手機本機渲染，不上傳文件。
- 最近檔案、加入資料夾瀏覽、資料夾內搜尋/排序/篩選、文件內搜尋、夜間模式、
  列印、分享、記住上次讀到的位置。
- 無廣告、無追蹤、無分析 SDK。文件開啟路徑不連網，WebView 沙盒與 CSP 收緊
  （見下方「隱私與網路」）。

## Fork 來源與授權

- 本專案 Fork 自 [mokshablr/gander](https://github.com/mokshablr/gander)，
  原作者 Arjun Maniyani。感謝原作者的開源工作。
- 基準版本：上游 v2.16（commit `5c02bf74a7d34ec6f231e2dd54bcbf3594da6be8`）。
- 授權：MIT（見 [LICENSE](LICENSE)，全文保留，Copyright (c) 2026 Arjun Maniyani）。
  第三方函式庫授權見 App 內「Open source licences」，與
  `app/src/main/assets/licences.md`。
- applicationId：`io.github.anson29liu.ganderoffice`，與上游
  `com.arjun.gander` 不同，可與上游 Gander 並存安裝。顯示名 Gander Office，
  版本命名 `2.16-office.1`（上游基準版本 + `-office.N`）。

## 與上游的差異

- **Office 專用化**：只保留 Word（doc/docx）、Excel（xls/xlsx，含加密 Excel
  輸入密碼開啟）、PowerPoint（ppt/pptx）。移除 PDF、影音、圖片、EPUB、ZIP、
  STL、DXF、Markdown、HTML、文字/code 的入口與只服務這些格式的元件
  （pdf.js 全棧與 CMaps/wasm、Media3、圖片檢視/縮圖、ZIP 瀏覽、照片挑選刪除等）。
  首頁格式磚改為 DOC / XLS / PPT 三磚；檔案挑選器與「Open with」/分享入口只接受
  六種 Office MIME；資料夾列表只列 Office 檔案與資料夾。
- **親戚格式不再開啟**：`.docm`、`.xlsm`、`.pptm`、`.dotx`、`.xltx`、`.potx`、
  `.csv`、`.odt`、`.ods`、`.rtf` 等沒有入口，內容層也不例外：名為 `.doc` 的檔案
  內容必須是 OLE Compound File（Word 97-2003），RTF、Flat ODT 或 OpenDocument
  改名為 `.doc` 一律拒絕並以繁中說明只支援 Word 97-2003 的 `.doc`（`.ppt` 同理，
  只接受 PowerPoint 97-2003 的 compound file）。路由以副檔名為準：副檔名不是
  六種之一就顯示不支援卡（即使 MIME 標成 Office 也不開）；只有無副檔名或通用
  `.bin` 副檔名時才改看 MIME。兩個舊名例外仍在，因為內容本身就是 Office
  格式：Word 單檔 XML package（Flat OPC，`.docx` 零件裝在一個 XML 裡）名為
  `.doc` 時送 Word 頁開啟，zip 內容（`.pptx`）名為 `.ppt` 時送投影片頁開啟。
  CSV 入口已移除，連帶上游的文字 code page 猜測（TextEncoding）一併刪除；
  試算表內部文字解碼改固定 windows-1252 fallback。
- **Excel 圖表繪製**（上游只有佔位框）：xlsx 內的圖表以自寫 SVG 畫在原錨點
  位置，支援長條/直條（群組、堆疊、百分比堆疊）、折線、圓餅、環圈與散佈圖，
  以及直條加折線的組合；數值讀圖表快取（numCache/strCache），無快取時讀
  參照的儲存格；系列顏色用圖表指定色，缺色用 Office 預設色票。雷達、區域、
  泡泡、曲面、股價等其他類型保留佔位框並以繁中說明類型。
- **手動檢查更新**（上游沒有）：About 頁「檢查更新（手動）」按鈕觸發，見下方。
  為此新增 `INTERNET` 與 `REQUEST_INSTALL_PACKAGES` 兩個權限，僅更新模組使用；
  建置期權限 allowlist 同步收緊為「只准這兩個」，多出任何權限建置即失敗。
- **WebView 更收緊**：CSP 移除 `'wasm-unsafe-eval'` 與 `media-src`（Office
  渲染用不到）；顯式關閉 `allowFileAccessFromFileURLs`、
  `allowUniversalAccessFromFileURLs`，`mixedContentMode` 不允許混合內容。
  其餘沙盒（無 file/content access、Cookie 全關、導航攔截、http/https 回空 404）
  沿用上游。
- **About 頁**：顯示 Fork 來源 mokshablr/gander、原作者 Arjun Maniyani、MIT，
  以及實際向 Android 讀回的權限清單。檔案類型與授權頁改為純文字捲動顯示
  （Markdown 檢視器已移除）。
- **移除 Google Play 入口**：Rate / Switch to Google Play 不適用於本 Fork，已移除；
  分享文案指向本 repo。
- **簽名**：以 Fork 自己的金鑰簽署（見下方），不沿用上游金鑰或其預設密碼；
  debug 版刻意不加 `.debug` applicationId 後綴，APK 報告的 applicationId 與
  發布版一致。這樣真機上才能驗證「覆蓋更新」流程（同 ID、versionCode 較高、
  系統安裝程式接手）與發布版完全相同；代價是 debug 版與發布版不能並存，
  裝 debug 版會蓋掉發布版（資料保留與否依簽名是否相同而定）。

## 手動檢查更新

- 僅 About 頁按鈕手動觸發；無背景檢查、無啟動/開機檢查、不自動重試。
- 固定查詢
  `https://api.github.com/repos/anson29liu/gander/releases/latest`。
- 先顯示新版本與更新說明，使用者確認才下載。
- 下載 APK 到 App cache 後，計算 SHA-256 並與 Release 附的 `.sha256` 校驗值比對；
  不符即刪除下載檔並明確報錯，不安裝。`.sha256` 只是**完整性檢查**，不是
  發布者認證：能發布 Release 的人也能替換 APK 後重算一份相符的校驗值。
  真正的發布者認證靠簽章：SHA-256 相符後、交系統安裝前，再以
  `PackageManager.getPackageArchiveInfo`（帶 `GET_SIGNING_CERTIFICATES`）讀回
  下載檔，確認 packageName 等於本 App 的 applicationId、versionName 與
  Release tag 的版本一致、versionCode 大於目前版本，並比對下載 APK 與已安裝
  App 的簽署憑證 SHA-256 指紋，必須完全相同（讀不到簽章也拒絕），不符一樣
  刪檔報錯；其後系統安裝程式自身的簽章規則再把關一次。都通過才以
  `ACTION_VIEW` + FileProvider 交系統安裝程式；若 Android 未允許本 App 安裝
  更新，會說明並引導到系統設定。debug 版與正式版若用不同金鑰簽署，彼此不能
  透過此流程覆蓋更新（指紋不符會被拒絕），需先解除安裝再裝另一版。
- 下載位址只接受 HTTPS 且網域在 GitHub 白名單（`api.github.com`、`github.com`、
  `objects.githubusercontent.com`），資產 URL 與每一跳 redirect 都檢查；
  scheme/host 大小寫不敏感。安裝檔資產必須命名為 `GanderOffice-*.apk`
  （只有一個 APK 時也不例外），檔名含路徑分隔符、`..`、反斜線或非法字元
  一律拒絕，下載目的地以 canonical 路徑驗證落在 cache 的 `updates` 目錄內。
  JSON/校驗檔以串流讀取並即時檢查大小上限，超限立即中止。
- 網路/HTTP/解析/校驗/安裝權限等失敗都顯示明確錯誤，不靜默。
- 文件開啟、渲染、搜尋全程離線；更新模組是唯一連網的程式碼，且不接觸文件內容。

### Release 資產命名慣例（發布者須遵守）

每個 Release 的 tag 必須恰為 `office-v<versionName>`
（例如 `office-v2.16-office.1` 對 versionName `2.16-office.1`），並附恰兩個
資產：

- `GanderOffice-<versionName>.apk`（例如 `GanderOffice-2.16-office.1.apk`）
- `GanderOffice-<versionName>.apk.sha256`（即 APK 同名加 `.sha256`），內容為
  `sha256sum` 格式，第一欄是 APK 的 SHA-256 hex。

配對嚴格執行、沒有 fallback：多一個 APK、多一個或名稱不同的 `.sha256`、
任一重複、任一缺失、tag 與資產版本不一致，或任一資產不完整（缺名稱或
下載位址、或欄位型別不對），App 都拒絕整個 Release 的更新並說明原因，
不會挑一個「最像的」資產來裝，也不會靜默忽略不完整的資產。

## 簽名金鑰（不上傳、務必備份）

- 正式金鑰與密碼**永遠不進 repo、不上傳 GitHub**。建置時金鑰放
  `keystore/gander-office.jks`（本機），密碼放 `~/.gradle/gradle.properties`
  的 `GANDER_OFFICE_STORE_PASSWORD` / `GANDER_OFFICE_KEY_PASSWORD`。
  沒有金鑰或密碼時 release 建置為未簽名，debug 建置照常可用；
  程式碼內沒有任何預設/備援密碼。
- **金鑰遺失 = 無法再發布能覆蓋更新已安裝版本的 APK**，使用者只能解除安裝重裝
  （最近檔案與資料夾授權一併消失）。請把金鑰檔與密碼備份在至少兩個安全位置
  （例如密碼管理器 + 離線備份），並定期確認備份可讀。

## 已知限制

- 加密 Word / PowerPoint 無密碼開啟流程（上游僅加密 Excel 支援）。
- Excel 圖表只畫長條/直條、折線、圓餅、環圈與散佈圖的基本型：趨勢線、誤差線、
  次要座標軸、3D 效果與圖表動畫不畫；雷達、區域、泡泡、曲面、股價、子母圓餅
  等類型顯示繁中佔位說明。圖表數值以檔案內的快取為準（Excel 上次計算的結果），
  無快取時讀參照儲存格的目前值；公式不會為了圖表重新計算。舊版 `.xls` 的
  嵌入圖表不繪製。圖表資料量有安全上限：單一 chart XML 解壓後 4 MiB、整個
  活頁簿 chart XML 總量 16 MiB 與圖表 100 張、XML 節點 25 萬與巢狀深度 64、
  快取索引與點數、系列數，以及繪製 SVG 元素 20,000（估算含圖例、標籤、
  切片、軸與格線，繪製時另有計數器硬上限）；超過上限的圖表顯示繁中佔位
  說明，不繪製也不會讓頁面卡死，其他圖表照常繪製。xlsx 套件本身在解壓前
  先看 ZIP 中央目錄宣告的解壓總量（256 MiB）、項目數與壓縮比，異常
  （壓縮炸彈式）直接以繁中錯誤拒絕開啟，不先解壓。此檢查依據中央目錄的
  宣告值；宣告與實際 deflate 串流不一致的惡意檔案不在此檢查範圍內
  （SheetJS 同步解壓、無串流上限介面），不宣稱能防所有 ZIP bomb。
- 舊版 PPT（`.ppt`）為文字 + 圖片大綱，非投影片排版（上游行為）。
- 手動更新需要 GitHub Release 遵守上方資產命名慣例；沒有 Release 時
  檢查更新會明確報錯，不會假裝已是最新。
- 名為 `.doc` 的 RTF 或 Flat ODT 檔案不再開啟（見上方親戚格式一節）：
  只接受 Word 97-2003 的 OLE Compound File，誤名檔案會看到繁中錯誤說明，
  請以 `.doc`（Word 97-2003）或 `.docx` 重新儲存。

## 建置

需要 JDK 21（Robolectric 測試需要；上游 CI 亦用 Java 21）、Android SDK
platform 36。`./gradlew assembleDebug` 或 `assembleRelease`；
Kotlin 單元測試 `./gradlew testDebugUnitTest`，
Python viewer 測試在 `tests/viewer`（需 Playwright）。
