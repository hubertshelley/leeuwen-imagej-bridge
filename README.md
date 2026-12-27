# Leeuwen ImageJ Bridge

独立的 [Leeuwen Plugin SDK v1](https://github.com/hubertshelley/leeuwen-plugin-sdk/blob/main/spec/protocol-v1.md) 提供者。宿主只安装 `leeuwen.imagej-bridge`，不加载 Java 类，不管理单个 Fiji 扩展。管理器和命令行共用 Bridge 的校验、安装、启停和卸载逻辑。无参数入口只走 JSON-Lines，图像通过任务目录内的小端 raw 文件交换。

**已适配**：[Fiji Auto Threshold](https://github.com/fiji/Auto_Threshold) 1.18.0（ImageJ 1.54p 运行库），通过 `fiji.threshold.Auto_Threshold.exec` 执行 Otsu、Triangle、Mean 或 Yen。仅支持单帧 Gray8 / Gray16，单帧上限 128 MiB，矩形选区独立计算，选区外像素不变。不是任意 JAR、宏或 Fiji 桌面兼容层，不需要安装 Fiji。缺失或损坏时不替换成其他算法。

## 自动适配和可获取目录

- `catalog` 离线列出可获取项，安装前也能按用途、名称、方法或 ID 搜索。`status` 和 SDK 只公开当前已启用且完整的命令。关键词由提供者随 `contributes` 发布，Images 不内置专用词表。
- **专用适配** `fiji.auto_threshold`：调用上面的 Fiji 原版插件。**通用适配**：ImageJ 1.54p 的 `ij.flip`（水平/垂直）、`ij.math`（对数、指数、平方、平方根）、`ij.shadows`（八方向）。均为单帧 Gray8/16、整图或独立矩形处理，支持预览。
- `bridge discover /路径/Fiji.app` 或 `bridge discover /含ij-1.54p.jar的目录` 在校验锁定版本后读取 `IJ_Props.txt`。仅对已审核的 `PlugInFilter` 类族发现候选，排除弹窗、宏、演示和尺寸变化等不兼容操作；检查接口和位深标志，运行两种位深的原位试算，生成方法及检索词。生成结果与 `src/main/resources/imagej-filters.json` 对照，导入、下载或重新启用时再验证。此索引提供安装前的离线检索，不会执行任意第三方 JAR，也不是对全站的自动兼容承诺。

## 构建与使用

仅发行一个 SDK 提供者包 `target/plugin`，包含河图管理器和无界面 Java 后端。Maven 的 `target/backend/bridge.jar` 只是构建中间件，不能单独安装。当前启动脚本适用于 macOS/Linux，运行后端需 Java 17+（`JAVA_HOME` 或 `PATH`）。

从本仓根目录运行。构建需要 JDK 17+、Maven 3.9、Rust 2024 工具链与 `../hetu/crates/hetu` 河图源码（联调版本 488a33c，需要仓库访问权限）。

```sh
sh package.sh                 # 本地调试可用 PROFILE=debug sh package.sh
```

- 关闭主程序，用 `leeuwen-images --install-provider /绝对路径/target/plugin` 安装可信包，打开「插件中心 → ImageJ Bridge → 打开管理器」。只从已安装目录运行管理器，不在构建目录存放扩展。
- `bridge --manage` 只启动同目录的 `bridge-manager` 原生窗口；缺少管理器时明确报错。管理器只调用同包内 `bridge.jar` 的管理命令，不依赖 Images，不解析第三方 JAR。无参数的 SDK 执行入口不会打开窗口。包中不附带 Fiji 扩展、ImageJ 运行库或 JVM。
- **在线下载**：选中条目后直接点「下载并安装…」，核对来源、许可、文件和摘要后确认。默认使用 [Fiji 更新站](https://sites.imagej.net/Fiji/) 与 [ImageJ 在 Maven Central 的发布目录](https://repo.maven.apache.org/maven2/net/imagej/ij/1.54p/)，无需配置。自定义源为可选的 HTTPS 更新站（Fiji 目录布局）。浏览和查看计划不联网。
- **本地导入**：ImageJ 滤镜只需 `ij-1.54p.jar`；Fiji 自动阈值还需 `Auto_Threshold-1.18.0.jar`。可选原版文件、同目录或含 `plugins/` 和 `jars/` 的 Fiji 根目录。只复制选定能力需要的文件，独立启停和移除。
- 从宿主打开时，正常关窗后宿主重新校验并刷新命令；独立管理或 CLI 修改后请重开工作台。启用后使用「处理 → 阈值与分割 → Fiji · 自动阈值」。ImageJ 原生滤镜位于「处理 → 滤波」，也可在命令面板按关键词搜索。若要清除扩展，请先在管理器卸载，再移除提供者本身。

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

提供者包在 `$B`，每项扩展在 `$P/provider-data/leeuwen.imagej-bridge/extensions/<ID>/<版本>/`。宿主停用/卸载提供者不会删除这份私有数据；重装提供者后用管理器重新启用。独立运行未安装的包时使用包旁的 `provider-data`。管理操作使用互斥锁和暂存校验，发布的 SDK 清单仅改变命令和菜单贡献。

## 验证

```sh
# OFFLINE 指向上述两个原版文件所在目录，B 为已安装且启用全部四项的包目录。
python3 tests/lifecycle.py "$OFFLINE"
python3 tests/compare.py "$B"
BRIDGE_OFFLINE="$OFFLINE" MAKEPAD_HAL_BACKEND=offscreen cargo test --manifest-path manager/Cargo.toml --locked -- --include-ignored --test-threads=1
HETU_HEADLESS=1 "$B/bridge" --manage
```

`compare.py` 用单独编译的 Java 参考程序直接调用插件，逐字节核对整图和 ROI（18 种操作 × 2 种位深 × 2 个范围）。原生离屏截图在 `target/hetu-manager-{empty,enabled}.png`。

## 许可边界

详见 [第三方组件](src/main/resources/THIRD-PARTY.txt)。Fiji 插件为 GPL-3.0-or-later，ImageJ 运行库按上游声明为公有领域，Gson 为 Apache-2.0。原生包另依赖河图、Makepad 等，发布前须另行核查并附许可与通知。SHA-256 不是发布者签名，进程隔离也不等于沙箱或自动满足许可要求。Bridge 自身授权及组合分发仍待审查。
