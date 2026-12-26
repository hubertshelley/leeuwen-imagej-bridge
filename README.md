# Leeuwen ImageJ Bridge

面向 [Leeuwen Plugin SDK v1](https://github.com/hubertshelley/leeuwen-plugin-sdk/blob/main/spec/protocol-v1.md) 的独立 Java/Maven CLI 预留工程。

**状态：设计阶段。** 尚无可用命令、构建产物或安装入口。计划通过标准输入输出交换 JSON 控制帧，在宿主分配的任务目录内交换图像文件，并用一项真实 ImageJ 算法验证往返结果。

Bridge 是可选组件，宿主无需安装 Java 即可运行基础工作流。仓库不包含第三方 JAR、宏或更新站镜像；依赖和许可证将在引入实现前单独审查。
