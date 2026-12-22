# Piaggio Medley 150 Euro 5：BLE 行程分段与 HID Host 运行时注册排查

- 排查日期：2026-12-22
- 环境：Redmi K80 Pro（24122RKC7C）、HyperOS 2／Android 15、Piaggio App 1.12.6、本模块 1.7
- 车辆：Piaggio Medley 150 Euro 5，双模车机（PMP3）
- 结论：中午的行程分段不是启停开关、配对错误、手机信号弱或小米快连造成的。直接触发链是 **Android HID Host 没有在运行时设备表登记 PMP3，对车机主动发起的经典 HID 连接直接拆除；HID 重连周期伴随 BLE 通知停顿约 2.9 秒，逼近 3 秒监督超时，超时后 App 无宽限地结束当前行程**。

本记录只保留时间、状态机和协议行为，不包含原始轨迹、坐标、手机 IP、完整蓝牙地址、链路密钥或原始抓包文件。

## 现象

骑行中 App 把一次连续骑行保存成两段或三段，没有操作 Start & Stop。分段时 App 日志均在 GATT 回调收到 `status=0x08`（Connection Timeout），随后很快执行 `trip.finish`；重连后先收到一次 `ignition=false`，再收到 `ignition=true`，开始新行程。

2026-12-22 当天至少出现五次骑行中的异常断连，断连到下一段开始约 8.8～14 秒：

| 断连时间 | 最后车机数据到 `0x08` | 当时的经典蓝牙／HID | 到下一段开始 |
|---|---:|---|---:|
| 07:59:49 | 当时尚未启用 HCI 抓包 | LSPosed 与 App 日志已确认 `0x08` | 9.0 秒 |
| 11:51:00.829 | 3.002 秒 | 前一个 HID 周期正常结束；BLE 仍超时 | 8.8 秒 |
| 11:58:17.115 | 约 4.0 秒（最后一条入站 ACL 含异常拼接帧） | 车机发起 HID 后协商停住 | 13.0 秒 |
| 12:56:47.208 | 4.251 秒 | HID `PSM 0x11/0x13` 进入后手机发出拆除 | 14.0 秒 |
| 12:57:59.835 | 3.973 秒 | HID 刚开始协商，手机尚未发拆除请求即停 | 11.4 秒 |

## 关键测量

### 1. HID 周期与 BLE 停顿

以 12:53:35～13:03:08 这一趟为例：

- 车机发起 88 次经典蓝牙 HID 建连（成功完成 HID 配置的平均存活时间约 0.25～0.4 秒）。
- 同一 BLE 句柄的行程通知出现 86 次 1 秒以上间隔，其中 78 次落在 2.89～2.99 秒，中位数 2.932 秒。
- 骑行时车机协商的 BLE 参数为连接间隔 20 ms、延迟 0、监督超时 3 秒；空闲时切换到 140 ms／5 秒。
- 多数约 2.93 秒的停顿在超时前恢复，表现为车况缺口；少数超过 3 秒就由控制器上报 `0x08`，App 随即结束行程。

这里的“BLE 停顿”指主机收到的行程通知间隔，不等同于空中完全没有链路层包。真正超时的事件前，入站主机数据静默达到 3.002～4.251 秒，并收到 GATT `0x08`。

### 2. 两种 HID 会话的差别

逐包对比“反复重连”和“持续连接”：

- 反复模式：车机发起 `PSM 0x11`、`PSM 0x13`；手机完成两条通道配置后，主动发送两条 L2CAP Disconnect Request，再发 HCI Disconnect，HID 只存活约 0.25～0.4 秒，随后周期性重复。
- 持续模式：14:12:10 建立的 HID 会话维持 152.25 秒，手机没有发送 L2CAP Disconnect 或 HCI Disconnect，直到关钥匙。

因此“拆除”的发起方是手机系统侧，不是车机。

### 3. HID Host 运行时设备表

- 输入设备策略当时显示允许，`HID_HOST=100`。
- 13:28:21 抓取的 `dumpsys bluetooth_manager`（中午行程已结束、第一次关闭输入设备之前）显示：

  ```text
  Profile: HidHostService
    mTargetDevice: null
    mInputDevices:
  ```

- 蓝牙适配器自 10:07 开启后没有重启，因此不是服务重启临时清空。
- 正常关钥匙断开后，设备条目仍会保留在表中（14:24 的快照中 PMP3 仍在表内，只是连接状态为 0）。所以 13:28 的空表表示 PMP3 当时从未登记到 HID Host 运行时表，而不是“连接后又被正常清理”。
- 14:12:06，输入设备策略从 0 改回 100；系统调用 `connect()` 主动建连，PMP3 才加入 `mInputDevices`。
- 14:12:10～14:14:42 HID 保持连接，BLE 通知停顿消失。
- 14:41 手机蓝牙重新启动后，PMP3 再次自动载入 `mInputDevices`，状态 `2`（CONNECTED）；14:41:29 建立的 HID 连接持续到 14:44 采样结束仍未断开。BLE 在 14:41:24～14:44:01 收到 1677 条通知，最大间隔 1.027 秒，0 次 2.5 秒以上停顿，没有 `0x08` 或新分段。

