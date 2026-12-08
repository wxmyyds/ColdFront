# ColdFront

ColdFront 是面向红魔散热器的开源 Android 应用，通过 BLE 在手机上监测和控制设备。它是独立社区项目，并非红魔、努比亚或中兴官方应用。

## 功能

- 查看连接状态、温度和风扇转速，调节风扇档位或转速。
- 按设备能力控制自动温控、超频、过冷保护和 RGB 灯效；实际选项以连接后显示为准。
- 保存多台设备，选择打开应用时自动连接的默认设备。支持自动温控的设备可通过快捷设置磁贴启用后台自动模式。

## 设备支持

| 设备 | 验证情况 |
|---|---|
| RM Magcooler 8 Pro | 已实机验证 |
| RM Magcooler 6 Pro、6 Pro+ | 已实现协议，尚未实机验证 |
| 其他型号 | 不承诺支持 |

## 安装与连接

需要 Android 7.0 或更高版本及支持 BLE 的手机。从 [Releases](https://github.com/wxmyyds/ColdFront/releases) 下载 APK，打开蓝牙并授权，在「设备 → 添加设备」中选择散热器。Android 11 及更早版本扫描时还需定位权限，并开启定位服务。

## 开发与许可

详见[开发与发布](docs/DEVELOPMENT.md)。ColdFront 以 MIT 许可发布，基于 [Hitomatito/RedmagicCooler](https://github.com/Hitomatito/RedmagicCooler) 重写；图标来源见[第三方声明](docs/THIRD_PARTY_NOTICES.md)。
