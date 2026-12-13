# 数艺工坊（桌面控制台）

数艺工坊是 datacraft-lab 的桌面控制台：看两个后台（引擎 API 与 Airflow）是否健康，带参数运行作业，
触发与跟踪流水线，查看结果、任务与日志。它用 JavaFX 25 写成，应用在仓库的 `desktop/` 下，
测试在 `tests/jvm/datacraft-desktop/`，配置与缓存保存在用户主目录的 `.datacraft/` 里。

## 界面一览

界面以图形与紧凑摘要为主，短说明在悬停提示里；诊断、运行结果和活动全文通过可用键盘打开的详情查看，
支持滚动、选取和“复制全文”，省略显示不改变原始内容。界面以[界面设计基线](../../design/ui/README.md)为准：
颜色与刻度来自一份设计令牌，[原型](../../design/ui/index.html)可在浏览器里直接打开，[规格](../../design/ui/SPEC.md)
说明每个视图与组件。

| 视图 | 看到什么、点什么 |
| --- | --- |
| 总览 | 两个后台各一个状态环，最近运行的成功率甜甜圈；每条流水线一条泳道（运行柱，▷ 直接触发）；最近运行的时间线 |
| 作业 | 按名称或中文说明搜索，按 JVM / Spark / 内置 / 其他筛选；参数表单、运行按钮（等待时转圈）、结果与指标、最近运行的柱 |
| 流水线 | 泳道与调度开关；点一根运行柱选中那次运行，它的任务画成 DAG 图，点任务卡看日志 |
| 监控 | 需要关注的提醒（侧栏同时显示数量）；引擎的同时运行数、运行计数与版本，Airflow 各组件的心跳；两个后台的延迟折线与可用率；所有 DAG 正在运行或等待的任务、资源池槽位、DAG 导入错误 |
| 活动 | 按来源配图标的事件流，可筛选 |
| 设置 | 连接、主题预览、减少动效、刷新频率、本机占用与缓存统计、版本信息 |

在“设置 → 本机数据”中，悬停或聚焦目录名可查看完整路径。刷新按钮和 Ctrl+R 会更新应用占用、
所有连接的运行与活动条数，连接草稿不变。占用包括 SQLite 及其辅助文件、密钥文件与轮转日志。
悬停计数标签可查看精确值。统计时、计数不可用或两项都为零时无法清除。清除仅删除这两类记录。
SQLite 会复用空闲页，文件大小可能保持不变。
连接、参数预设和设置保留。桌面端不依赖[可选的 PostgreSQL 汇总库](../guides/postgresql.md)。

同一数据目录只运行一个数艺工坊：再次启动会把已打开的窗口还原并提到最前。

监控页的引擎与资源池卡片用短数字展示负载，选择 ⓘ 可查看并复制精确值。部分读取失败时，
“需要关注”会标出未更新的区域，原数据保留到下次成功刷新。切换连接会清空旧数据。
任务、资源池、导入错误分别显示当前账号可见的前 50 项。总数不明或结果超过一页时，
点“覆盖不完整”查看范围。此时仍会列出已看到的异常，空列表也不会显示正常结论。

## 运行

作业列表的“查找作业”与“类型”可组合使用；“清除筛选”恢复完整列表。筛选只改变左侧列表，不切换右侧当前作业，
也不清空已填参数、运行结果或正在等待的任务；确认右侧标题后再运行。从总览进入指定作业时自动清除筛选，
使目标作业可见。搜索支持作业名和中文说明，例如输入“质量”可找到 `csv-quality`。

切换作业时立即清除上一作业的运行柱，并显示新记录的读取状态。作业与总览读取本机历史失败时明确提示，
保留当前上下文已经读取的记录；可刷新重试，不把失败当作“还没有运行”。

`csv-quality` 检查小型 UTF-8 CSV 的空白单元格、空白行和重复行；可设置最少行数及允许的空白/重复数量。
不符合门槛时显示失败，同时保留已计算指标，便于判断数据是否适合后续转换。示例与计数规则见
[CSV 质量检查](../guides/csv-quality.md)。路径指向引擎所在机器的数据文件；桌面不上传或修改业务数据。

自定义参数的键去掉前后空白后不能重复，也不能覆盖一个已显示的已知参数；有值无键或重复键时，
先修正表单再运行或保存预设。尚未填写的空白行和未完成的草稿在切换作业时保留。
预设可保留必填值为空作为模板，但不能包含歧义键；它只应用于所属作业，切换作业后的旧菜单操作不能改写新表单。

