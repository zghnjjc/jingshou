# 净手（JingShu）

基于 Android 无障碍服务的开屏广告跳过与弹窗关闭应用。当前版本为 **0.1.0**，最低支持 Android 8 / API 26，`compileSdk` 与 `targetSdk` 为 36，使用 Java 17。

## 功能与使用

- 开屏跳过和弹窗关闭均经过节点语义、可见性、尺寸、独立广告证据及点击安全检查。随 APK 内置两条通用兜底规则（`global_splash_skip_v1`、`global_popup_close_v1`），不提供规则导入或订阅。
- 设置页可分别开关「开屏广告自动跳过」、「弹窗广告自动关闭」和「操作提示」。
- 广告点击保留下载诱导与危险控件语义检查，避免误点系统界面、安装器或下载/支付按钮。
- 防护需要在系统设置中开启净手无障碍服务。通知权限决定守护通知能否显示；无障碍服务已连接且至少一项核心功能开启时，才会显示常驻守护通知。
- 设备自检卡支持跳转系统无障碍设置、通知授权、电池优化白名单与自启动应用详情页；覆盖安装后建议核对无障碍服务绑定、通知权限、自启动与电池优化状态。
- 「战绩」页按应用统计操作派发次数与复核时目标消失次数，数据仅保存在本机。
- 应用不申请联网权限，规则、偏好、统计与诊断均仅保存在本机。

## 项目结构

```text
app/src/main/java/com/jingshu/adguard/
├── data/            内置规则、Room 数据库、DataStore 偏好与本机诊断
├── engine/          事件过滤、规则引擎、节点查找与点击安全策略
├── service/         无障碍服务、前台守护服务与广告会话状态
├── ui/              设置页、战绩页与设备自检
└── util/            应用名称缓存、日期窗口与单调时钟工具
```

## 构建与测试

工具链为 Gradle 8.11.1 / AGP 8.10.1 / Build Tools 36.0.0。在 Windows 上建议将项目放在纯 ASCII 路径下，避免单元测试进程的路径兼容问题。

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:assembleLocalTest
.\gradlew.bat :app:testDebugUnitTest :app:testReleaseUnitTest
.\gradlew.bat :app:lintDebug :app:lintRelease
.\gradlew.bat :app:connectedDebugAndroidTest
```

> 说明：`connectedDebugAndroidTest` 需要已连接的 Android 测试设备或模拟器。

## 发布与签名

正式 `release` 构建要求提供有效的签名配置；若缺少 `keystore.properties`、密钥文件、有效私钥别名，或使用了 Android debug 密钥，构建校验会直接失败。
本地压缩自测可使用 `localTest` 构建类型（应用名「净手（本地自测）」、包名 `com.jingshu.adguard.localtest`，使用 debug 签名，可与正式版并存）。

生成发布密钥示例：

```powershell
keytool -genkeypair -v -keystore jingshou-release.jks -alias jingshou -keyalg RSA -keysize 2048 -validity 10000
```

在项目根目录创建已被 Git 忽略的 `keystore.properties`：

```properties
storeFile=jingshou-release.jks
storePassword=你的密码
keyAlias=jingshou
keyPassword=你的密码
```

配置完成后执行 `.\gradlew.bat :app:assembleRelease`。
正式产物位于 `app/build/outputs/apk/release/app-release.apk`，本地自测产物位于 `app/build/outputs/apk/localTest/app-localTest.apk`。

## 边界说明

- 默认仅包含两条通用兜底规则，不包含按应用定制的适配规则库。
- 采用安全优先策略：缺少独立广告证据、附近存在下载诱导或界面节点树遍历不完整时，会主动放弃自动操作。
- 对于完全无文本/描述/资源 ID 标签的控件，暂不支持图像识别补救。

## 许可证

Copyright (C) 2026 zghnjjc。

本项目源码采用 [GNU GPL v3.0](LICENSE)（`GPL-3.0-only`）许可，第三方依赖保留各自许可证。
