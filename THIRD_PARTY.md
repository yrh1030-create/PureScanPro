# 用到的开源组件

| 组件 | 用途 | 许可 | 来源 |
|---|---|---|---|
| UVDoc 模型（`app/src/main/assets/uvdoc_grid.onnx`） | 弯曲、鼓包、褶皱的纸还原成平面 | Apache-2.0 | https://huggingface.co/PaddlePaddle/UVDoc_onnx ，原项目 https://github.com/tanguymagne/UVDoc （MIT） |
| ONNX Runtime | 在手机上离线运行上面的模型 | MIT | https://github.com/microsoft/onnxruntime |
| OpenCV | 纸张边缘检测 | Apache-2.0 | https://github.com/opencv/opencv |
| Google ML Kit | 离线中文识别 | Google APIs 服务条款 | https://developers.google.com/ml-kit |
| CameraX / Compose / Room / WorkManager | 相机、界面、数据库、后台任务 | Apache-2.0 | https://developer.android.com/jetpack |
| OkHttp、Coil | 网络、图片加载 | Apache-2.0 | https://github.com/square/okhttp ，https://github.com/coil-kt/coil |

**对模型文件的改动**：官方 `inference.onnx`（SHA-256 `54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6`）
截取到输出变形网格（45×31）为止，去掉了最后的重采样，这样可以用原始高清照片还原。权重未改动。

论文：Verhoeven, Magne, Sorkine-Hornung. *UVDoc: Neural Grid-based Document Unwarping*. SIGGRAPH Asia 2023.
