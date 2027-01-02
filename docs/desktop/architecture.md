# 架构

## 分层

```
┌──────────────────────────── ui ────────────────────────────┐
│ shell（窗口、顶栏、通知）  views（总览、作业、流水线、监控、活动、设置）│
│ components（状态环、运行柱、DAG 图、时间线、参数编辑器…） theme（CSS、字体、图标）│
└───────────────▲──────────────────────────────▲─────────────┘
                │ 属性绑定（只在 FX 线程）        │ 用户操作
┌───────────────┴────────── viewmodel ──────────┴────────────┐
│ 每个视图一个 ViewModel：JavaFX 属性 + 命令；不引用任何控件         │
└───────────────▲──────────────────────────────▲─────────────┘
                │ CompletableFuture（后台完成，结果回到 FX 线程）   │
┌───────────────┴─────────── service ──────────┴─────────────┐
│ ConnectionMonitor（健康与延迟）  JobService  PipelineService     │
│ Poller（只为可见视图轮询、失败退避）  ActivityLog                 │
└───────▲───────────────────────────────────────────▲────────┘
        │                                           │
┌───────┴──────── api ────────┐   ┌──────────── store ────────┴───┐
│ HttpTransport（java.net.http） │   │ LocalStore（SQLite，单线程）     │
│ EngineClient  AirflowClient   │   │ Settings / Profiles / Presets   │
│ 记录类型的模型、ApiError       │   │ RecentRuns / Activity  Vault     │
└───────────────────────────────┘   └─────────────────────────────────┘
```

依赖只向下：`ui → viewmodel → service → api / store`；`api` 与 `store` 互不依赖，也不依赖 JavaFX
（`store` 除外的所有下层都可以在没有 JavaFX 工具包的单元测试里运行）。组合根是 `app.AppContext`：
它创建全部服务并交给视图；测试用同一个组合根，只把后台换成进程内的桩服务器、数据目录换成临时目录。

## 包结构

