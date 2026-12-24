# 用到的开源组件

| 组件 | 用途 | 许可 | 来源 |
|---|---|---|---|
| UVDoc 模型（`app/src/main/assets/uvdoc_grid.onnx`） | 弯曲、鼓包、褶皱的纸还原成平面 | Apache-2.0 | https://huggingface.co/PaddlePaddle/UVDoc_onnx ，原项目 https://github.com/tanguymagne/UVDoc （MIT） |
| PP-OCRv6 small 检测、识别模型（`app/src/main/assets/ocr_det.onnx`、`ocr_rec.onnx`、`ocr_dict.txt`） | 离线文字识别 | Apache-2.0 | https://huggingface.co/PaddlePaddle/PP-OCRv6_small_det_onnx ，https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec_onnx |
| ONNX Runtime | 在手机上离线运行上面的模型 | MIT | https://github.com/microsoft/onnxruntime |
| OpenCV | 纸张边缘检测 | Apache-2.0 | https://github.com/opencv/opencv |
| Google ML Kit | 系统自带的文档扫描入口（可选） | Google APIs 服务条款 | https://developers.google.com/ml-kit |
| CameraX / Compose / Room / WorkManager | 相机、界面、数据库、后台任务 | Apache-2.0 | https://developer.android.com/jetpack |
| OkHttp、Coil | 网络、图片加载 | Apache-2.0 | https://github.com/square/okhttp ，https://github.com/coil-kt/coil |

**对模型文件的改动**：UVDoc 官方 `inference.onnx`（SHA-256 `54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6`）
截取到输出变形网格（45×31）为止，去掉了最后的重采样，这样可以用原始高清照片还原。权重未改动。

PP-OCRv6 检测模型原样使用（SHA-256 `d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e`）；
识别模型（官方文件 SHA-256 `5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634`）只在末尾加了“取最可能的字”这一步，权重未改动；
`ocr_dict.txt` 取自官方 `inference.yml` 的字表。

论文：Verhoeven, Magne, Sorkine-Hornung. *UVDoc: Neural Grid-based Document Unwarping*. SIGGRAPH Asia 2023.