日志面板每页显示 100 行，可用“首页 / 上一页 / 下一页 / 末页”查看全部已读取内容。
范围标签显示当前行号与总数；停在末页时跟随新日志，阅读前页时保持位置。“继续读取”获取服务端下一段。

需要 JDK 25.0.5 或更新的版本（与后端相同）。在仓库根目录：

```bash
./mvnw -B -ntp -Pdesktop -pl :datacraft-desktop -am verify
```

这个入口同时检查父工程里的测试源码格式；`make desktop-verify` 等价。`make format` 与 `make clean`
也启用 `desktop` profile，分别覆盖后端和桌面的全部源码格式、构建目录。

```bash
./mvnw -f desktop/pom.xml javafx:run
```

第一次打开时，在“设置”里添加连接：本机 Compose 部署的默认地址是引擎 API `http://127.0.0.1:8088`、
Airflow `http://127.0.0.1:8080`；引擎令牌是 `deploy/compose/.env` 里的 `DATACRAFT_API_TOKEN`，
Airflow 用户名与口令是其中的 `AIRFLOW_ADMIN_USERNAME` 与 `AIRFLOW_ADMIN_PASSWORD`。

## 安装包

在 Windows x64 上双击仓库根目录的 `build.bat`（或在控制台运行），得到 `dist/Setup.exe` 与它的 SHA-256；
需要 JDK 25.0.5 或更新、Python 3.12 或更新与 Inno Setup 6（或用 `DATACRAFT_ISCC` 指向 `ISCC.exe`）。
`run.bat` 从源码启动开发中的数艺工坊。产品版本只取自根 `pom.xml` 的 `revision`（[版本管理](../versioning.md)）。

安装需要管理员授权，向导为中文。默认位置 `C:\Program Files\DatacraftLab\DatacraftLab.exe`，可以选择其他空文件夹；
开始菜单、可选的桌面快捷方式与“已安装的应用”中的名称都是“数艺工坊”。再次运行同一版本的安装包是修复；
较低版本不会覆盖较高版本；数艺工坊运行时安装与卸载都会先请你关闭它。卸载只删除安装目录、快捷方式与登记，
`~/.datacraft` 中的设置、连接与缓存保留。自动部署可用 `Setup.exe /VERYSILENT /SUPPRESSMSGBOXES /NORESTART /SP-`，
`/DIR="路径"` 指定位置，`/LOG="路径"` 写安装日志。公开分发所需的代码签名证书尚未配置。

安装、修复和升级共用同一注册身份；升级不能改安装目录。若要迁移，先正常卸载再重装。
安装拒绝已占用的外部目录、重解析点或无法识别的版本登记；已登记位置丢失启动器时可原位修复。
覆盖安装不预删整棵程序/运行时目录，避免删除未登记文件；旧包登记的文件仍由卸载记录跟踪，
当前启动配置仅引用自身有效类路径。覆盖安装不等于断电时的原子升级，安装中断后需重新运行相同或更新版本。
系统快捷方式、安装后的进程和任务栏分组使用同一个 Windows 应用标识，快捷方式图标取自启动器，
JavaFX 窗口继续使用应用图标；不会自动固定任务栏。验证器使用临时数据目录，检查注册作用域和实际快捷方式元数据，
不代表已经人工核对 Explorer 任务栏中的大小、缩放和视觉表现。