| 包 | 职责 |
| --- | --- |
| `desktop` | `Launcher`（`main`：检查运行环境，`--smoke`，开始并行打开本机数据，再启动 JavaFX）与 `DesktopApp`（`Application`：窗口、启动计时、首帧后的工作） |
| `desktop.app` | `AppContext` 组合根、`AppPaths`（`~/.datacraft` 的位置）、`Preferences`（启动时读入内存的设置，后台写回）、`Logging`（日志文件与格式）、`BuildInfo`（产品名与构建写入的版本）、`SingleInstance`（每个数据目录一个进程：锁、唤回窗口与安装程序检测的互斥体） |
| `desktop.api` | `HttpTransport`、`EngineClient`、`AirflowClient`、模型记录（`EngineModels`、`AirflowModels`）、`RunTone`（五类状态）、`ApiError` 与 `ApiException` |
| `desktop.store` | `LocalStore`（连接、迁移、写入串行化）、`SettingsRepository`、`TriggerRepository`、`ProfileRepository` 与 `Profile`、`PresetRepository`、`RecentRunRepository`、`ActivityRepository`、`SecretVault`（`DpapiVault`、`FileKeyVault`） |
| `desktop.service` | `Session`（当前连接与两个客户端）、`ProfileService`（连接配置、测试连接、内存中的秘密）、`ConnectionMonitor` 与 `BackendStatus`、`Poller` 与 `Ticker`（含失败退避）、`JobService`、`PipelineService`、`TriggerService`、`MonitorService`（监控的实时数据：引擎状态、运行与等待的任务、资源池、导入错误，各部分独立成败）、`JobCatalog`（已知参数）、`ActivityLog`、`Messages`（出错时的说明） |
| `desktop.viewmodel` | `StatusModel`、`OverviewModel`、`JobsModel`、`PipelinesModel`、`MonitorModel`、`ActivityModel`、`SettingsModel`；`Alerts`（由后台状态与实时数据推出的提醒，纯函数）、`LatencyStats`（延迟与可用性）；`ParamRow`（可观察参数行）、`ParamForm`（共享参数构造与收集规则）、`DagRow`、`Labels`（状态与类型的中文名）、`Visibility` |
| `desktop.ui.shell` | `MainWindow`、`Navigator`（视图切换与懒加载）、`WindowFrame`（把系统标题栏涂成页面底色）、`TopBar`（视图标签、连接与刷新）、`ViewTabs`（六个视图、滑动的蓝印与提醒计数）、`ConnectionSwitch`（两端状态与切换连接）、`Toasts`、`Drawer`（侧滑面板）、`Dialogs`、`AppIcon` |
| `desktop.ui.view` | 六个视图（含 `MonitorView`），各自只做布局与绑定；`Segments`（运行柱的高度、提示与选择键）、`RunTimes`（开始时间和本地、UTC 核对） |
| `desktop.ui.component` | 布局：`Page`（每一页的唯一布局：居中的一列区块、标题与纸页，视图不自定宽度、间距和底色）；图形：`StatusRing`（状态环）、`Donut`（结果构成）、`RunBars`（运行柱）、`TimeStrip`（最近运行的时间线）、`TaskGraph` 与 `GraphLayout`（DAG 图及其纯函数布局）、`RunMark`（勾与叉）、`BusyRing`（等待中的转圈）、`Sparkline`（延迟折线）、`Meter`（容量格与容量条）；日志：`LogPager`（每页 100 行、末页跟随、关闭释放监听）；表单：`ParamEditor`、`EmptyState`、`Rows`（短列表的就地更新）、`Controls`（含提示用的 ⓘ 与标签片）、`Icons`（`Glyph` 枚举的线条图标）、`Tones` |
| `desktop.ui.theme` | `ThemeManager`（浅色、深色、跟随系统）、`Fonts`（中文用系统字体，数字用内置 Barlow）；样式表 `base.css`，以及由 `design/ui/build.py` 从设计令牌生成的 `light.css`、`dark.css` |
| `desktop.ui` | `Motion`（全部动效与“减少动效”）、`FxWatchdog`（FX 线程停顿监测） |
| `desktop.util` | `Fx`（FX 线程的执行器）、`Latest`（只移交最新值）、`Lists`（按主键就地更新）、`Maps`（保序、可含 null 的不可变副本）、`Formats` |

## 线程模型

- **FX 线程**只做布局、绑定与动画。任何网络、磁盘、JSON 解析与加解密都不在这里执行；视图模型只经
  `Executor ui`（应用里是 `Fx.UI`）改动属性与列表，后台线程需要的选择（所选 DAG、运行）另存为 `volatile` 副本。
- **网络：**一个共享的 `HttpClient`（HTTP/1.1，连接复用，连接超时 3 s），执行器是虚拟线程；
  每个请求都有自己的总时限（读接口 10 s；作业运行由用户设定，默认 30 min，可取消）。
- **本机存储：**一个名为 `datacraft-store` 的单线程执行器持有唯一的 SQLite 连接，所有读写排队执行，
  因此没有锁竞争；数据库用 WAL 模式。事务遇到 SQL、运行时异常或 `Error` 均回滚；回滚或关闭的异常
  附在原始错误上。只有提交或回滚成功后才恢复自动提交，清理失败的连接关闭后不再复用。
- **调度：**一个单线程的 `ScheduledExecutorService` 只负责“到点”，到点后把请求交给上面的执行器。
- **回到界面：**服务返回 `CompletableFuture`，`Poller` 经 `Latest` 和指定的界面执行器交付结果：
  新结果到达时若旧结果尚未应用则直接替换，不会堆积。实际应用时再次检查轮询代次，已排入界面队列的旧响应
  在停止或重启后同样作废，不能覆盖暂停操作或新连接的状态。
- **连接与草稿：**`ProfileService` 在用户发起选择时分配代次，保存并启用是一个操作；较早的解密、
  保存或删除回调不能抢回较晚选中的连接。设置表单按打开代次接收结果，口令字段还记录输入修订，
  后到的已存口令不能覆盖新输入。连接测试另有独立代次：修改引擎地址、令牌、Airflow 地址、用户名或口令
  立即清除旧结果；开始新测试也使前一测试失效。回调同时核对表单与测试代次，即使输入改回原值也不能
  接收旧结果；名称与“加密保存”不影响连接测试。并发操作按计数管理忙碌状态。作业预设和最近运行同时核对选择代次，
  即使新旧连接具有同名作业，旧回调也不得写入新视图。流水线列表的逐条读取固定在开始时的连接上，切换后不再继续。
