![AirYoke · 把安卓手机变成体感驾驶盘](docs/images/airyoke-cover.png)

**横握手机，左右倾斜控制横滚，前后倾斜控制俯仰。** 用拇指调整油门、方向舵、襟翼和刹车。AirYoke 通过蓝牙或 USB 连接 Windows 电脑，由 SimConnect 把操纵输入传给《微软模拟飞行 2020》。

## 下载 AirYoke

需要 **Android 13 或更高版本**、**Windows 10/11 x64** 和 **MSFS 2020**。请下载同一行的两个文件。

| 版本 | 安卓手机 | Windows 电脑 |
| :--- | :--- | :--- |
| [**2.2 预览版**](https://github.com/Excape1024/AirYoke/releases/tag/v2.2-preview) | [下载 APK](https://github.com/Excape1024/AirYoke/releases/download/v2.2-preview/AirYoke-v2.2-preview.apk) | [便携 ZIP](https://github.com/Excape1024/AirYoke/releases/download/v2.2-preview/AirYoke-v2.2-preview-Windows-x64.zip) |
| [**2.1 正式版**](https://github.com/Excape1024/AirYoke/releases/tag/v2.1) | [下载 APK](https://github.com/Excape1024/AirYoke/releases/download/v2.1/AirYoke-v2.1.apk) | [便携 ZIP](https://github.com/Excape1024/AirYoke/releases/download/v2.1/AirYoke-v2.0.1-portable-Windows-x64.zip) |

**首次使用建议选 2.1**，它配套的电脑桥接版本为 2.0.1。想试用油门防误触和断流保护，选 **2.2**。预览版可与正式版共存，尚待真机与模拟器联调。

[2.2 安装与回退](https://github.com/Excape1024/AirYoke/blob/v2.2-preview/更新说明-2.2.md) · [2.1 使用教程](docs/使用教程.md) · [全部版本](https://github.com/Excape1024/AirYoke/releases)

## 手机上的驾驶舱

![S25 Ultra 上的 AirYoke 2.1 通用模式，未连接模拟器](docs/images/airyoke-phone-2.1.png)

*实机截图 · Galaxy S25 Ultra · 2.1 通用模式，尚未连接模拟器*

- **自定义手感**　分别调整副翼和升降舵的灵敏度、死区与响应曲线，按机型和握姿保存。
- **通用固定翼**　用滑杆控制油门，拖动方向舵横杆控制地面转向。手机显示油门目标，实际杆位以座舱为准。第三方机型对标准指令的支持可能不同。
- **A320 专用模式**　支持 iniBuilds A320neo V2 和 FlyByWire A32NX 稳定版。可分别查看两根推力杆的位置与双发 N1，使用反推前需在机载平板（EFB）完成双轴校准。

## 第一次连接

1. **启动电脑桥接。** 将 ZIP 完整解压到独立文件夹，运行 `AirYoke.Bridge.exe`。如果正在用旧版，先从系统托盘退出。
2. **安装手机 APK。** 在系统设置中配对手机和电脑，再打开 AirYoke，点击「连接」选择蓝牙电脑。也可以接上数据线，开启 USB 网络共享。
3. **检查连接。** 在电脑「诊断与记录」中开启空转诊断，确认能收到手机输入。空转模式不会操纵模拟器，检查完请切回正式模式。
4. **校准后再起飞。** 进入 MSFS 2020 的地面场景，在手机上选择对应机型，自然横握并点击「校准」。小幅倾斜手机，核对舵面方向，再检查刹车与油门。

<details>
<summary><strong>查看 Windows 桥接界面与连接排查</strong></summary>

![Windows 桥接总览，2.0 界面示例](docs/images/airyoke-v2-overview.png)

- 手机搜不到电脑时，检查系统蓝牙配对及电脑「连接与设置」中的蓝牙监听。
- 改用 USB 时，确认线缆能传输数据，且 Windows 已识别共享网络。也可按教程使用 ADB 连接。
- 桥接收到手机输入但座舱没有响应时，先退出空转诊断，再检查模拟器连接和机型选择。

[2.1 连接教程](docs/使用教程.md) · [2.2 连接教程](https://github.com/Excape1024/AirYoke/blob/v2.2-preview/docs/使用教程.md)

</details>

## 2.2 有哪些变化？

| 使用场景 | 预览版表现 |
| :--- | :--- |
| 轻触通用模式油门 | 接管后先显示「待拖动」，上下拖动超过触摸阈值才输出 |
| 手机画面卡住或连接中断 | 体感数据超过 100 毫秒未更新时回中。触控数据超过 200 毫秒未更新时释放瞬时输入，停止持续写入正推 |
| 切换襟翼、减速板、预位或驻车 | 分别等待模拟器反馈，800 毫秒内未确认会提示重试 |
| 只用 USB | 可以直接选择有线连接或查看诊断，无需先授予蓝牙权限 |

「已写入」表示电脑已向 SimConnect 提交油门指令。请查看座舱确认飞机的实际响应。上表中的时间为保护阈值，不能用来推断操纵延迟。

[查看 2.2 源码](https://github.com/Excape1024/AirYoke/tree/preview/2.2) · [测试记录与待验项目](https://github.com/Excape1024/AirYoke/blob/v2.2-preview/docs/验证说明-2.2.md) · [反馈问题](https://github.com/Excape1024/AirYoke/issues)

<details>
<summary><strong>版本历史、文件校验与开发文档</strong></summary>

- [2.1](更新说明-2.1.md) 固定横屏，保留体感采样与校准。[验证记录](docs/验证说明-2.1.md)
- [2.0.1](更新说明-2.0.1.md) 增加通用固定翼模式，按机型读取襟翼档位。
- [2.0](更新说明-2.0.md) 增加蓝牙连接、USB 回退和 Windows 图形桥接。
- [1.6](更新说明-1.6.md) 支持分轴调节和多套握持配置。[更早版本](https://github.com/Excape1024/AirYoke/releases)

APK 使用调试签名，Windows 程序未做代码签名。可下载 [2.2 SHA-256 清单](https://github.com/Excape1024/AirYoke/releases/download/v2.2-preview/AirYoke-v2.2-SHA256.txt) 或 [2.1 APK 与原版桥接清单](https://github.com/Excape1024/AirYoke/releases/download/v2.1/SHA256SUMS.txt)。2.1 **便携桥接**的 SHA-256 为 `c40052fa378da593db8625b04f801c693fb369b6b7c9df8c0906067a2e0e82fb`。

[主分支开发指南](docs/开发指南.md) · [2.2 开发指南](https://github.com/Excape1024/AirYoke/blob/v2.2-preview/docs/开发指南.md)

`app/` 为 Android 应用，`bridge/` 为 Windows 桥接，`docs/` 收录教程和验证记录。`--reversetest`、`--controltest`、`--axistest` 会向模拟器发送操纵指令，仅限模拟器地面场景使用。

</details>

反馈问题时请附上双端版本、手机型号、机型、连接方式和复现步骤。分享日志前请移除个人信息。