CI 在隔离 Windows 上用 `build.bat` 分别构建前一版本和当前版本，验证默认与自选目录、运行中拒绝安装、
原位修复、升级、旧安装包拒绝降级、启动和卸载后保留测试数据。每用户测试变体只检查本身的安装流程。
跨版本、公共桌面和机器级注册表检查仅在托管环境进行，见[开发指南](../guides/development.md#desktop-release-buildbat-runbat-and-the-installer-lifecycle)。

## 打包

`cicd/desktop/package_desktop.py` 把应用做成自带 Java 运行时的应用目录 `desktop/target/dist/DatacraftLab`
（Windows 上双击 `DatacraftLab.exe`），运行时与 AOT 缓存大小随平台及 JDK 改变：`build.bat` 已包含这一步。

```bash
./mvnw -f desktop/pom.xml -B -ntp package
```

```bash
python3 -B cicd/desktop/package_desktop.py
```

脚本用 jdeps 与 jlink 生成精简运行时，用 jpackage 生成应用目录，然后以专用 `--smoke` 训练模式
生成 JDK 25 的 AOT 缓存（JEP 483/514）；训练过程遍历六个视图的浅深主题，再执行 24 次普通缓存启动检查，
含 12 次新建配置和 12 次恢复配置（六页各两种主题）。每次均确认 AOT 实际生效，标准错误中的未捕获异常也会让检查失败。
默认以每次 ≤ 1500 ms 验收，完整样本写到 `desktop/target/package/startup.json`，不丢弃首次启动或慢样本。
父进程用单调时钟从调用启动器计到观察到首帧日志，包含启动器、JVM 与观察延迟；
应用日志里的 OS 进程年龄只作诊断，避免 Linux 秒级启动基准造成误差。
全部启动都使用 `desktop/target` 下的临时数据目录，不碰 `~/.datacraft`。
打包把同一批 JavaFX 平台 jar 的原生库放入运行时标准目录（Windows `bin/javafx`，Linux `lib`），
复制后的文件逐一与源 jar 比对 SHA-256，清单保存在 `desktop/target/package/javafx-natives.json`，
与启动样本一起上传为 CI 构件。每次启动将 JavaFX 缓存指向测试目录；出现缓存回退即失败，
防止遗漏原生库后仍借助用户目录启动成功，也省去每次启动的资源解压与缓存校验。
首个新配置为复用组建立数据库；复用组从首个样本起明确恢复页面及主题，不依赖机器的系统主题。
jpackage 选项通过 UTF-8 参数文件传递，避免 Windows 非中文环境把中文描述转为通配符后展开。
堆固定为 32/256 MiB；Windows 使用一级 JIT 编译降低启动竞争，Linux 保留默认分层编译。
开发入口、测试及包采用相同的平台策略，权衡和测量条件见 [流畅度](performance.md)。
AOT 缓存按文件时间戳核对应用的 jar：复制或压缩应用目录时保留时间戳；应用正常运行时允许 JVM 回退，
但打包检查使用 `AOTMode=on`，回退不能冒充缓存成功。
诊断机器负载时可传 `--startup-budget-ms 0` 仅记录结果，此模式不代表预算达标，CI 不使用它。
JavaFX 构建含 [版本锁定的无障碍修补](javafx-patch.md)。
构建还用同一版本 JavaFX 将三份主题 CSS 预编译为 `.bss`，保留 CSS 源文件。
[JavaFX 会优先加载相邻的二进制样式](https://github.com/openjdk/jfx/blob/jfx25/modules/javafx.graphics/src/main/java/com/sun/javafx/css/StyleManager.java)，
减少首屏解析；编译错误会阻止构建，完整界面门禁使用相同的生成资源。

## 端到端验证

单元、接口、存储与界面测试都在 `verify` 里，只访问本机测试桩，不连接外部服务。对真实后台的测试带 `e2e` 标签，默认不运行：

```bash
./mvnw -f desktop/pom.xml -B -ntp -Pe2e test
```

它从环境变量读取后台：`DATACRAFT_E2E_ENGINE_URL`、`DATACRAFT_E2E_ENGINE_TOKEN`、
`DATACRAFT_E2E_DATA_DIR`（引擎与测试都能读的目录，用于 `csv-profile` 和 `csv-quality`）、`DATACRAFT_E2E_AIRFLOW_URL`、
`DATACRAFT_E2E_AIRFLOW_USER`、`DATACRAFT_E2E_AIRFLOW_PASSWORD`；没有设置的后台对应的测试会跳过。
CI 在临时 Compose 栈中连接两个后台，单独核对实际执行的[端到端测试](testing.md#端到端)数量。

## 文档

| 文档 | 内容 |
| --- | --- |
| [章程](charter.md) | 目标、对接的后台、约束、非目标与成功标准 |
| [架构](architecture.md) | 分层、包结构、线程模型、数据流、本机数据、错误模型、启动顺序、打包 |
| [界面设计基线](../../design/ui/README.md) | 设计令牌、生成的主题、[界面规格](../../design/ui/SPEC.md)与可浏览的[原型](../../design/ui/index.html) |
| [接口对接](api-integration.md) | 引擎 API 与 Airflow REST API 的请求、认证、错误与轮询 |
| [流畅度](performance.md) | 预算、实测、手段与回归 |
| [JavaFX 修补](javafx-patch.md) | 原生无障碍生命周期与属性契约、来源、构建校验与移除条件 |
| [测试](testing.md) | 测试分层、端到端步骤与约定 |
| [循环工程](loop/README.md) | 每一轮的闭环规则；[计划](loop/plan.md) 与 [记录](loop/log.md) |