- **侧滑面板：**面板持有当前内容及一个可取消的动画；重新打开时释放旧内容并停止旧动画。
  触发请求提交和回调时均确认表单仍属于当前面板，关闭或切换连接后的旧表单不能继续操作新界面。

参数表单用 `Label.labelFor` 关联名称与控件。输入框的可访问文本保留实际输入，选项保留当前选择与默认值，
不能用静态 `accessibleText` 把这些内容覆盖成参数名；作业、流水线触发表单及设置共用这一约束。
`Controls.labelFor` 负责普通字段的关联，令牌与口令继续使用 `PasswordField`。

`Controls.compactLabel` 约束单行内容，`Formats.preview` 与 `compactMetric` 只生成显示摘要；模型保留原值。
`Controls.details` 在点击时读取最新完整内容，交给 `Dialogs.details` 的只读文本区滚动、选取和复制全文。
详情可用键盘打开，可访问文本仍是实际内容，不能用标题覆盖。`RunBars` 以浮点毫秒计算比例并将负耗时按零处理，
避免极端 `Duration` 的整数毫秒溢出或非有限柱高。

## 作业目录与参数状态

`JobsModel` 持有后台的完整作业目录、当前选择和每个作业的草稿、结果及等待句柄；`JobsView` 只派生
供列表显示的筛选结果。搜索同时匹配作业名和本地中文摘要，再与类型条件组合。刷新可见列表时抑制
由列表重建引发的选择事件；当前作业被筛掉时只显示提示，不清空或替换右侧上下文。清除筛选恢复
当前选择的高亮，总览跳转到指定作业时先清除筛选。筛选不发起后台请求。

切换作业立即清除上一作业的历史并进入读取状态；历史回调同时核对选择代次与查询代次，旧成功或失败都不能
改写新选择。同一作业刷新失败保留已经读取的记录，显示明确的读取错误；重新显示视图或手动刷新可再次读取。

草稿以逐行不可变快照保存参数定义、原始键和值，切换作业时重新构造可观察行。因此尚未命名、重名
或完全空白的行也能保留，不会在转成请求参数映射时被合并。运行和保存预设前先检查键结构：去除
键两端空白后不得重复，有值的行必须有键；运行另检查必填参数，预设可以保留为不完整模板。
通过校验后才生成请求或预设的键值映射，空白值沿用后台默认值；`delimiter` 是例外，空格与制表符是有效的分隔符，
制表符可写作 `\t`。预设应用还要核对所属作业名，
异步读取仍遵守连接与选择代次约束。逐行草稿仅保留在当前会话内，持久预设仍使用既有存储结构。

作业与流水线通过独立的 `ParamRow` 和 `ParamForm` 共享这些参数规则，`ParamEditor` 不依赖
`JobsModel` 的嵌套类型，流水线也不再自行拼接可能覆盖重名行的映射。`ParamForm.rows` 保留已知参数的
目录定义，并为未知键构造可编辑行；请求协议与持久预设格式不变。

流水线的 JSON 模式只接受单个对象，拒绝重名字段和对象后的额外内容；空白输入表示空配置。
切回表单必须能无损往返：键非空且无需去除两端空白，值为非空白字符串，键和值均不含控制字符。
数字、布尔、`null`、数组、对象及空白值继续留在 JSON 模式；不能转换或解析失败时保留原文并显示原因。
可转换的未知键和值也会保留，已知参数的目录说明继续可用。表单转 JSON 与提交都先执行共享的键结构校验。

## 数据流：一次轮询

