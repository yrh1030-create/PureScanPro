# 全能纯净扫（PureScan Pro）

> **1.5.1 更新**：修复扫单张表格时被切成两页、或只剩半张的问题（表格竖线被当成了书缝）；影子压在表格中间时也能找到整张纸。
>
> **1.5.0 更新**：Word 导入重写，编号、项目符号、底纹、段落边框、制表位、页眉页脚、页码、横向页、浮动图章都按 Word 的排法来，导入后是干净白底、颜色不变，不再加灰底和歪斜；手机截图、电子图片从相册导入时原样保留，不再切边拉弯；装订本里拍歪的字会扶正，露出的桌面、手指擦掉，紧挨着它们的字不再跟着被擦；修复只有文字没有纸边时最后一行被裁掉。
>
> **1.4.0 更新**：找不到纸边时改按文字和书缝来分左右两页，旁边只拍到一半的邻页自动去掉；自动没分对可以手动“分成两页 / 合回一页”；一级、二级界面全部换成带文字的大按钮；去掉谷歌扫描界面；“去手写”不再擦花印刷字；修正登录夸克后没有自动开始上传。
>
> **1.3.0 更新**：重写去阴影和清边（装订凹槽的灰影、露出的旁页、订书钉、黑角、麻点一并去掉，红章和签字保留）；文字识别换成 PP-OCRv6，离线、不依赖谷歌服务，盖了章的字也能认；拍一页的处理明显加快。
>
> **1.2.0 更新**：改为自己按快门；每拍一页显示拉平后的成品，可单页重拍；摊开的合同 / 书左右两页自动分开；纸下压着东西鼓包、揉皱、多方向弯曲都能还原成平面（UVDoc 模型，离线运行）。
> 1.1.0：扫完一键发微信、自动起名归类、新首页。

纯本地离线、无广告的安卓扫描工具：厚工程资料连续扫描、文档库检索、拖拽排序/旋转、一键去手写、
发票/证件拼页、AI 清晰度增强、离线 OCR 转 Word/Excel、Word/Excel/PDF/ZIP 一键转“仿真扫描件”PDF。

技术栈：Kotlin + Coroutines · Jetpack Compose + Material 3 · Room · CameraX· ONNX Runtime（UVDoc 曲面还原 + PP-OCRv6 文字识别）· OpenCV · Coil。
`minSdk 24`，`targetSdk 35`。

---

## 1. 项目目录结构

