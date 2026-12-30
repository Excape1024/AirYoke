![AirYoke 3.0 · 把手机变成你的体感驾驶盘，支持 Android 13+、Windows x64 和 MSFS 2020](docs/media/hero.jpg)

[English](docs/English.md) · [安装](#快速开始) · [看视频](#飞行与座舱演示) · [排查](docs/使用教程.md#连接排查) · [反馈](https://github.com/Excape1024/AirYoke/issues/new/choose)

**横握手机，左右倾斜控制横滚，前后倾斜控制俯仰。** 拇指操作油门、方向舵和刹车。Windows 桥接把操纵指令送到模拟器，再把仪表读数传回手机。

需要 **Android 13+**、**Windows 10/11 x64** 和 **MSFS 2020**。

## 下载

**初次使用推荐 3.0**，请下载同一行的两个包。想试双链路热备和着陆复盘，选 [4.0 RC2](#双链路热备与着陆复盘)。

| 版本 | 手机 | 桥接 | 校验 |
| --- | --- | --- | --- |
| [**3.0<br>正式版**](https://github.com/Excape1024/AirYoke/releases/tag/v3.0) | [3.0 APK](https://github.com/Excape1024/AirYoke/releases/download/v3.0/AirYoke-v3.0.apk) | [2.3.5 ZIP](https://github.com/Excape1024/AirYoke/releases/download/v3.0/AirYoke-v2.3.5-preview-Windows-x64.zip) | [SHA](https://github.com/Excape1024/AirYoke/releases/download/v3.0/SHA256SUMS.txt) |
| [**4.0 RC2<br>预发行**](https://github.com/Excape1024/AirYoke/releases/tag/v4.0.0-rc.2) | [RC2 APK](https://github.com/Excape1024/AirYoke/releases/download/v4.0.0-rc.2/AirYoke-v4.0.0-rc.2-Android-preview.apk) | [RC2 ZIP](https://github.com/Excape1024/AirYoke/releases/download/v4.0.0-rc.2/AirYoke-v4.0.0-rc.2-Windows-x64.zip) | [SHA](https://github.com/Excape1024/AirYoke/releases/download/v4.0.0-rc.2/SHA256SUMS.txt) |

正式版沿用 2.3.5 桥接，ZIP 文件名保留了 `preview`。已经装过这个桥接，只需更新手机。RC2 需要两端一起换，可以保留正式版供回退。APK 使用调试签名，Windows 程序未签名，请核对下载来源和 SHA-256 校验值。

## 快速开始

1. **手机**　安装 APK，打开 AirYoke。每次只运行一套手机端和桥接。
2. **电脑**　从托盘退出旧桥接，完整解压配套 ZIP，再运行 `AirYoke.Bridge.exe`。
3. **连接**　先在系统蓝牙中配对，再到手机「设置 → 连接」选择电脑。也可以单独用 [USB 网络共享](docs/使用教程.md#usb-网络共享)、[USB 调试](docs/使用教程.md#usb-调试) 或 [无线 ADB](docs/使用教程.md#无线调试)。
4. **校准**　在模拟器地面停稳，选好对应机型，自然横握手机点「校准」。先小幅倾斜核对舵面，再试刹车、方向舵回中和油门交还。

[完整安装教程](docs/使用教程.md) · [地面检查](docs/使用教程.md#地面检查) · [启用 RC2 热备](docs/使用教程.md#双链路热备)

<details>
<summary><strong>展开 3.0 安装图解</strong></summary>

| ① [安装手机端](https://github.com/Excape1024/AirYoke/releases/download/v3.0/AirYoke-v3.0.apk) | ② [启动电脑桥接](https://github.com/Excape1024/AirYoke/releases/download/v3.0/AirYoke-v2.3.5-preview-Windows-x64.zip) |
| --- | --- |
| ![安装 AirYoke 3.0 安卓包](docs/media/step-1.jpg) | ![解压后运行桥接程序](docs/media/step-2.jpg) |
| 安装 APK。3.0 可覆盖升级液态玻璃 R5 系列，与 2.3 系列分开安装。 | 从托盘退出旧桥接，完整解压 ZIP，进入 `Windows-2.3.5`，运行 `AirYoke.Bridge.exe`。 |
| **③ 连接手机与电脑** | **④ 选机型并校准** |
| ![配对蓝牙或启用 USB 网络共享](docs/media/step-3.jpg) | ![自然横握手机并点击校准](docs/media/step-4.jpg) |
| 在系统中配对，再到「设置 → 连接」选择蓝牙电脑。也可插入数据线，开启 USB 网络共享。 | 进入模拟器地面场景，在手机选好对应机型，横握手机点「校准」。小幅倾斜核对舵面方向，再检查刹车与油门。 |

</details>

## 飞行与座舱演示

**点击预览或标题，在线播放完整视频。** 首页循环展示 4 秒静音片段。两段飞行实录剪自开发期间的同步录屏，右下角是手机画面。

| 片段预览 | 在线观看 |
| --- | --- |
| [![A32NX 在跑道上加速离地](docs/media/flight/a32nx.webp)](https://cdn.jsdelivr.net/gh/Excape1024/AirYoke@6b4ec6843b3970daf9c95b59fcd27c9306ffaa0d/docs/media/a32nx.mp4) | **[▶ A32NX 起飞](https://cdn.jsdelivr.net/gh/Excape1024/AirYoke@6b4ec6843b3970daf9c95b59fcd27c9306ffaa0d/docs/media/a32nx.mp4)**<br>21 秒 · 无声<br>从推油门到离地。 |
| [![F/A-18E 在云层上方转弯](docs/media/flight/fa18.webp)](https://cdn.jsdelivr.net/gh/Excape1024/AirYoke@6b4ec6843b3970daf9c95b59fcd27c9306ffaa0d/docs/media/fa18.mp4) | **[▶ F/A-18E 转弯](https://cdn.jsdelivr.net/gh/Excape1024/AirYoke@6b4ec6843b3970daf9c95b59fcd27c9306ffaa0d/docs/media/fa18.mp4)**<br>20 秒 · 无声<br>对比姿态球与地平线。 |
| [![拖动玻璃油门滑块经过卡位](docs/media/flight/liquid-glass.webp)](https://cdn.jsdelivr.net/gh/Excape1024/AirYoke@6b4ec6843b3970daf9c95b59fcd27c9306ffaa0d/docs/media/liquid-glass.mp4) | **[▶ 液态玻璃座舱](https://cdn.jsdelivr.net/gh/Excape1024/AirYoke@6b4ec6843b3970daf9c95b59fcd27c9306ffaa0d/docs/media/liquid-glass.mp4)**<br>45 秒 · 字幕与音乐<br>3.0 离线演示。 |

完整视频通过 jsDelivr 播放。若应用内无法打开，请用系统浏览器，或从 GitHub 下载原片　[A32NX](https://raw.githubusercontent.com/Excape1024/AirYoke/main/docs/media/a32nx.mp4) · [F/A-18E](https://raw.githubusercontent.com/Excape1024/AirYoke/main/docs/media/fa18.mp4) · [液态玻璃](https://raw.githubusercontent.com/Excape1024/AirYoke/main/docs/media/liquid-glass.mp4)

## 双链路热备与着陆复盘

**4.0 RC2 · Continuity 预发行版**　无线 ADB 可以单独用。想让蓝牙在断流时接替，先配对同一台电脑，连接 ADB 或 USB 网络共享，再在手机上选「选择蓝牙电脑」。在地面释放操纵至少 5 秒，确认诊断页显示「备用 蓝牙 就绪」。

![交接示意，ADB 控制时蓝牙只做往返探测，主路中断并及时确认后蓝牙接替](docs/media/rc2/continuity.svg)

*动画演示一次成功交接，时间已放慢。同一时刻只有一条通道能操纵飞机。备用通道未就绪或交接超时，系统仍会触发保护。*

- **F/A-18E 油门**　分别检查双杆与发动机 N1 的回读时效。控制数据过期后停止发送油门指令。触发保护后，先交还操纵，等双杆回读恢复再接管并拖动。游戏中的推力仍可能变化。
- **断联记录**　双击电脑端 `Open-Incidents.bat`，查看事件前最多 30 秒和后 15 秒的通信记录。对照油门目标、实际杆位和通道切换时刻。
- **着陆复盘**　桥接识别接地并保存曲线、简报和逐帧数据。打开 `Open-Landings.bat`，可以看出第一次接地后是否又弹起。
- **全屏座舱**　五列控件整体避开挖孔，姿态仪按剩余高度放大。边缘滑轨扩大触控范围，多指操作期间延后调整临时系统栏边距。系统取消触摸或应用失焦仍会释放操纵。

[看两次接地的复盘样例、断联时间线与三种屏幕对比](docs/RC2.md) · [双链路设置](https://github.com/Excape1024/AirYoke/blob/v4.0.0-rc.2/docs/Continuity.md) · [验证记录](https://github.com/Excape1024/AirYoke/releases/download/v4.0.0-rc.2/Verification.txt)

<details>
<summary><strong>展开 RC2 宽屏座舱与着陆报告 · 模拟数据</strong></summary>

![F/A-18E 宽屏示例，模拟左侧挖孔安全区](docs/media/rc2/f18-1280x591.png)

A32NX 合成着陆样例中，两条橙线相距 1.18 秒。第二次接地前的下沉率比第一次更大。图中的蓝线表示手机操纵目标。

![A32NX 两次接地的合成报告](docs/media/rc2/landing.svg)

</details>

RC2 已完成离线故障注入和着陆回归。真实手机、Windows 桌面与 MSFS 2020 的无线联飞仍待验证。[查看已测范围和待验证事项](docs/版本规划.md)

## 3.0 液态玻璃座舱

油门滑块经过 CL 卡位时，留意透过玻璃看到的刻度线。按住刹车，按钮边缘会向外舒展，文字也会变成「制动中」。

| 油门滑块 | 刹车按键 | 机型菜单 |
| :---: | :---: | :---: |
| ![抬起并拖动油门滑块](docs/media/throttle.webp) | ![按住刹车再松手回弹](docs/media/brake.webp) | ![机型菜单展开和收回](docs/media/aircraft.webp) |

<details>
<summary><strong>按时间查看 45 秒演示中的细节</strong></summary>

[![播放 AirYoke 3.0 液态玻璃细节演示，45 秒，中文画面说明](docs/media/liquid-glass-poster.jpg)](https://cdn.jsdelivr.net/gh/Excape1024/AirYoke@6b4ec6843b3970daf9c95b59fcd27c9306ffaa0d/docs/media/liquid-glass.mp4)

| 时间 | 细节 |
| --- | --- |
| 00:04 | 推力杆经过 CL 和 FLX，观察刻度折射与滑块抬起 |
| 00:10 | 按住再松开刹车，看边缘、纹路和文字变化 |
| 00:15 | 机型列表从左上方展开，背景仍可见姿态球 |
| 00:20 | 进入外观主题，将按钮透明度从 24% 调到 96%，对比下方彩条 |
| 00:29 | 在浅色、纯黑和深色之间切换，搭配不同主题色 |
| 00:35 | 倾斜手机，看响应曲线上的橙点和输出舵量 |

</details>

打开 **设置 → 外观主题**，先选浅色、深色或纯黑，再试试鲜明、浸润、柔和或单色风格。下图使用同一架 A32NX 和相同的仪表读数，方便比较六种颜色。

![同一座舱的经典蓝、琥珀橙、座舱青、靛蓝紫、玫瑰红和翡翠绿](docs/media/colors.jpg)

<details>
<summary><strong>查看配色切换和玻璃透明度动画</strong></summary>

| 切换明暗和配色 | 调节玻璃透明度 |
| --- | --- |
| ![切换主题模式和主题色](docs/media/themes.webp) | ![外观主题页的玻璃开关和按钮对照预览](docs/images/v3.0/02-theme.png) |

想让文字背景更均匀，可以调低「按钮玻璃透明度」。想看清折射，就把滑杆向右拖，观察预览按钮下面的彩条。也可以单独关闭液态玻璃效果。

</details>

## 机型与操纵

| 在手机上选择 | 专用功能与限制 |
| --- | --- |
| [FlyByWire A32NX 稳定版](docs/images/v3.0/01-a32nx.png) | 按座舱手柄位置确认襟翼与驻车状态。 |
| [iniBuilds A320neo V2](docs/images/v3.0/06-a320.png) | 显示双发 N1 和杆位，提供 CL、FLX、TOGA 卡位。 |
| [MSFS 自带 F/A-18E](docs/images/v3.0/05-f18.png) | 马赫数、迎角和过载，支持前轮转向、起落架和手动配平。 |
| [通用固定翼](docs/images/v3.0/04-aircraft.png) | 使用标准操纵指令。油门显示手机目标，实际杆位以座舱为准。 |

两款 A320 使用反推前，需要在飞机的机载平板（EFB）上启用反推并完成双轴校准。通用模式可用的功能取决于机型实现。 以下 3.0 界面截图和动图使用离线演示数据。

![座舱九处标注，从机型、操纵、推力接管和设置，到油门、方向舵、减速板、刹车和襟翼](docs/media/controls-map.jpg)

<details>
<summary><strong>查看控件位置与四种机型面板</strong></summary>

- **顶部 ①–④**　选择机型，开关体感操纵，接管或交还推力，在设置里调整手感。换机型或握姿后重新校准。
- **左侧与下方 ⑤–⑥**　上下推拉油门，左右拖动方向舵。松开方向舵滑块后自动回中。
- **右侧 ⑦–⑨**　调节减速板、按住刹车、切换襟翼档位。预位和驻车位于下方，断开自动驾驶的按钮在刹车上方。

| [FlyByWire A32NX 稳定版](docs/images/v3.0/01-a32nx.png) | [iniBuilds A320neo V2](docs/images/v3.0/06-a320.png) |
| --- | --- |
| ![深色 A32NX 座舱](docs/images/v3.0/01-a32nx.png) | ![纯黑 A320neo V2 座舱](docs/images/v3.0/06-a320.png) |
| 按座舱手柄位置确认襟翼和驻车状态。 | 查看双发 N1 和推力杆位置，使用 CL、FLX、TOGA 卡位。 |
| **MSFS · F/A-18E** | **通用 · 标准机型控制** |
| ![F/A-18E 姿态球上方的马赫数、迎角和过载](docs/images/v3.0/05-f18.png) | ![从机型列表第三项进入通用模式](docs/images/v3.0/04-aircraft.png) |
| 支持前轮转向、起落架和手动配平。长按「设置」可调地面转向。 | 适合支持标准操纵指令的固定翼机型。油门显示手机目标，实际杆位以游戏为准。 |

</details>

<details>
<summary><strong>调整灵敏度、中心死区与响应曲线</strong></summary>

在 **设置 → 操纵设置** 里切换副翼和升降舵。橙点表示当前倾角对应的舵量。图中这套副翼设置下，倾斜 6° 对应 11% 输出。

| 看橙点移动 | 分别调整两根轴 |
| --- | --- |
| ![副翼响应曲线随演示倾角移动](docs/media/curve.webp) | ![灵敏度、中心死区和响应曲线](docs/images/v3.0/03-controls.png) |

- 轻微手抖也会带动飞机时，先试着增大**中心死区**。
- 小幅倾斜就达到满舵时，增大**满舵角度**，再观察橙点的移动。
- 想让中间一段更柔和，把**响应曲线**向右调。手感配置可按机型和握持方式分别保存。

</details>

## 连接与排查

**只用无线调试时也选「仅使用有线连接」**。手机把 USB 调试和无线调试都归为 ADB 转发。使用 RC2 双链路时改选「选择蓝牙电脑」。[无线调试配对](docs/使用教程.md#无线调试) · [断线后如何恢复](docs/使用教程.md#连接排查)

<details>
<summary><strong>查看 3.0 连接示意图与重连方式</strong></summary>

![手机通过蓝牙或 USB 与电脑双向通信，Windows 桥接通过 SimConnect 与微软模拟飞行 2020 交换操纵和回读数据](docs/media/connection.jpg)

手机发送姿态和触控输入，电脑回传仪表与操纵状态。蓝牙短暂断流后，手机会暂停操纵，优先在原通道重新握手。可以在「连接诊断」中查看确认时间、保护暂停和重连记录。

</details>

<details>
<summary><strong>电脑收到了输入，但游戏没有响应</strong></summary>

电脑端可在「诊断与记录」中开启空转诊断来检查手机输入。空转模式不会向模拟器发送操纵指令，检查完请切回正式模式，再查看模拟器连接和机型选择。

![Windows 桥接连接总览，2.0 界面示例](docs/images/airyoke-v2-overview.png)

</details>

<details>
<summary><strong>3.0 油门接管、断流保护与反馈怎么看</strong></summary>

通用模式接管油门后，需主动拖动才会输出。体感数据超过 100 毫秒未更新时回中，触控数据超过 200 毫秒未更新时释放瞬时输入。切换襟翼、减速板、预位或驻车后，800 毫秒内未确认会提示重试。

「已写入」表示电脑已向 SimConnect 提交指令。实际响应以座舱为准，保护阈值和确认往返时间不能代替端到端延迟。

</details>

<details>
<summary><strong>3.0 验证范围与签名</strong></summary>

安卓调试版和发布版各通过 199 项单元测试，静态检查 0 错误、32 条警告。Windows 桥接通过内存自检。3.0 的真机触控、蓝牙和模拟器联调仍待验证。安卓包沿用调试签名，Windows 程序未做代码签名。

[3.0 更新说明与回退方法](更新说明-3.0.md) · [3.0 源码](https://github.com/Excape1024/AirYoke/tree/v3.0)

</details>

[提交问题](https://github.com/Excape1024/AirYoke/issues/new/choose) · [日志脱敏指南](docs/使用教程.md#反馈与隐私) · [版本与验证进度](docs/版本规划.md) · [所有发行版](https://github.com/Excape1024/AirYoke/releases)

<details>
<summary><strong>旧版下载与回退</strong></summary>

退出当前手机应用和托盘桥接后，选择同一行的两个文件。以下均为历史正式发行版。文件名、标签及应用名称可能保留当时的 preview 或「测试版」字样。

| 版本 | 安卓手机 | Windows 电脑 |
| :--- | :--- | :--- |
| [**2.3.5 正式版 · A32NX**](https://github.com/Excape1024/AirYoke/releases/tag/v2.3.5-preview) | [下载 APK](https://github.com/Excape1024/AirYoke/releases/download/v2.3.5-preview/AirYoke-v2.3.5-preview.apk) | [便携 ZIP](https://github.com/Excape1024/AirYoke/releases/download/v2.3.5-preview/AirYoke-v2.3.5-preview-Windows-x64.zip) |
| [**2.3 正式版**](https://github.com/Excape1024/AirYoke/releases/tag/v2.3) | [下载 APK](https://github.com/Excape1024/AirYoke/releases/download/v2.3/AirYoke-v2.3-preview.apk) | [便携 ZIP](https://github.com/Excape1024/AirYoke/releases/download/v2.3/AirYoke-v2.3-preview-Windows-x64.zip) |
| [**2.2 正式版**](https://github.com/Excape1024/AirYoke/releases/tag/v2.2-preview) | [下载 APK](https://github.com/Excape1024/AirYoke/releases/download/v2.2-preview/AirYoke-v2.2-preview.apk) | [便携 ZIP](https://github.com/Excape1024/AirYoke/releases/download/v2.2-preview/AirYoke-v2.2-preview-Windows-x64.zip) |
| [**2.1 正式版**](https://github.com/Excape1024/AirYoke/releases/tag/v2.1) | [下载 APK](https://github.com/Excape1024/AirYoke/releases/download/v2.1/AirYoke-v2.1.apk) | [便携 ZIP](https://github.com/Excape1024/AirYoke/releases/download/v2.1/AirYoke-v2.0.1-portable-Windows-x64.zip) |

[2.3.5 安装与测试步骤](更新说明-2.3.5.md) · [2.3.5 文件校验](https://github.com/Excape1024/AirYoke/releases/download/v2.3.5-preview/SHA256SUMS.txt) · [2.3.5 源码](https://github.com/Excape1024/AirYoke/tree/v2.3.5-preview)

[2.3 安装与回退](更新说明-2.3.md) · [2.3 文件校验](https://github.com/Excape1024/AirYoke/releases/download/v2.3/SHA256SUMS.txt) · [版本与验证进度](docs/版本规划.md) · [全部版本](https://github.com/Excape1024/AirYoke/releases)

</details>

<details>
<summary><strong>版本历史、文件校验与开发文档</strong></summary>

- [2.2](更新说明-2.2.md) 增加油门防误触、指令确认和断流保护。[验证记录](docs/验证说明-2.2.md)
- [2.1](更新说明-2.1.md) 搭配 2.0.1 电脑桥接，固定横屏，保留体感采样与校准。[验证记录](docs/验证说明-2.1.md)
- [2.0.1](更新说明-2.0.1.md) 增加通用固定翼模式，按机型读取襟翼档位。
- [2.0](更新说明-2.0.md) 增加蓝牙连接、USB 回退和 Windows 图形桥接。
- [1.6](更新说明-1.6.md) 支持分轴调节和多套握持配置。[更早版本](https://github.com/Excape1024/AirYoke/releases)

APK 使用调试签名，Windows 程序未做代码签名。可下载 [2.2 SHA-256 清单](https://github.com/Excape1024/AirYoke/releases/download/v2.2-preview/AirYoke-v2.2-SHA256.txt) 或 [2.1 APK 与原版桥接清单](https://github.com/Excape1024/AirYoke/releases/download/v2.1/SHA256SUMS.txt)。2.1 **便携桥接**的 SHA-256 为 `c40052fa378da593db8625b04f801c693fb369b6b7c9df8c0906067a2e0e82fb`。

[2.3 协议与测试说明](更新说明-2.3.md#协议与开发) · [开发指南（环境配置与 2.2 协议）](docs/开发指南.md)

[首页发行检查](tools/check_releases.py) 比对 Latest、预发行状态、两套安装包与校验清单。在仓库根目录运行 `python3 tools/check_releases.py`。

`app/` 为 Android 应用，`bridge/` 为 Windows 桥接，`checks/` 提供独立的桥接检查，`docs/` 收录教程和验证记录。`--reversetest`、`--controltest`、`--axistest` 会向模拟器发送操纵指令，仅限模拟器地面场景使用。

</details>