```
Poller 到点 ──► PipelineService.dags()  （后台）
                   │ AirflowClient：带 JWT 的 GET /api/v2/dags
                   │ 401 ──► 重新 POST /auth/token 一次 ──► 重试
                   ▼
              List<Dag>（不可变记录）
                   │ Latest → Fx.UI
                   ▼
PipelinesModel.applyDags(...)：按 dag_id 就地更新 ObservableList（只改变化的行）
                   ▼
Rows 只更新变化的流水线泳道
```

失败时 `Poller` 拉长间隔：连续失败后依次是基础间隔的 1、2、4 倍，最长 30 s；视图显示最近一次成功的数据
并标注“数据停在”那次成功的时间（不是今天的写明日期），恢复后立刻刷新。窗口最小化时所有轮询暂停，还原时立即刷新一次。

## 触发与核对

`TriggerService` 按连接和 DAG 互斥，`TriggerRepository` 在发出请求前以事务占用待核对 ID。
已有条目阻止再次写入 Airflow。键按配置 ID、Airflow 地址、用户名和 DAG 隔离，字段分别编码以避免分隔符歧义。
值只有随机运行 ID，配置、备注和服务端错误正文不进入待核对记录或活动。界面、日志和网络调用使用同一原连接。
只有核对匹配、明确拒绝或用户确认停止核对时才按原 ID 条件删除。删除连接在同一事务清理对应键。

保留现有 `settings` 表和 SQLite 版本，普通设置读取排除 `airflow.pending.*`。意外退出即使发生在事务提交
与 POST 之间，也保守地要求核对。不同设备、不同配置、删除数据或改用不识别这些键的旧客户端没有共享去重保证。
活动记录是历史，核对来源是待确认 ID 和服务端结果。核对确认触发并不意味着任务执行成功。

## 本机数据（`~/.datacraft/`）

| 文件 | 内容 |
| --- | --- |
| `datacraft.db` | SQLite：设置、连接配置、参数预设、最近运行（缓存）、活动记录（缓存） |
| `vault.key` | 非 Windows 系统上加密秘密用的密钥，权限只对当前用户开放，写完整之后才取这个名字（Windows 使用 DPAPI，没有这个文件） |
| `logs/desktop-0.log` | 应用日志（`-0` 最新，单个 1 MB、保留 3 个），含启动各阶段的时间，不含秘密 |
| `instance.lock`、`activate` | 单实例：运行中的应用锁住前者；再次启动时写后者请它把窗口提到最前，然后退出 |
| `tmp/` | JDK 的 NIO 管道在 Windows 上创建的 AF_UNIX 套接字（随建随删）。有的机器上系统 TEMP 目录放不下这类文件，HTTP 客户端会因此无法创建，所以应用把 `jdk.net.unixdomain.tmpdir` 指到这里 |

可用环境变量 `DATACRAFT_DESKTOP_HOME` 改到其他目录（测试与便携使用）。表结构由 `PRAGMA user_version`
记录版本，启动时按顺序迁移；缓存类数据有保留上限（最近运行每个配置 200 条且不超过 14 天，活动记录 500 条），
“设置 → 本机数据”显示所有连接合计的运行数与活动数。两个计数来自同一条只读查询。
应用占用仅在后台读取 SQLite 主文件、WAL、SHM、回滚日志、密钥文件及三份标准轮转日志的大小，
避免递归扫描自定义目录。刷新按钮和窗口快捷键共用一次在途读取，后续请求合并为一次补读。
计数与大小同时交付，失败时分别显示不可用状态。清除提交前的迟到结果丢弃，随后重新采样。
目录预览保留完整路径供聚焦、复制和无障碍读取。

`LocalCache` 将两个删除放在同一笔 SQLite 事务内。并发的清除请求复用进行中的操作。
任一删除失败时整体回滚，界面提示重试，已加载的记录保留。外部 PostgreSQL 的可选汇总与本机缓存独立。

清除事件只在数据库删除提交成功后发出，并由视图模型转到 FX 线程同步已加载的活动页、作业最近运行
与总览；旧查询代次随之失效，不能把已删除记录重新显示。总览重算本机作业统计并保留远端流水线历史。
活动新增通知也在写入提交后按存储顺序交付，因此清除后新产生的活动仍保留。连接、参数预设与设置不属于缓存。

