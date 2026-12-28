# 版本管理

datacraft-lab 只有一个产品版本号，只在一处修改。后端各模块、命令行 jar、引擎 API、桌面控制台
数艺工坊、它的应用目录与 Windows 安装包都使用这同一个版本。数据格式（SQLite 的 `PRAGMA user_version`）、
依赖与镜像的固定版本各有自己的标识，不与产品版本混用。

## 唯一来源

根 `pom.xml` 的 `<revision>` 属性是全仓库唯一可编辑的产品版本字面值，当前未发布候选为 `0.1.3`。
`python3 -B cicd/release/version.py` 输出该值并校验格式，脚本与工作流都从这里读取。

| 消费方 | 取得方式 |
| --- | --- |
| 根 POM 与八个后端模块、`desktop/pom.xml` | `<version>${revision}</version>`；模块的 `<parent>` 同样写 `${revision}` |
| 命令行用法首行、引擎 API `GET /status` 的 `version` | `datacraft-common` 构建时过滤 `version.properties`，`AppInfo.version()` 读取 |
| 桌面侧栏、设置“关于”、请求头 `User-Agent` | 桌面构建时过滤自己的 `version.properties`，`BuildInfo.version()` 读取 |
| 设计原型的侧栏、关于和引擎样例 | `design/ui/build.py` 通过 `version.py` 生成 `design/ui/version.js`；`--check` 阻止版本漂移 |
| 应用目录 `DatacraftLab`（jpackage 的 `--app-version`、启动器版本资源） | `cicd/desktop/package_desktop.py` 读取 `version.py`，并要求 jar 名中的版本与之相同 |
| `Setup.exe` 与“已安装的应用”中的版本 | `cicd/desktop/build_installer.py` 以 `/DAppVersion` 传给 Inno Setup |
| CI 的安装包构件名、发布核对 | `cicd/desktop/release.py outputs` 与 `cicd/release/deploy.py` 读取 `version.py` |

`tests/ci/test_versioning.py` 核对：各 POM 只继承 `${revision}`；构建清单、源码、脚本、工作流、安装器、
入口与测试中都没有第二个版本字面值；[更新日志](CHANGELOG.md) 有当前版本的条目。

版本测试还识别带 `v` 的当前版本、主源码与原型中的旧产品标题、请求头和固定版本赋值。依赖和历史安装测试保留独立编号。
后端用实际 CLI 用法标题与退出码核对，Compose、Swarm 以运行中容器的镜像 ID、CLI 和鉴权后的 `/status` 核对。
安装器历史高编号用于验证拒绝降级，不能据此推断正常版本升级已通过。

## 格式与递增

版本为语义化版本的 `MAJOR.MINOR.PATCH`，三段都用 ASCII 十进制数字，无多余前导零，每段不超过 65535，不带 `-SNAPSHOT` 等后缀：
Windows 版本资源与安装器的升级、降级判断只比较数字。

- `MAJOR`：不兼容的变化，例如引擎 API 或作业参数的契约变化、需要协调升级的部署变更。
- `MINOR`：向后兼容的新功能，例如新作业、新视图、新接口字段。
- `PATCH`：向后兼容的缺陷修复。

安装器拒绝用较低版本覆盖较高版本；同一版本再次运行是修复安装。

## 与数链方舟对齐及 Windows 迁移

本次按项目决定对齐数链方舟开发分支的候选号，比较其 `desktop-app/Cargo.toml` 的
`[workspace.package].version`；不读取另一仓库来驱动本仓库构建，不将历史演练视为正式发布。
两个项目各自以本仓库的唯一来源独立构建。后续在候选冻结时先复核两边版本；
同一候选中的兼容性修复只递增一次 PATCH，纯文档、测试和构建改动不另加版本。
调整 MINOR 或 MAJOR 须单独确认，不能仅因另一个项目改号就越过本项目的验收。

历史演练包的编号高于本候选。**不得直接覆盖，也不要改注册表、应用标识或删除数据目录。**
未装过的机器正常安装即可。同版允许修复；已有高编号演练包的机器仅在隔离迁移验收后按以下顺序处理：

1. 退出数艺工坊，完整备份实际数据目录（默认 `~/.datacraft`，含 SQLite 及其伴随文件）并核对备份可读。
   备份可能含连接配置，留在受保护的位置。核对待安装包的来源和 SHA-256。
2. 从 Windows“已安装的应用”正常卸载旧构建，确认程序登记已移除、数据目录仍在。异常时停止，不强删。
3. 安装当前候选并打开原数据目录，校验侧栏、“设置 → 关于”、连接配置与活动记录。
   数据异常时退出并保留现场，从已核验的备份恢复，不用空配置覆盖原数据。

托管 Windows 使用两个固定源码快照及各自的 `build.bat`，不依赖过期制品、不改写版本。
`--retired-root` 指向退役高编号源码；在干净机器和临时配置上，先按数字顺序验证覆盖升级，
再确认当前包被拒绝、程序文件未变，卸载高编号构建后才重装当前包，用 SQLite 完整性和随机标记核对数据。
另用独立空目录启动高编号应用，从设置页切换深色并保存无凭据连接。退出后逐文件校验备份，
卸载后核对原目录不变，在新目录恢复备份，由重装的当前应用确认设置、活动和连接仍可见。
保留对照提交、安装包摘要、启动样本与通过标记。原始档案只在临时环境存在，只有当前包进入交付。
该顺序只适用于隔离验证。用户无需安装退役包。
当本候选验收通过、成为下一候选真实且严格较低的前版时，把工作流对照提交换成本次验收 SHA，
切回 `--previous-root` 检查前版升级到新版及拒绝降级。两种路径互斥，均不放宽同版修复和降级保护。

## 修改流程

1. 只改根 `pom.xml` 的 `<revision>`，运行 `python3 -B design/ui/build.py` 重生成原型版本并核对本文。
2. 在 [CHANGELOG](CHANGELOG.md) 把 `[Unreleased]` 下的条目移到新版本标题 `## [x.y.z] - Unreleased` 下；正式发布才填写日期。
3. 提交到开发分支；CI 的 check 阶段运行 `version.py`，test 阶段运行 `test_versioning.py`。
4. 验收后合入 `main`。操作人员在 Actions 页手动运行 **CI/CD**，分支选 `main`，在 `deploy-version`
   中填写同一版本号：入口先核对分支、版本与标签，再完整执行 check、test、build，最后由 deploy 阶段
   核对版本、发布产物名称、提交标识和 SHA-256 格式（见[开发指南的 CI/CD 一节](guides/development.md#cicd)）。
   标签查询异常或已有标签无法解析为提交时停止。构建作业输出前重新计算安装包的 SHA-256 并与校验文件逐字核对。
   校验文件须为可读的 UTF-8，机器级生命周期报告中的安装包名、版本、摘要必须一致。文件缺失、安装包为空、读取中断或摘要不匹配时，构建失败且不写交付信息。
5. 发布渠道确定后，由发布流程在已发布的提交上创建 `v<版本>` 标签；同一标签不得指向两个提交。
   在此之前 deploy 阶段只汇总安装包与校验和，不上传、不打标签。

不要在工作流、脚本、安装器、测试夹具或源码中再写产品版本字面值；需要时读取上述来源。