注意：Android `BluetoothProfile` 中 `0=DISCONNECTED`、`1=CONNECTING`、`2=CONNECTED`、`3=DISCONNECTING`，不要把 `2` 误读为断开。

## 根因解释

Android 15 同源 `HidHostService` 维护一个进程内 `mInputDevices` 表。连接策略 `100` 只表示“允许”，不保证该设备已有运行时 `InputDevice` 条目。对车机主动发起、手机未主动通过 `connect()` 登记过的入站 HID，代码会按未知／不接受状态拆除连接；策略文件已允许并不能绕过这一步。

源码参考（Android 15.0.0_r1）：

- [`HidHostService`](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-15.0.0_r1/android/app/src/com/android/bluetooth/hid/HidHostService.java)：`handleMessageConnectStateChanged()` 对未知输入设备调用 `nativeDisconnect()`；`setConnectionPolicy(ALLOWED)` 会调用 `connect(device)`。
- [`btif_hh.cc`](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-15.0.0_r1/system/btif/src/btif_hh.cc)：入站连接检查运行时设备状态；成功取得 HID 描述符后写入持久化记录。
- [`btif_profile_storage.cc`](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-15.0.0_r1/system/btif/src/btif_profile_storage.cc)：HID Host 启动时从 `bt_config.conf` 载入已保存的 HID 设备。

本机持久化配置在 14:12:49 更新，包含 `HidDbVersion=1`、`HidAttrMask`、`HidSubClass=128`、HID 描述符和 `HidReConnectAllowed=1`；当前（16:17）复查时这些字段仍在。

证据边界：排查中没有保存 14:12 之前的 `bt_config.conf` 快照，因此**不能断言以前磁盘上一定没有这段 HID 记录**。可能存在两种情况：原来磁盘缺少记录，成功连接后写入；或磁盘原本已有记录，但启动／入站时没有载入运行时表。能够确定的是，一次成功的手机主动 HID 连接建立了运行时条目，并将 HID 信息写入或刷新到配置；之后重启蓝牙即可自动载入。

完整影响链：

1. PMP3 的 Android 配对、BLE GATT 和加密都正常，但 HID Host 运行时表缺少 PMP3。
2. 车机约每 6 秒发起一次经典 HID；手机系统在配置完两条 HID 通道后主动拆除。
3. 该周期与 BLE 行程通知约 2.9 秒的停顿重合；当停顿超过 3 秒监督超时，Android 上报 GATT `0x08`。
4. Piaggio App 在断连回调后几十毫秒内结束并保存当前行程，没有重连宽限。
5. 重连后 App 先收到 `ignition=false`，数秒后收到 `ignition=true`，开始新行程，最终表现为两段或三段。

归因置信度：运行时注册缺失这一层为高。运行时设备表为空、HCI 拆除方向、策略值、重新开启后持续连接以及蓝牙重启后的自动载入，彼此一致；但未保留中午 Java 层 `logcat`，无法逐字证明具体 `nativeDisconnect` 调用点或更早的载入失败点。又因缺少 14:12 前的 `bt_config.conf` 快照，无法区分“磁盘最初缺少 HID 字段”与“磁盘已有字段但运行时未登记”。可以排除的是“连接后正常断开并从运行时表清理”，因为后续普通断开后条目仍保留。

## 已排除或只算次生因素

| 假设 | 实测结果 | 结论 |
|---|---|---|
| 骑行中操作 Start & Stop | 多次分段前未拨动开关；异常时仍有车速和转速 | 非触发条件 |
| 配对错误／本该只配 BLE | PMP3 为正常双模配对；经典蓝牙认证、BLE 加密和行程均正常 | 非根因；不要因排查解除配对 |
| 蓝牙信号弱 | 断连前后手机控制器信号读数强；历史轨迹多次经过同一位置 | 非持续弱信号；不能排除瞬时干扰，但无法解释固定 HID 周期 |
| HCI 过滤抓包导致 | 开启 HCI 抓包前的 07:59 已有同型断连 | 非原因 |
| 设备类型“耳机”选错 | 系统元数据 `device_type=null`，未发现手动改错证据 | 保持耳机即可 |
| 关闭“输入设备” | 策略变为 0 后车机仍发起 HID；约 90 秒内仍有 14 次建连和 8 次 2.5 秒以上停顿 | 不阻止车机入站，不是修复；还会失去输入功能 |
| 开关手机蓝牙 | 14:05 关闭会立即结束当前行程；重启后约 90 秒仍有 14 次 HID、12 次 2.5 秒以上停顿 | 会切段，不解决根因 |
| 小米快连 | 14:10:23 系统日志确认快连关闭为 0；之后约 5 分钟仍有 17 次 HID、17 组 HID 请求和 1 次 `0x08` | 不是根因 |
| 强杀／重开 Piaggio App | 中午 11:51、11:58、12:56、12:57 多次异常均在同一个 App PID 内；HID 在 App 断连前已开始被拆 | 不是系统 HID 拆除原因；但强杀本身会丢 BLE 连接和当前行程 |
| 重新配对 | 认证和密钥使用成功，无配对损坏证据；重配不改变 HID 运行时登记和 3 秒监督超时 | 收益很低，不建议反复重配 |