`OverviewModel` 区分本机历史读取失败与成功的空列表：失败时保留本连接上次读到的作业记录，重算统计并单独提示，
不影响 Airflow 数据的独立更新；成功的空列表则清空本机记录。切换连接或清除缓存也丢弃这份回退数据。

## 错误模型

`ApiException` 携带 `ApiError`：`UNREACHABLE`（连接被拒、DNS、连接超时、证书或协议不符；请求没有发出）、
`INTERRUPTED`（已发出后连接中断，或网关返回 502、503、504；结果未知）、`TIMED_OUT`（已发出，时限内没有回答；
服务端可能仍在处理，作业运行就是这样）、`UNAUTHORIZED`（401）、
`FORBIDDEN`（403）、`NOT_FOUND`、`BUSY`（引擎 503，带 `Retry-After`）、`THROTTLED`（429）、
`REJECTED`（400/409/413/422，附服务端说明）、
`SERVER`（5xx）、`PROTOCOL`（无法解析的响应）。作业失败（引擎返回 500 与结果体）不是异常，而是状态为 FAILED
的 `JobResult`。界面按错误种类给出原因与下一步，例如“令牌不正确：在设置里更新引擎令牌”。

## 启动顺序

1. `Launcher` 确认 Java 不低于 25、JavaFX 可用，否则打印一行原因并退出（退出码 2）。
2. `Launcher` 初始化 `~/.datacraft` 与日志，另起线程打开 SQLite 并迁移、读入设置、创建各服务，
   同时启动 JavaFX 工具包；两者大约同时就绪。打不开本机数据（例如结构比应用新，
   或数据目录无法写入）时，窗口只显示原因并退出。
3. 按屏幕可用区域计算初始尺寸或修正保存的位置，显示窗口与外壳并直接呈现首个视图；
   其余视图首次打开时才创建（懒加载）。后续切换才淡入，快速再次切换会停止旧动画并恢复原缓存策略。
4. 等待第一个布局脉冲结束，在下一脉冲记录首帧；这个软件计时点不等于显示器的物理呈现时间。
5. 随后绘制图标、恢复上次连接（失败时以通知说明原因）并启动健康检查；3 s 后启用 `FxWatchdog`。各阶段的 OS 进程年龄估计写入日志。

入口、日志配置、存储开始及后续阶段同时记录进程累计 CPU 时间，便于区分实际计算与启动等待；
入口观测保留当时的时间，不把稍后的日志配置时间误记为进入 `main` 的时刻。
Linux 的 `ProcessHandle.startInstant` 依赖秒级系统启动基准，不能用该估计测量毫秒。
打包父进程从调用启动器前用单调时钟计时，每 5 ms 观察首帧日志，向上取整到毫秒；
启动器、JVM、日志刷新和观察延迟都包含在内。成功、失败或超时后均停止观察线程。

HTTP 客户端及 TLS 仅在首次请求时由后台虚拟线程创建，多个请求共享同一初始化结果。
初始化前取消不会在客户端就绪后发出过期请求；关闭会拒绝等待者，并关闭迟到的客户端与自有执行器。
无连接的首帧不再为网络初始化等待；实际连接的第一批请求承担这项开销，界面不阻塞。

## 打包