```
PureScanPro/
├── settings.gradle.kts                 # 仓库配置（阿里云镜像优先）
├── build.gradle.kts                    # 项目级插件版本
├── gradle.properties
├── gradle/wrapper/gradle-wrapper.properties   # Gradle 8.9（腾讯云镜像）
└── app/
    ├── build.gradle.kts                # 依赖、签名、混淆、ABI 过滤
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml         # 权限、微信/钉钉“用其他应用打开”Intent、FileProvider
        ├── res/
        │   ├── xml/file_paths.xml
        │   ├── values/{strings,colors,themes}.xml
        │   ├── drawable/ic_launcher_{foreground,background}.xml
        │   ├── mipmap/ic_launcher(_round).xml            # Android 7.x 图标
        │   └── mipmap-anydpi-v26/ic_launcher(_round).xml # 自适应图标
        └── java/com/purescan/pro/
            ├── PureScanApp.kt          # Application：Coil 降采样配置、OpenCV 初始化、断点续扫恢复
            ├── AppContainer.kt         # 依赖容器、FileStore 目录管理、AppSettings 设置
            ├── MainActivity.kt         # 接收 ACTION_VIEW / SEND / SEND_MULTIPLE 外部文件
            ├── data/
            │   ├── Entities.kt         # DocumentEntity / PageEntity / CategoryEntity / SortMode
            │   ├── Daos.kt             # 关键词搜索(RawQuery)、分类筛选、批量页序/旋转/滤镜
            │   ├── AppDatabase.kt      # Room 数据库 + 内置分类预置
            │   └── DocumentRepository.kt  # 页面处理流水线、导入、导出、OCR、合并、清理
            ├── utils/
            │   ├── PixelOps.kt                  # 零依赖像素运算：模糊/形态学/背景估计/CLAHE
            │   ├── BitmapUtils.kt               # 降采样解码、EXIF、旋转、保存
            │   ├── AiEnhanceUtils.kt            # 模糊/暗光/噪点检测 + AI 增强（LiteRT/ONNX 接口预留 + 算法兜底）
            │   ├── HandwritingRemovalUtils.kt   # 去彩笔/铅笔、全笔迹清除、表格线保护、双图层精修
            │   ├── DocxToHtml.kt / PagedHtml.kt  # Word 排版还原、分页出图
            │   ├── DigitalPicture.kt           # 分清截图和拍的纸
            │   ├── PageShear.kt / SideTrim.kt   # 扶正歪字、认出桌面和手指
            │   ├── ImageFilterUtils.kt          # 4 种滤镜 + 仿真扫描件生成器 + 自动纠偏
            │   ├── PageMergeUtils.kt            # 证件 1:1 合拼 A4、2/4 张票据拼页、防盗水印
            │   ├── FileImportAndScanSimUtils.kt # ZIP 安全解压、docx/xlsx→HTML→离屏 WebView 分页、PDF 渲染
            │   ├── DocumentCleaner.kt          # 去阴影、清边、白底黑字留红章
            │   ├── OcrEngine.kt                # 离线文字识别（PP-OCRv6）
            │   ├── OcrAndOfficeExportUtils.kt   # 离线中文 OCR、坐标聚类还原表格、纯 Kotlin docx/xlsx/csv 生成
            │   ├── PdfExportUtils.kt            # 流式防 OOM 的 JPEG-PDF 写出器（分档压缩 + 进度）
            │   ├── DocumentEdgeDetector.kt      # 找纸、分左右页、选拉平方案
            │   ├── TableLines.kt                # 分清书缝和表格竖线
            │   ├── TextLayout.kt                # 看不出纸边时，按文字块和书缝找页面
            │   └── ShareUtils.kt                # FileProvider 分享、另存为、保存到相册
            ├── cloud/                           # 云同步：CloudSettings、QuarkProvider、WebDavProvider、CloudSyncWorker
            ├── ui/cloud/CloudSyncScreen.kt      # 云同步设置页 + 夸克网页登录页
            └── ui/
                ├── AppNavHost.kt                # 路由
                ├── theme/Theme.kt
                ├── components/{Common,Simple}.kt # 缩略图、对话框；大按钮、底部菜单
                ├── components/CropEditor.kt     # 四角手动微调 + 放大镜
                ├── home/                        # MainScreen（首页 / 拍照 / 更多，全部文档是首页的下一级）
                ├── done/DoneScreen.kt           # 扫完页：一键发微信
                ├── share/ShareActions.kt        # 一键生成并发送
                ├── detail/                      # DocumentDetailScreen、拖拽排序网格、滤镜/导出面板
                ├── camera/                      # CameraScanScreen 内置连拍扫描（实时四角叠加）
                ├── crop/RecropScreen.kt         # 重新裁剪
                ├── handwriting/                 # HandwritingRemovalScreen 去手写精修
                ├── merge/                       # MergeLayoutScreen 证件/发票拼页
                ├── ocr/OcrScreen.kt             # OCR 结果查看/校对/复制
                └── settings/SettingsScreen.kt
```

---

## 2. 在 Android Studio 中编译打包

### 环境要求
- **Android Studio Ladybug (2024.2) 或更新版本**（自带 JDK 17/21）
- Android SDK Platform **35**（首次同步时 Android Studio 会提示自动安装）
- 网络：已配置阿里云 Maven 镜像和腾讯云 Gradle 镜像，国内可直接同步

### 步骤
1. Android Studio → **File → Open**，选择本项目根目录（含 `settings.gradle.kts` 的文件夹）。
2. 等待 **Gradle Sync** 完成（首次需下载 Gradle 8.9 与依赖，约 5~15 分钟）。
   - 若提示 “Gradle JDK” 不对：**Settings → Build Tools → Gradle → Gradle JDK** 选 `jbr-17` 或 `jbr-21`。
3. **Debug APK**：菜单 **Build → Build App Bundle(s) / APK(s) → Build APK(s)**，
   输出在 `app/build/outputs/apk/debug/app-debug.apk`，可直接装到手机。
   也可以手机开启 USB 调试后点 ▶ Run 直接安装运行。