## 处置与验证

### 已执行的修复

车钥匙 ON、车机在线时，把手机蓝牙设置中 PMP3 的“输入设备”关闭后再开启一次。

关键不是把策略数值改成 100，而是“重新开启”会触发手机主动 HID `connect()`，创建运行时 `InputDevice` 条目。关闭方向相反，不会创建条目。

验证标准：

- `HidHostService.mInputDevices` 出现 PMP3，HID 状态为 2。
- HID 不再每约 6 秒重建，能持续保持到关钥匙。
- BLE 通知不再出现接近 2.9～3 秒的周期停顿，也不出现 `0x08`。
- 关钥匙结束行程后，再冷启动手机蓝牙并重新连车，以上状态仍成立。

2026-12-22 14:41 的蓝牙重启验证已通过。仍建议完成一整趟正常骑行作为最终确认。

### 以后复发时

1. 先确认“输入设备”仍开启、配对未丢失、HID 策略为 100。
2. 在车钥匙 ON、车机在线且车辆静止时，仅把 PMP3 的“输入设备”关闭再开启一次；不要开关手机蓝牙，不要取消配对，不要强杀 App。
3. 用 `dumpsys bluetooth_manager` 查 `HidHostService.mInputDevices`，用 HCI 查 HID 是否变成长连接、BLE 通知间隔是否恢复。
4. 若重启蓝牙后仍反复拆除，需要做系统蓝牙层自愈：在 `com.android.bluetooth` 进程内，当 PMP3 入站或蓝牙启动完成时自动补建 `InputDevice` 条目／触发一次本机主动 HID 连接。该方案尚未实现，不应冒充当前 1.7 的功能。

App 层仍可额外增加约 20 秒的断连宽限，作为防分段保险：短暂 `0x08` 暂不结算，保留当前行程，忽略重连后的瞬时 `ignition=false`；正常关钥匙立即结束。它只防止行程被切段，不修复 HID 或 BLE 丢包，优先级低于维持 HID 长连接。

## 下次排查采集清单

### 需要的材料

1. App 诊断日志：`/data/user/0/it.piaggio.app/files/piaggio-trip-diagnostics.log`。保留 `.old.log`（如存在），不导出数据库或轨迹。
2. 蓝牙系统状态：`adb shell dumpsys bluetooth_manager`，重点看：

   - PMP3 的 `profile connection policy` 中 `HEADSET` 与 `HID_HOST`
   - `HID_HOST connection policy changed` 历史
   - `Profile: HidHostService` 下 `mTargetDevice` 和 `mInputDevices`
   - 连接状态：0 断开、2 已连接

3. 最新过滤 HCI：`/data/misc/bluetooth/logs/btsnoop_hci_*.log.filtered`。只取复现时段附近，不把原始抓包提交到仓库。
4. 记录车辆是否静止、车钥匙状态、是否开关过蓝牙、是否强杀 App；不要记录位置或账号信息。

### 判定顺序

1. App 是否以 `gatt.state status=0x08` 结束当前段？若是，继续查 HCI，不要先归因于启停。
2. HCI 中车机是否发起经典 HID（`PSM 0x11`／`0x13`）？手机是否发送 L2CAP 或 HCI Disconnect？
3. 对比 HID 会话时长：反复模式约 0.25～0.4 秒；持续模式应一直到关钥匙。
4. 统计同一 BLE 句柄的 `ATT Handle Value Notification` 间隔，找 2.5～3.2 秒聚集；超过 3 秒后是否出现 `HCI Disconnection Complete reason=0x08`。
5. 若 HID 策略已为 100 但 `mInputDevices` 为空、或设备在表内但 HID 仍周期性重建，记录此时状态；不要仅凭“输入设备开关是开的”排除 HID 注册问题。
6. 区分 `0x85`／`0x93` 等连接建立失败与已经连上后的 `0x08`；车机关闭后反复重连失败属于不同阶段。

## 关键结论

- **不能用“配对正确 + 输入设备已开启”直接排除 HID 根因。** 策略、配对数据库和 HID Host 运行时设备表是三套状态。
- **关闭“输入设备”不是修复。** 它会失去输入功能，而且不阻止车机入站 HID。
- **开关手机蓝牙不是修复。** 它会主动结束当前行程，并重置所有蓝牙状态。
- **重新开启“输入设备”之所以有效，是因为触发了手机主动连接并补建运行时条目。**
- 对本次车辆，先保证 HID 长连接；BLE 通知停顿随之消失，App 行程自然不再被切段。
- 若未来记录再次丢失或系统升级后启动加载仍有竞态，再考虑系统蓝牙层自动补建；App 断连宽限只作后备。