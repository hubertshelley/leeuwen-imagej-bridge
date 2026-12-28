# Leeuwen ImageJ Bridge

独立的 [Leeuwen Plugin SDK v1](https://github.com/hubertshelley/leeuwen-plugin-sdk/blob/main/spec/protocol-v1.md) 插件。宿主只安装 `leeuwen.imagej-bridge`，不加载 Java 类，不管理单个 Fiji 扩展。管理器和命令行共用 Bridge 的校验、安装、启停和卸载逻辑。无参数入口只走 JSON-Lines，图像通过任务目录内的小端 raw 文件交换。

**已适配**：[Fiji Auto Threshold](https://github.com/fiji/Auto_Threshold) 1.18.0（ImageJ 1.54p 运行库），通过 `fiji.threshold.Auto_Threshold.exec` 执行 Otsu、Triangle、Mean 或 Yen。仅支持单帧 Gray8 / Gray16，单帧上限 128 MiB，矩形选区独立计算，选区外像素不变。不是任意 JAR、宏或 Fiji 桌面兼容层，不需要安装 Fiji。缺失或损坏时不替换成其他算法。

## 自动适配和可获取目录

- `catalog` 离线列出可获取项，安装前也能按用途、名称、方法或 ID 搜索。`status` 和 SDK 只公开当前已启用且完整的命令。关键词由 Bridge 随 `contributes` 发布，Images 不内置专用词表。
- **专用适配** `fiji.auto_threshold`：调用上面的 Fiji 原版插件。**通用适配**：ImageJ 1.54p 的 `ij.flip`（水平/垂直）、`ij.math`（对数、指数、平方、平方根）、`ij.shadows`（八方向）。均为单帧 Gray8/16、整图或独立矩形处理，支持预览。
- `bridge discover /路径/Fiji.app` 或 `bridge discover /含ij-1.54p.jar的目录` 在校验锁定版本后读取 `IJ_Props.txt`。仅对已审核的 `PlugInFilter` 类族发现候选，排除弹窗、宏、演示和尺寸变化等不兼容操作；检查接口和位深标志，运行两种位深的原位试算，生成方法及检索词。生成结果与 `src/main/resources/imagej-filters.json` 对照，导入、下载或重新启用时再验证。此索引提供安装前的离线检索，不会执行任意第三方 JAR，也不是对全站的自动兼容承诺。

## 构建与使用

完整插件为 `target/plugin`，包含河图管理器、`bridge.jar`、私有 Java 运行时 `runtime/`、Gson 和 ImageJ 1.54p 核心库 `lib/`。按操作系统与 CPU 架构分别构建，整目录安装。SDK、命令行和管理器只调用包内 Java，不读系统 `JAVA_HOME`，不在首次运行时下载环境。macOS/Linux 使用包内启动脚本，Windows 使用同目录原生 `bridge.exe` 透传 SDK 标准输入输出并等待私有 Java 或 `bridge-manager.exe` 退出。Windows 构建时在本仓运行 `cargo build --manifest-path manager/Cargo.toml --release --locked --target-dir target/native` 后运行 `python package.py release`，使用相同架构的完整 JDK 17+。

从源码构建需要 Python 3、完整 JDK 17+（`javac`、`jar`、`jlink`）、Rust 2024 与 `../hetu/crates/hetu` 源码。不需要 Maven。可指定 `JAVA_HOME` 或 `BRIDGE_TOOLS_DIR`（含 `jdk/` 和 `m2/`，独立构建默认 `target/ij-tools`）。构建脚本先读工具缓存、`~/.m2/repository`、`target/deps`，缺失时从 Maven Central 获取固定版本并验证 SHA-256；`CARGO_NET_OFFLINE=true` 禁止下载。构建前请确认 JDK 发行版适用于目标平台，并在分发前审核运行时许可与对应源码要求。

```sh
sh package.sh                 # 本地调试可用 PROFILE=debug sh package.sh
```

- 在 Images 主仓下联调：关闭工作台和管理器，在主仓根目录运行 `make build plugins` 安装包括 Bridge 在内的全部项目插件，再运行 `make dev`。点「插件中心 → ImageJ Bridge → 管理扩展」，或在只有一个已启用管理器时点顶部「工具箱 → 添加与管理工具…」。只从已安装目录运行管理器，不在构建目录存放扩展。
- macOS：从 Images 打开时，管理器以辅助窗口运行，不单列 Dock 图标；直接调用 `bridge --manage` 仍按普通应用启动。
- `bridge --manage` 只启动同目录的 `bridge-manager` 原生窗口；缺少管理器时明确报错。管理器只调用同包内 `bridge.jar` 的管理命令，不依赖 Images，不解析第三方 JAR。无参数的 SDK 执行入口不会打开窗口。包内不附带第三方 Fiji 扩展。
- **离线启用**：ImageJ 翻转、数学变换、方向阴影默认使用内置核心库，不需要联网。点击「离线启用…」核对清单后确认。也支持手动选择本地原版运行库或自定义 HTTPS 更新站。
- **Fiji 自动阈值**：确认后从 [Fiji 官方源](https://sites.imagej.net/Fiji/) 下载扩展本身；本地只需选择 `Auto_Threshold-1.18.0.jar`，缺少配套核心库时使用包内版本。仍支持同目录双 JAR 及标准 Fiji 目录导入，明确提供的文件如有损坏会被拒绝。
- 从宿主打开时，正常关窗后宿主重新校验并刷新命令；独立管理或 CLI 修改后请重开工作台。启用后在「工具箱 → 图像处理」直接选择工具。「处理 → 阈值与分割」提供「自动阈值 · Fiji」，「处理 → 变换」提供翻转和灰度数学变换，「处理 → 滤波」提供方向阴影。可按显示名或执行值搜索方法，例如“平方根”或 `sqrt`。若要清除扩展，请先在管理器卸载，再移除插件本身。

## 存储与命令行

```sh
P="${LEEUWEN_PLUGINS_DIR:-$HOME/.leeuwen-images/plugins}"
B="$P/installed/leeuwen.imagej-bridge/0.1.0"
"$B/bridge" --manage
"$B/bridge" catalog
"$B/bridge" status
# 无需填写地址。plan 不下载；核对清单和许可后再确认。
"$B/bridge" plan fiji.auto_threshold
"$B/bridge" install fiji.auto_threshold --confirm
"$B/bridge" plan ij.math
"$B/bridge" install ij.math --confirm
# 也可在 plan/install 的 ID 后加 --offline /原版文件或目录 或 --site HTTPS地址。
# 同一入口：disable / enable / remove fiji.auto_threshold --confirm
```

插件包在 `$B`，每项扩展在 `$P/plugin-data/leeuwen.imagej-bridge/extensions/<ID>/<版本>/`。宿主停用/卸载插件不会删除这份私有数据；重装插件后用管理器重新启用。独立运行未安装的包时使用包旁的 `plugin-data`。旧库若仅有历史数据目录，继续原地使用，不移动文件。重新构建时，Bridge 只重新发布此前启用且当前校验通过的命令。管理操作使用互斥锁和暂存校验，发布的 SDK 清单仅改变命令和菜单贡献。

## 验证

```sh
# OFFLINE 指向上述两个原版文件所在目录，B 为已安装且启用全部四项的包目录。
python3 tests/lifecycle.py "$OFFLINE"
python3 tests/compare.py "$B"
BRIDGE_OFFLINE="$OFFLINE" MAKEPAD_HAL_BACKEND=offscreen cargo test --manifest-path manager/Cargo.toml --locked -- --include-ignored --test-threads=1
HETU_HEADLESS=1 "$B/bridge" --manage
```

`compare.py` 仅为验证参考结果需要 PATH 中的 `java` 和 `javac`，被测插件仍用私有 Java。测试用单独编译的 Java 参考程序直接调用插件，逐字节核对整图和 ROI（18 种操作 × 2 种位深 × 2 个范围）。原生离屏截图在 `target/hetu-manager-{empty,enabled}.png`。

## 许可边界

详见 [第三方组件](src/main/resources/THIRD-PARTY.txt)。Fiji 插件为 GPL-3.0-or-later，ImageJ 运行库按上游声明为公有领域，Gson 为 Apache-2.0。原生包另依赖河图、Makepad 等，发布前须另行核查并附许可与通知。SHA-256 不是发布者签名，进程隔离也不等于沙箱或自动满足许可要求。Bridge 自身授权及组合分发仍待审查。