`cicd/desktop/package_desktop.py` 在 `package` 之后生成应用目录：jdeps 找出应用与依赖用到的 JDK 模块，
jlink 生成只含这些模块与本平台 JavaFX 模块的运行时，jpackage 把应用 jar、依赖与运行时做成
`DatacraftLab`（Windows 上是 `DatacraftLab.exe`），版本取自唯一版本来源（[版本管理](../versioning.md)）。JavaFX 模块先经过版本与校验和锁定的
[无障碍生命周期与 Windows 属性契约修补](javafx-patch.md)，不修改依赖缓存。
平台 jar 内的原生库还需独立安装到 JavaFX 的 JRT 加载位置：Windows `runtime/bin/javafx`，
Linux `lib/runtime/lib`。jlink 只保留 jar 资源，不会完成这一步；缺失时 JavaFX 会解压和校验
用户缓存。脚本拒绝越界条目、重复库和运行时文件覆盖，jpackage 复制后按源 jar 的 SHA-256
再次验证；启动门禁拒绝缓存回退，确保交付物自身完整。
随后以隔离的 `--smoke` 训练模式遍历六视图及两种主题，生成 AOT 缓存
（`-XX:AOTCacheOutput`），把 `-XX:AOTCache=$APPDIR/datacraft.aot` 写进启动器的配置。
最后执行 12 次新配置和 12 次复用配置启动，后者覆盖六个已保存页面和两种主题；每次都确认 AOT 类实际生效，
耗时按[时间检查的规则](performance.md#时间检查的规则)判定。CI 的 build 阶段在 Linux（Xvfb，`app-image`）与 Windows（`build.bat` 内）执行同样的步骤。

Windows 安装包由 `build.bat` 生成：`cicd/desktop/build_installer.py` 用 Inno Setup 把应用目录编译为
`dist/Setup.exe`（[deploy/windows/installer.iss](../../deploy/windows/installer.iss)）。机器级安装，默认位置
`C:\Program Files\DatacraftLab`，开始菜单与“已安装的应用”中的名称是“数艺工坊”；再次运行同一版本是修复，
较低版本拒绝覆盖较高版本，应用运行时（它持有 `SingleInstance.MUTEX`）安装与卸载都会提示先关闭。
安装与卸载只写安装目录、快捷方式与卸载登记，`~/.datacraft` 保留。生命周期检查见
[开发指南](../guides/development.md#desktop-release-buildbat-runbat-and-the-installer-lifecycle)。

## 监控与提醒

`PipelinesModel` 将所选运行的实例列表和总数一同交给任务图。返回结果须同时匹配 DAG 和运行；
运行列表、任务实例的故障分别记录，列表刷新不会冲掉实例读取错误。任务图保留卡片与焦点，但每次都更新
卡片可见目标，即使新旧页的值相等。日志入口只接受当前页的实例对象。
已打开日志绑定连接、DAG、运行、任务、映射序号和尝试次数。新页缺少该尝试或任务页读取失败时关闭抽屉，
切换作用域清空内容、废弃在途日志。任务图与全局监控使用独立的读取预算，见[接口约定](api-integration.md)。

`MonitorModel` 随窗口创建，而不是随视图：视图标签上的提醒计数需要它。视图在屏幕上时每 5 s 读取一次（节能 15 s），
离开时每 60 s，窗口最小化时停止；一次读取由 `MonitorService.live()` 并行发出四个请求（引擎 `/status`、
Airflow 的任务实例、资源池、导入错误），各部分独立成功或失败。失败时保留该部分上次的值，
提供可打开的原因并合并为一条提醒。旧引擎的 404 清空状态和版本，仍按兼容模式处理。
两端健康状态与采样历史在同一把锁内更新，发布整份快照前先同步两个状态标记。最小化时切换配置仅清空数据，
恢复窗口后才重新轮询。组件行复用同一个控件，折线直接跟随采样序列更新。
`ConnectionMonitor` 另外记录每个后台最近 120 次检查（时间、状态、延迟），供延迟折线与可用性；
Airflow 最近一次健康检查的组件心跳也随快照交付。组件行与连接摘要使用同一采样时间判断心跳是否可信。
分页数据在客户端验证标识、数量与上限，服务层保留任务、资源池、导入错误各自的成功或失败状态。
视图模型只用有效页更新该区的行，覆盖提醒只适用于本次有效页，读取失败改为标明未更新。
`Alerts.of` 是纯函数：输入两个后台状态、最近一次实时数据
与最近 10 分钟内被拒绝的运行数，输出按失败、警告排序的提醒；拒绝数只在同一个引擎进程内（`startedAt` 相同）
按计数器的增量累计，引擎重启后从零开始。Airflow 版本每个连接读取一次，失败时下次读取重试；
切换连接会清除全部实时数据、提醒与版本，旧连接的迟到结果按代次丢弃。