4. **Release APK**：**Build → Generate Signed App Bundle / APK → APK**，
   新建或选择你的 keystore，选择 `release` 构建类型，输出在 `app/build/outputs/apk/release/`。
   - 未配置签名时 `release` 默认使用 debug 签名（方便自测安装）；正式分发请务必换成自己的 keystore，
     可在 `app/build.gradle.kts` 中添加：
     ```kotlin
     signingConfigs {
         create("release") {
             storeFile = file("你的.jks")
             storePassword = "******"
             keyAlias = "purescan"
             keyPassword = "******"
         }
     }
     // buildTypes.release 中改为：signingConfig = signingConfigs.getByName("release")
     ```

### 命令行构建（可选）
已打包好的 APK 在 `APK输出/` 目录。项目自带 Gradle Wrapper，设置好 `JAVA_HOME`（JDK 17）和 `local.properties` 中的 `sdk.dir` 后：
> 项目路径含中文（如 `E:\扫描`）时，已在 `gradle.properties` 加了 `android.overridePathCheck=true`；
> 若仍报路径错误，可用 `subst P: E:\扫描` 映射成英文盘符，再在 `P:\` 下构建。

```
./gradlew assembleDebug      # Windows 用 gradlew.bat assembleDebug
./gradlew assembleRelease
```

---

## 3. 功能与实现要点

| 需求 | 实现 |
|---|---|
| 大批量扫描不闪退 | 所有解码按最长边 2800px 降采样；Coil 缩略图按需尺寸解码 + 20% 内存缓存；页面处理受信号量限流（内存 < 500MB 的机型单路）；PDF / Word 流式逐页写盘并 `recycle()`；`largeHeap` |
| 断点续扫 | 每拍一页**原图立即入库**（`pendingInit`），裁剪增强在后台排队；进程被杀后启动时自动续处理 |
| 扫描引擎 | 默认 CameraX + OpenCV，自己按快门；设置里可打开自动拍（`AutoCaptureDetector`） |
| 不平整页面 | `PageDetector` 多方式检测纸张外形并拟合弯曲的四边、收掉厚册子露出的下层页边；`PageFlattener` 做透视 + 弯边拉直 + 书脊处间距还原，再按文字行 / 表格线整页拉直 |
| 任意弯曲 / 鼓包 | `UvDocModel` 预测纸面网格，`PageFlattener.flattenWithModel` 把网格外圈对齐到检测出的纸边后用原图重采样；平整页面跳过模型，结果更差时退回几何法 |
| 左右两页 | `PageDetector.detectPages`：找书缝（连续暗沟、没有文字横穿、和文字方向垂直）后切成两页，空白背面和只露一条的页不要。认不出纸边时用 `TextLayout`：两块文字之间有竖直空白、且那里有书缝的明暗或两边文字角度不同才分开，有表格线穿过就不分。两种办法都要再过一遍 `TableLines`：暗线上有横线穿过的是表格竖线，不是书缝。手动分合：`DocumentRepository.splitPage / joinPages` |
| 重拍 | `DocumentRepository.retakePage`：换掉照片，页序和滤镜不变；同一张照片分出来的两页一起换 |
| 扫完自动整理 | 后台离线识别 → 横着倒着的页自动转正 → `AutoTitle` 按首页标题起名 → 归类；`DoneScreen` 一键发微信 |
| 文档库检索 | 标题 / 分类 / 全部页面 OCR 文字多关键词 `LIKE` 搜索；分类筛选；按修改时间、创建时间、名称（拼音排序）、页数排序；置顶；合并文档 |
| 自动归档 | 导入文件或 OCR 后根据标题/内容关键词（合同、纪要、发票、施工…）自动设置分类 |
| 拖拽排序 / 倒序 / 旋转 | 自定义长按拖拽网格（含边缘自动滚动）；一键反转页序；旋转为非破坏性 `rotationDegrees`，显示与导出时实时生效 |
| 去手写 | 在原照片上按颜色找笔迹、从去过阴影的成品上擦（蓝/蓝黑/红/其他彩笔，铅笔默认不擦）+ 表格线长游程保护；全笔迹模式按字高/笔画宽度特征判别手写；橡皮擦/还原笔精修、撤销重做 |
| AI 增强 | 拉普拉斯清晰度、亮度、Immerkær 噪声估计自动触发；背景除法去阴影 + sigma 降噪 + CLAHE + USM 锐化 |
| 导入转扫描件 | ZIP（Zip Slip 校验、GBK 文件名、1GB/3000 条目上限、过滤 `__MACOSX`）→ docx/xlsx 解析为 HTML → 离屏 WebView 按文档自己的纸张和页边距分页、放页眉页脚 → 仿真扫描滤镜 → 纯图像 PDF |
| 导出 | PDF 三档压缩 + A4/跟随图片 + 可选页码；Word 可编辑文字版 / 高清图文版；Excel（每页一个 Sheet）+ UTF-8 BOM CSV；高清图片保存相册或分享 |

### 云同步（夸克网盘 / WebDAV，WiFi 下自动上传）
入口：更多 → 自动存网盘。
- 扫描 / 导入的文档先保存在本地；文档新增或修改后静默约 1 分钟，由 WorkManager 排队，**连上 WiFi 时自动在后台上传**（App 退到后台、手机重启后仍有效；每小时补查一次；失败自动重试）。
- 每份文档导出为 PDF，上传到 `根文件夹/分类/文档名.pdf`；改名、改分类、改页面后会自动更新云端文件（旧版本夸克放回收站，WebDAV 删除）。删除本地文档不会删云端备份。
- 首页列表中已同步的文档显示 ☁✓ 图标。
- **夸克网盘**：夸克没有开放官方上传接口，这里用的是夸克网页版接口（参考开源项目 Alist 的实现）：在 App 内“网页登录夸克”（或在“其他网盘和更多设置”里粘贴电脑浏览器的 Cookie）。**夸克改接口后可能失效，存在账号被风控的可能**，失效时设置页会提示重新登录。
- **WebDAV**：坚果云 / 群晖 / NAS / Nextcloud / Alist 都支持，标准协议、最稳定。想稳定地传到夸克，推荐在电脑或 NAS 上部署 Alist 挂载夸克网盘，再用 App 的 WebDAV 上传到 Alist。
- 账号、密码、Cookie 只保存在本机应用私有目录（`allowBackup=false`）。

### 端侧 AI 模型接入（预留接口）
默认使用内置算法即可开箱运行。若要接入 LiteRT / ONNX Runtime 模型：
1. 在 `app/build.gradle.kts` 添加运行时依赖（如 `com.google.ai.edge.litert:litert` 或 `com.microsoft.onnxruntime:onnxruntime-android`），模型放入 `src/main/assets/`；
2. 实现 `AiEnhanceUtils.EnhanceModel` 或 `HandwritingRemovalUtils.SegmentationModel`；
3. 在 `PureScanApp.onCreate()` 中赋值 `AiEnhanceUtils.externalModel = ...` / `HandwritingRemovalUtils.model = ...`。
模型不可用或推理失败时自动回落到内置算法。

---

## 4. 已知限制 / 测试建议
- **全笔迹清除（纯黑中性笔）** 是启发式算法：手写与印刷体字号、笔画粗细差异明显时效果好；差异小时会有残留或误删，请用“橡皮擦 / 还原笔”精修，或接入分割模型。
- **Word 导入** 支持样式继承、编号与项目符号、制表位（含目录点线）、段落边框和底纹、表格（合并单元格、重复表头、条件样式）、页眉页脚与页码、分节和横向页、嵌入/浮动图片、文本框、脚注；不支持 EMF/WMF 矢量图（会提示有几张没显示）、分栏、水印、艺术字。手机上没有的字体用系统字体代替，换行位置可能和电脑略有出入。旧版 `.doc/.xls` 需先另存为 `.docx/.xlsx` 或 PDF。
- **Excel 导入** 支持多 Sheet、共享字符串、合并单元格、边框、加粗、对齐、填充色、常见数字/日期/百分比格式；公式取缓存值；单表最多 3000 行 × 60 列。
- **Excel 导出** 基于 OCR 坐标聚类，规整表格效果最佳；无框线、跨行表格可能需要手动调整。
- 文字识别（PP-OCRv6 small，约 31MB）和曲面还原（UVDoc，约 32MB）的模型都打包在安装包里，完全离线（已限定只打包 arm64-v8a / armeabi-v7a）。
- 电脑上的测试：`gradlew testDebugUnitTest -Dscan.samples=样张目录`（拉平、自动拍、起名、出 PDF、界面截图）。
- 建议重点测试：50 页以上连拍（低内存机型）、微信“用其他应用打开”docx/xlsx/zip、证件拼页打印后的实际尺寸。

## 5. 开源组件
见 [THIRD_PARTY.md](THIRD_PARTY.md)。
