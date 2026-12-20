![AirYoke · 把安卓手机变成体感驾驶盘](docs/images/airyoke-cover.png)

**横握手机，左右倾斜控制横滚，前后倾斜控制俯仰。** 用拇指调整油门、方向舵、襟翼和刹车。AirYoke 通过蓝牙或 USB 连接 Windows 电脑，由 SimConnect 把操纵输入传给《微软模拟飞行 2020》。

## AirYoke 3.0 · 液态玻璃座舱

**[安卓 3.0 APK](https://github.com/Excape1024/AirYoke/releases/download/v3.0/AirYoke-v3.0.apk)　·　[Windows 2.3.5 便携桥接](https://github.com/Excape1024/AirYoke/releases/download/v3.0/AirYoke-v2.3.5-preview-Windows-x64.zip)　·　[校验清单](https://github.com/Excape1024/AirYoke/releases/download/v3.0/SHA256SUMS.txt)　·　[发布页与六张截图](https://github.com/Excape1024/AirYoke/releases/tag/v3.0)**

需要 **Android 13 或更高版本、Windows 10/11 x64 和 MSFS 2020**。3.0 手机端搭配 2.3.5 桥接，电脑包保留原文件名中的 `preview`。已安装该版桥接的用户只需更新手机。3.0 可覆盖升级液态玻璃 R5 系列，与 2.3 系列分开安装。

![AirYoke 3.0 翡翠绿深色座舱，FlyByWire A32NX](docs/images/v3.0/01-a32nx.png)

打开 **设置 → 外观主题**，可在浅色、深色、纯黑间切换，选择六款主题色，拖动滑杆预览玻璃透明度。按钮和滑块会随按压、拖动与松手改变形状。横屏布局会根据屏幕比例调整姿态球和控件大小，并避开挖孔与系统导航键。

| 玫瑰红 · 外观主题 | 经典蓝 · 操纵设置 |
| --- | --- |
| ![外观主题页，展示六种配色和透明度预览](docs/images/v3.0/02-theme.png) | ![操纵设置页，展示副翼曲线和灵敏度滑杆](docs/images/v3.0/03-controls.png) |

*截图由 3.0 座舱界面离线渲染，仪表读数使用演示数据。* [查看更多机型截图、安装与回退方法](更新说明-3.0.md)

**验证范围**　安卓调试版和发布版各通过 199 项单元测试，Windows 桥接通过内存自检。3.0 的真机触控、蓝牙和模拟器联调仍待验证。APK 使用调试签名，Windows 程序未做代码签名。

<details>
<summary><strong>旧版下载与回退</strong></summary>

退出当前手机应用和桥接后，选择同一行的两个文件。2.3 发布时沿用了实测安装包，手机上显示「AirYoke 2.3 测试版」。

| 版本 | 安卓手机 | Windows 电脑 |
| :--- | :--- | :--- |
| [**2.3 历史正式版**](https://github.com/Excape1024/AirYoke/releases/tag/v2.3) | [下载 APK](https://github.com/Excape1024/AirYoke/releases/download/v2.3/AirYoke-v2.3-preview.apk) | [便携 ZIP](https://github.com/Excape1024/AirYoke/releases/download/v2.3/AirYoke-v2.3-preview-Windows-x64.zip) |
| [**2.3.5 测试版 · A32NX**](https://github.com/Excape1024/AirYoke/releases/tag/v2.3.5-preview) | [下载 APK](https://github.com/Excape1024/AirYoke/releases/download/v2.3.5-preview/AirYoke-v2.3.5-preview.apk) | [便携 ZIP](https://github.com/Excape1024/AirYoke/releases/download/v2.3.5-preview/AirYoke-v2.3.5-preview-Windows-x64.zip) |
| [**2.2 预览版**](https://github.com/Excape1024/AirYoke/releases/tag/v2.2-preview) | [下载 APK](https://github.com/Excape1024/AirYoke/releases/download/v2.2-preview/AirYoke-v2.2-preview.apk) | [便携 ZIP](https://github.com/Excape1024/AirYoke/releases/download/v2.2-preview/AirYoke-v2.2-preview-Windows-x64.zip) |
| [**2.1 正式版**](https://github.com/Excape1024/AirYoke/releases/tag/v2.1) | [下载 APK](https://github.com/Excape1024/AirYoke/releases/download/v2.1/AirYoke-v2.1.apk) | [便携 ZIP](https://github.com/Excape1024/AirYoke/releases/download/v2.1/AirYoke-v2.0.1-portable-Windows-x64.zip) |

[2.3.5 安装与测试步骤](更新说明-2.3.5.md) · [2.3.5 文件校验](https://github.com/Excape1024/AirYoke/releases/download/v2.3.5-preview/SHA256SUMS.txt) · [2.3.5 源码](https://github.com/Excape1024/AirYoke/tree/v2.3.5-preview)

[2.3 安装与回退](更新说明-2.3.md) · [2.3 文件校验](https://github.com/Excape1024/AirYoke/releases/download/v2.3/SHA256SUMS.txt) · [版本规划](docs/版本规划.md) · [全部版本](https://github.com/Excape1024/AirYoke/releases)

</details>

## 机型与操纵

在机型列表选择「MSFS · F/A-18E」，即可使用 MSFS 2020 自带 Asobo 机模的专用面板。姿态球上方显示马赫数、迎角和过载，下方提供前轮转向和起落架控制。长按「设置」可分别调整方向舵与前轮的灵敏度。

- **自定义手感**　分别调整副翼和升降舵的灵敏度、死区与响应曲线，按机型和握姿保存。
- **通用固定翼**　用滑杆控制油门，拖动方向舵横杆控制地面转向。手机显示油门目标，实际杆位以座舱为准。第三方机型对标准指令的支持可能不同。
- **A320 专用模式**　支持 iniBuilds A320neo V2 和 FlyByWire A32NX 稳定版。可分别查看两根推力杆的位置与双发 N1，使用反推前需在机载平板（EFB）完成双轴校准。

## 第一次连接

1. **启动电脑桥接。** 如果正在用旧版，先从系统托盘退出。将 ZIP 完整解压到独立文件夹，运行对应版本目录中的 `AirYoke.Bridge.exe`，核对窗口左下角的版本号。
2. **安装手机 APK。** 在系统设置中配对手机和电脑，再打开 AirYoke，在「设置」中点击「连接」选择蓝牙电脑。也可以接上数据线，开启 USB 网络共享。
3. **检查连接。** 在电脑「诊断与记录」中开启空转诊断，确认能收到手机输入。空转模式不会操纵模拟器，检查完请切回正式模式。
4. **校准后再起飞。** 进入 MSFS 2020 的地面场景，在手机上选择对应机型，自然横握并点击「校准」。小幅倾斜手机，核对舵面方向，再检查刹车与油门。

<details>
<summary><strong>查看 Windows 桥接界面与连接排查</strong></summary>

![Windows 桥接总览，2.0 界面示例](docs/images/airyoke-v2-overview.png)

- 手机搜不到电脑时，检查系统蓝牙配对及电脑「连接与设置」中的蓝牙监听。
- 改用 USB 时，确认线缆能传输数据，且 Windows 已识别共享网络。也可按教程使用 ADB 连接。
- 桥接收到手机输入但座舱没有响应时，先退出空转诊断，再检查模拟器连接和机型选择。

[2.3 连接说明](更新说明-2.3.md#安装和回退) · [2.1 连接教程](https://github.com/Excape1024/AirYoke/blob/v2.1/docs/使用教程.md) · [2.2 连接教程](https://github.com/Excape1024/AirYoke/blob/v2.2-preview/docs/使用教程.md)

</details>

## 油门接管与断流保护

| 使用场景 | 保护机制 |
| :--- | :--- |
| 轻触通用模式油门 | 接管后先显示「待拖动」，上下拖动超过触摸阈值才输出 |
| 手机画面卡住或连接中断 | 体感数据超过 100 毫秒未更新时回中。触控数据超过 200 毫秒未更新时释放瞬时输入，停止持续写入正推 |
| 切换襟翼、减速板、预位或驻车 | 分别等待模拟器反馈，800 毫秒内未确认会提示重试 |
| 只用 USB | 可以直接选择有线连接或查看诊断，无需先授予蓝牙权限 |

「已写入」表示电脑已向 SimConnect 提交油门指令。请查看座舱确认飞机的实际响应。上表中的时间为保护阈值，不能用来推断操纵延迟。

[3.0 源码](https://github.com/Excape1024/AirYoke/tree/v3.0) · [早期版本规划](docs/版本规划.md) · [反馈问题](https://github.com/Excape1024/AirYoke/issues)

<details>
<summary><strong>版本历史、文件校验与开发文档</strong></summary>

- [2.2](更新说明-2.2.md) 增加油门防误触、指令确认和断流保护。[验证记录](docs/验证说明-2.2.md)
- [2.1](更新说明-2.1.md) 搭配 2.0.1 电脑桥接，固定横屏，保留体感采样与校准。[验证记录](docs/验证说明-2.1.md)
- [2.0.1](更新说明-2.0.1.md) 增加通用固定翼模式，按机型读取襟翼档位。
- [2.0](更新说明-2.0.md) 增加蓝牙连接、USB 回退和 Windows 图形桥接。
- [1.6](更新说明-1.6.md) 支持分轴调节和多套握持配置。[更早版本](https://github.com/Excape1024/AirYoke/releases)

APK 使用调试签名，Windows 程序未做代码签名。可下载 [2.2 SHA-256 清单](https://github.com/Excape1024/AirYoke/releases/download/v2.2-preview/AirYoke-v2.2-SHA256.txt) 或 [2.1 APK 与原版桥接清单](https://github.com/Excape1024/AirYoke/releases/download/v2.1/SHA256SUMS.txt)。2.1 **便携桥接**的 SHA-256 为 `c40052fa378da593db8625b04f801c693fb369b6b7c9df8c0906067a2e0e82fb`。

[2.3 协议与测试说明](更新说明-2.3.md#协议与开发) · [开发指南（环境配置与 2.2 协议）](docs/开发指南.md)

`app/` 为 Android 应用，`bridge/` 为 Windows 桥接，`checks/` 提供独立的桥接检查，`docs/` 收录教程和验证记录。`--reversetest`、`--controltest`、`--axistest` 会向模拟器发送操纵指令，仅限模拟器地面场景使用。

</details>

反馈问题时请附上双端版本、手机型号、机型、连接方式和复现步骤。分享日志前请移除个人信息。
