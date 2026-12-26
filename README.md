# Piaggio 停车地图修复（LSPosed）

适用于 Piaggio Android `it.piaggio.app` 的实验性模块，提供停车入口、地图纠偏和 Medley 150 Euro 5 的 MIA 蓝牙重连修复。

## 下载与安装

从 [v1.8 Release](https://github.com/leowood2000/piaggio-map-fix-lsposed/releases/tag/v1.8) 下载 APK。安装后在 LSPosed 启用“Piaggio 停车地图修复”，作用域仅选择 Piaggio（`it.piaggio.app`）。在停车且行程已结束时重启 Piaggio，让框架加载新模块。

升级前请核对签名。v1.8 与实测设备上的 1.7 使用同一证书。公开的 v1.5、v1.6 使用其他证书，升级时需先卸载旧的地图模块（`com.leowood.piaggiomapfix`），安装 v1.8 后重新勾选作用域。保留 Piaggio 主应用和数据。

## 日常使用

1. 首次使用按 Piaggio 的流程配对并成功连接一次。在手机上开启蓝牙与定位，允许 Piaggio 使用附近设备和位置权限。
2. 手机重启或手动划掉应用后，在车旁打开 Piaggio 首页。看到车辆服务通知后可以切到后台或锁屏，保留该任务。通常仪表点亮后会自动尝试连接。
3. 出发前看通知。出现 `Connected` 表示通信已建立，App 根据车机点火状态开始记录。若仍显示 `Disconnected`，先回到首页，必要时点击连接按钮。仅靠近停放中的车辆也可能连上，点火关闭时 App 会等待。

参见 [Piaggio 官方手册的 Connections after pairing](https://www.piaggio.com/gb_EN/app/manual/)。

首页卡片需要应用已有有效停车记录。`Find Me` 是车辆声光寻车，与最后停车位置地图不同。

## 实现

- Hook `DataManager.isChineseUser()`，在 Piaggio 进程返回 `false`。这是应用内判断，不会修改服务器账号国家；它可能影响应用内其他使用该判断的功能。
- Hook `FindMyBikeFragment.setupMap(LatLng)`，在大陆范围内将停车标记从 WGS-84 转为 GCJ-02；转换后的参数继续用于地图镜头。
- Hook `Location.getLatitude()/getLongitude()`，仅在调用栈包含 Google 地图或 Piaggio 停车地图页面时转换读数，用于手机蓝点及页面的定位取景。原始 Location 对象和持久化停车记录不被改写。
- 1.1：标记已添加的停车卡片，在 `HomeFragment.addWidgets()` 完成后检查；如记录有效且没有卡片，则调用应用自带方法补回入口，防止重复添加。

地图纠偏代码改编自 [xiaomi-tag-find-hub-lsposed](https://github.com/leowood2000/xiaomi-tag-find-hub-lsposed) 的 `FindHubMapHook.java`，保留大陆区域判断和 WGS-84 → GCJ-02 算法。源码中仍保留参考项目的 Find Hub 专用 Hook 探测，在 Piaggio 中找不到相应类属于预期日志；实际停车标记 Hook 在 `PiaggioHook.java` 中。

## 当前版本与实机验证

当前版本 **1.8 / versionCode 10**。1.5 于 2026-12-06 经用户确认，Piaggio 1.12.6 的首页停车入口、点入后的停车地图定位、划掉退出均正常。

### 1.8 自动重连与耗电

实测组合为 Redmi K80、Android 15、HyperOS 2、Piaggio 1.12.7 和 Medley 150 Euro 5。PMP3 是 App 连接这台车的 MIA 通信模块时使用的协议实现。

- 旧版诊断中，多次连接超时后只看到 `disconnect()`，缺少相应的 `close()`。随后出现成批的 `0x101`，重启 App 后恢复。客户端资源累积是待验证的原因，错误码本身只能说明通用失败。
- Piaggio 1.12.7 的 SDK 在连接约 15 秒超时后调用断开。模块再等待 1.2 秒，给正常断开回调留出清理时间。若超时对象仍需清理，模块核对对象和连接状态，再释放旧客户端，并忽略该对象迟到的连接与服务发现回调。
- 原车机服务收到已配对 PMP3 的经典蓝牙上线事件，且初次扫描未找到车、连接器空闲、绑定车辆匹配时，调用 App 自带的扫描流程。按已保存的 BLE 地址过滤，沿用 10 秒上限，每 60 秒最多补扫一次。冷却期结束后仍需新的上线事件。
- 移除 1.6–1.7 的详细行程日志和逐次蓝牙状态查询。恢复逻辑由蓝牙事件触发。一次补扫会短暂用电，实际影响随车机上线次数、信号和 App 自身重试变化。
- 实机验证了覆盖升级、LSPosed 加载、首页和车辆连接。一次约 7 分钟的观察中，系统记录了 1 次扫描，耗时 494 毫秒，进程经历断开后成功重连。当时点火关闭。模拟测试覆盖超时回收、已恢复连接保护、手动断开、配对和重扫限频。长时间待机后点火起录、全天耗电和故障复发率仍需实车验证。

测试设备型号 24122RKC7C，Root + LSPosed。适配依赖应用内部类和方法；其他版本需要独立验证。模块只对大陆范围坐标做转换。关闭模块后强制停止并重开应用可撤销运行时 Hook。

## 1.3 首次启动退出修复

无地图、地区或卡片 Hook 的诊断版同样复现退出，日志确认如下链路：HyperOS 以 `SwipeUpClean` 杀死旧进程，安排车辆服务重启；新进程收到遗留 `VehicleService.onTaskRemoved()`，原应用调用 `Process.killProcess()` 杀掉自身，形成第一次打开退出、第二次正常的现象。

1.2 曾统一拦截该回调内的自杀调用，现已撤销。1.3 在 `onTaskRemoved()` 检查应用当前任务：已有存活的 Piaggio 任务时忽略过期回调；没有存活任务时完整执行原清理与退出逻辑。日志同时确认“ignored stale task removal”和“original task removal and self-kill allowed”两条分支。没有全局屏蔽 `killProcess()`，正常划掉仍保留原退出行为。

## 旅程地图修复与验证

1.5 同时覆盖“您的旅程”概览 `TripFragment.drawMapPolyline()` 和“查看详情”页 `TripDetailFragment.drawMapPolyline()`，逐点转换显示用轨迹，并重建相机边界。详情页 `moveMapMarker()` 同步转换标记位置，调用完成后恢复传入选项的位置，避免复用时重复转换。轨迹持久化数据不改写，保留折线颜色、宽度等样式。

1.4 仅覆盖详情页，遗漏概览页，用户看到的轨迹因此没有变化；1.5 补齐概览入口。实机日志确认概览、详情均执行转换（测试旅程各 182 个点），用户于 2026-12-06 确认轨迹正常。此处描述的点数仅用于说明验证规模，仓库不包含原始轨迹、坐标或手机日志。

## 单独使用英文

应用当前没有找到独立的语言开关，可通过 Android 的按应用语言设置为英文，无需修改手机系统语言。此项是系统设置，不是模块内硬编码。

```powershell
C:\adb\adb.exe shell cmd locale set-app-locales it.piaggio.app --user 0 --locales en
C:\adb\adb.exe shell am force-stop it.piaggio.app
C:\adb\adb.exe shell am start -n it.piaggio.app/com.piaggio.bike.ui.splash.SplashActivity
```

恢复跟随系统：

```powershell
C:\adb\adb.exe shell cmd locale set-app-locales it.piaggio.app --user 0
```

2026-12-06 已在测试设备执行英文设置并重启，界面确认显示 Home、Vehicles、Statistics、Profile、Menu。该设置不会随模块 APK 分发给其他用户，需要在各自设备设置。

## 历史版本的行程断连诊断（仅 1.6–1.7）

只读观察车辆连接和行程生命周期，不改变断连、点火或切段行为。记录车辆连接/断连、PMP3 连接与认证超时、点火状态，以及实际行程开始和结束。每条事件同时写入 LSPosed 日志和 Piaggio 私有目录中的 `files/piaggio-trip-diagnostics.log`；单文件超过 128 KiB 时轮换为 `.old.log`，最多保留两份。

1.7 针对 Piaggio 1.12.6 实际使用的 `com.hella.pmp3lib.BLE$17` 增加底层诊断：

- `gatt.state`：记录 `onConnectionStateChange()` 的原始十进制/十六进制 `status`、`newState` 及匿名 GATT 会话 ID；不凭状态码单独推断用户熄火。
- `ble.connected`、`ble.disconnected`、`ble.connection-timeout`：记录 BLE 连接会话号、重试次数及是否处于连接中。
- `gatt.disconnect`、`gatt.close`：记录 Piaggio/Hella 调用栈，区分应用主动调用与底层断开后的清理。
- 所有诊断行新增开机累计毫秒 `elapsedMs` 和线程名，便于判断冻结、延迟回调及事件顺序。

每条日志包含时间、进程号、屏幕交互状态、蓝牙开关状态和 GATT 连接数量。不会记录位置、VIN、蓝牙 MAC 或车辆数据帧。没有定时轮询、额外定位、蓝牙扫描或 WakeLock，也没有挂钩高频 `onDataReceived`。

Root 设备可用以下命令读取：

```powershell
C:\adb\adb.exe shell su -c "cat /data/user/0/it.piaggio.app/files/piaggio-trip-diagnostics.log"
```

### 2026-12-22 排查归档

[Medley 150 Euro 5：BLE 行程分段与 HID Host 运行时注册排查](docs/diagnostics/2026-12-22-ble-trip-split-hid.md)

记录了从 `0x08` 分段追到车机经典 HID 重连的完整证据链。已排除启停开关、配对错误、输入设备策略、蓝牙重启、小米快连和强杀 App；本次高置信根因是 PMP3 未进入 `HidHostService` 运行时设备表，系统对车机主动入站 HID 直接拆除，随后 HID 周期伴随约 2.9 秒 BLE 停顿并触发 3 秒监督超时。文档也说明了为什么重新开启一次“输入设备”能建立运行时条目并刷新 HID 配置、冷启动验证结果以及下次复发时的采集与判定顺序；由于未保留操作前的配置文件快照，文档不把“磁盘原本缺少 HID 字段”写成已证实结论。

## 版本记录

- 1.8 增加超时客户端清理和已绑定车辆的事件触发补扫，精简蓝牙日志。
- 1.7：新增 GATT 原始状态、BLE 会话/重试状态及断连调用来源诊断；只观察，不改变连接和行程行为。
- 1.6：新增低频车辆断连、点火状态和行程生命周期诊断，本地滚动日志不包含位置或车辆标识。
- 1.5：补齐旅程概览地图，概览与详情纠偏均记录执行，用户确认正常。
- 1.4：新增旅程详情轨迹、标记及取景范围纠偏，但遗漏概览页。

- 1.3：修正过期任务移除回调导致的新进程退出；用户确认退出、入口和地图正常。
- 1.2：临时拦截回调内自杀，已由 1.3 取代。
- 1.1：首页刷新后补回停车入口。
- 1.0：地区判断与停车地图坐标纠偏。

## 构建

### Gradle

需要 JDK 17、Android SDK Platform 34、Gradle 8.9，配置 `ANDROID_HOME` 或本地 `local.properties`。本仓库不包含 Gradle wrapper。

```shell
gradle assembleDebug
```

输出在 `app/build/outputs/apk/debug/`。Gradle 配置版本为 1.8 / 10。

### 发布 APK 的构建方式

1.8 使用 JDK 11 和 Android Build Tools 34.0.0 手动编译（javac → jar → d8 → aapt → jar 注入 classes.dex → apksigner），对应 `build-manual.ps1`。脚本需要外部 Xposed API 82 JAR 和私有签名文件。测试机上的 1.7 与 1.8 使用同一证书。其他构建请先核对证书。

## 文件

- `app/src/main/java/.../Pmp3Recovery.java` 负责蓝牙连接超时清理和车机上线补扫。
- `app/src/main/java/.../PiaggioHook.java`：Piaggio 入口、区域判断与卡片补回。
- `app/src/main/java/.../FindHubMapHook.java`：参考项目地图纠偏实现及大陆范围保护。
- `app/src/main/assets/xposed_init`：LSPosed 模块入口。

本仓库不包含 Piaggio 原始 APK、反编译代码、手机数据或签名私钥。未附加新的开源许可；参考代码的使用权以原项目授权为准。

手动构建示例（PowerShell，设置 JAVA_HOME、ANDROID_HOME 和 PIAGGIO_KEYSTORE_PASSWORD）：

```powershell
./build-manual.ps1 -XposedJar C:/deps/api-82.jar -Keystore C:/private/signing.jks
```




> AI生成
