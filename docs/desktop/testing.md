# 测试

## 分层

参数与状态回归覆盖以下稳定契约：

- `ViewContentTest`、`CompactContentTest`、`PipelinesViewTest` 和 `SettingsViewTest` 验证长名称
  不挤走操作、短详情入口可聚焦、打开后保留完整指标与多行诊断，详情控件的可访问文本仍为原文。
  `JobsModelTest`、`OverviewModelTest` 分别控制读取完成顺序，验证切换作业、读取失败、恢复与清空后的历史。
  `RunBarsTest` 与 `FormatsTest` 覆盖负耗时、超大时长、Unicode 预览及只缩略已知计数的规则。

- `PipelinesModelTest`、`PipelinesViewTest` 验证表单与 JSON 往返保留字符串和未知字段，重名键、
  无名值、畸形 JSON、重复 JSON 字段和尾随内容不能提交；表单不能表达的类型、空白值或控制字符保留在
  JSON 模式，修正后可继续切换。作业与流水线使用同一组 `ParamForm` / `ParamRow` 规则。
- `SettingsModelTest` 用可控界面队列与后台响应验证五个连接字段编辑后清除旧结果、改回原值仍丢弃旧回调，
  较早测试不能覆盖较新测试；名称与保存偏好不使连接结果失效，丢弃结果仍正确结束忙碌计数。
- `CacheSyncTest` 验证设置清除缓存后已加载页面同步清空、排队中的初始查询不能恢复旧活动、清除后的新活动
  仍可见且已存储，以及总览清除本机作业历史时保留远端流水线历史。
- `SettingsViewTest` 检查连接字段、等待上限与本机位置都有独立关联标签，普通输入的可访问文本仍为真实值，
  令牌与口令仍为密码框。流水线 JSON 与备注也使用可见关联标签。
- `ThemeContrastTest` 读取实际 CSS，对浅色与深色检查文字和背景：正文与次要文字对每一种底色、状态文字、
  主按钮的三种状态、分段、计数与提示至少 4.5:1，输入提示至少 5.5:1，焦点环至少 3:1。该测试只证明这些配色组合，键盘、控件语义和原生无障碍仍由各自测试验证。

2026-11-05 新增作业查找与质量检查回归：中文名称/说明和类型组合筛选、无匹配空态、
隐藏当前作业时保留编辑上下文、外部跳转恢复选择；重复参数名和有值无名的行在提交前拦截，
切换作业后仍保留这些未完成草稿。真实引擎检查 `csv-quality` 默认失败及显式门槛成功，
核对完整指标与相同文件哈希。该轮验证结果与启动失败见
[2026-11-05 历史复核](../reports/review-2026-11-05.md)。

2026-10-29 新增 13 项桌面回归：用可控的存储队列与界面队列复现口令迟到、旧错误、旧保存、
旧删除、连接选择乱序、并发忙碌状态、跨连接同名作业的历史记录与预设错误，以及 `Error` 导致的部分提交
和清理异常覆盖原始错误；另外两项检查参数输入框和选项的无障碍真实值与独立标签。
测试控制任务的先后次序，不依赖休眠来碰运气；完整证据见
[跨模块复核记录](../reports/review-2026-10-29.md)。

窗口回归还覆盖：小屏幕和缩放后的逻辑工作区、多屏负坐标、断开的显示器、损坏的保存尺寸，
实际窗口越界恢复、最大化前的正常尺寸、853 × 560 窄窗下五个页面的操作按钮，以及快速重复切换动画的缓存恢复。

性能预热逐页等待淡入完成及真实绘制脉冲，首次打开仍受 200 ms watchdog 约束；仅构造页面不算预热。
之后连续导航与长日志滚动保持 50 ms、主题切换保持 100 ms 的停顿门槛，动效始终开启。
日志按每页 100 行遍历全部 1500 行，逐条校验顺序和完整性；分页、末页跟随、阅读位置、
清空/缩短及关闭后的监听器释放另有三项回归。

| 层 | 内容 | 测试类 | 需要 |
| --- | --- | --- | --- |
| 单元 | 退避与轮询（可控的时钟）、格式化、中英文间距、参数目录与作业的运行位置、只取最新值的移交、DAG 图的布局（链、菱形、未知下游、环） | `PollerTest`、`FormatsTest`、`JobCatalogTest`、`GraphLayoutTest` | 只需 JDK |
| 接口 | `EngineClient` 与 `AirflowClient` 对进程内的桩服务器（`com.sun.net.httpserver`，每个请求一个线程）：成功、401 与重新登录、403、404、409、422、503、5xx、等待超时、连接被拒、畸形 JSON、令牌续期、含 `null` 的运行配置、指标的顺序、映射任务的日志、DAG 的形状（任务与下游任务）、关闭时不等待进行中的运行 | `EngineClientTest`、`AirflowClientTest` | 只需 JDK |
| 服务 | 连接监测（正常、令牌错误、调度器异常、不可达后退避与恢复、未配置、切换连接时旧的检查不算数）；作业服务（成功、失败结果、运行数已满、等待超时、停止等待会中断请求） | `ConnectionMonitorTest`、`JobServiceTest` | 只需 JDK |
| 视图模型 | 视图模型对脚本化的后台，界面线程由测试控制的队列代替：切换连接后不留旧数据、预设列表与失败提示、“使用此连接”采用未保存的修改、测试结果不错配、新建中的连接不被清空、日志加载被新的请求取代、先前所选运行的任务不显示、暂停前的轮询不拨回开关、DAG 形状每个只读一次且不显示到别的 DAG 下、总览的结果构成与成功率 | `JobsModelTest`、`SettingsModelTest`、`PipelinesModelTest`、`OverviewModelTest` | 只需 JDK |
| 存储 | `LocalStore` 在临时目录：首次建库、迁移、拒绝更新的结构、设置往返、预设、缓存保留上限、清除；`SecretVault` 加解密往返与密钥文件权限 | `LocalStoreTest`、`VaultPlatformTest` | SQLite（`sqlite-jdbc` 自带本机库） |
| 界面 | 整个窗口对脚本化的后台：六个视图都显示数据（监控视图含引擎负载、组件心跳、延迟折线、运行与等待的任务、资源池）（两个后台的环为正常，甜甜圈的成功率，每条泳道的运行柱，时间线上的 8 个点与按名字列出的 4 次，作业结果的勾与指标数字，流水线的运行柱与 DAG 图）；总览的 ▷ 打开那条流水线的触发面板，点一根运行柱换成那次运行的图；运行中的作业按钮是转动的圆，视图隐藏时停转、回来再转，结果到达后换成叉；点任务卡打开日志，Esc 关闭；浅色与深色都无 JavaFX 警告；重启后窗口位置、大小、主题与上次的视图恢复；预热后、动效打开时切换视图（50 ms）与主题（100 ms）、滚动 1500 行日志都没有超时的停顿。每个视图存为 `desktop/target/ui-snapshots/*.png` | `MainWindowTest` | JavaFX：Windows 直接运行，Linux CI 用 Xvfb |
| 端到端 | 对真实的 `serve-api` 与 Airflow：作业目录、`echo` 中文往返、`csv-profile` 指标、缺参数的失败结果、未知作业、错误令牌；Airflow 登录、健康、版本、三个 DAG 及其形状（与 DAG 文件里的 `chain` 一致）、暂停与恢复、触发 `datacraft_engine_jobs` 并跟踪到成功、任务与日志；整个窗口对真实后台运行作业，流水线视图把最新的运行画成 noop → echo | `EndToEndTest`、`EndToEndWindowTest`（标签 `e2e`） | 运行中的后台，见下文 |
| 无障碍生命周期 | 两平台检查释放后的查询和操作、活动处理器的异常仍传播；Windows 另测真实控件移除、重新挂载和保留的原生文本范围 | `AccessibilityLifecycleTest` | JavaFX；原生 UIA 三项仅 Windows |
| 打包 | 按源 jar 校验原生库，拒绝 JavaFX 用户缓存回退；六视图两主题训练 AOT，随后 12 次新建和 12 次复用配置启动；父进程单调时钟从调用启动器计到首帧日志被观察，包含观察延迟；确认 AOT 使用、无异常且每次 ≤ 1500 ms | `cicd/desktop/package_desktop.py`；脚本逻辑由 `tests/ci/test_package_desktop.py` 覆盖 | JDK 25 的 jlink 与 jpackage，显示器 |
| 安装包 | 默认目录静默安装与卸载登记、启动已安装的应用、运行中拒绝安装、修复、拒绝降级、卸载保留数据目录、自选目录安装与卸载 | `cicd/desktop/verify_install.py`（CI 用机器级安装包，本机用 `--fixture` 每用户变体）；源码契约由 `tests/ci/test_installer.py` 覆盖 | Windows x64、Inno Setup 6 |
| 运行范围与日志 | 0、99、100、101、200、201 个映射实例；缩页、跨页重复、权限丢失、总数变化、旧卡片与同名运行隔离；从任务图按回车读第 101 个映射实例的第 2 次尝试；人工输入等待不能显示正常 | `AirflowClientTest`、`PipelinesModelTest`、`CompactContentTest`、`MonitorModelTest`、`MainWindowTest` | 合成 HTTP 响应，窗口测试需要图形环境 |
| 实时监控 | 引擎状态与 Airflow 导入错误、资源池、全局任务实例的解析与请求参数；提醒规则（失败先于警告、拒绝数只在同一引擎进程内累计）；延迟统计；可见与最小化时的轮询间隔；切换连接清空 | `LiveClientsTest`、`AlertsTest`、`LatencyStatsTest`、`MonitorModelTest`、`MeterAndSparklineTest` | 无需显示器（`MeterAndSparklineTest` 只做布局） |
| 窗口外壳 | 标题栏颜色随主题与高对比度变化；六个视图标签的点按、方向键与快捷键，蓝印对准当前视图，提醒计数不移动其他标签 | `WindowFrameTest`、`ShellContentTest`、`MainWindowTest` | 图形环境；标题栏颜色一项仅 Windows |
| 单实例 | 同一数据目录的第二次启动唤回第一个，另一个目录互不影响，关闭后释放 | `SingleInstanceTest` | 本机文件系统 |

测试代码在 `tests/jvm/datacraft-desktop/java/`（仓库的测试都在 `tests/` 下）。单元到界面测试由
`./mvnw -Pdesktop -pl :datacraft-desktop -am verify` 运行；这个可选反应堆同时运行父工程，
因此包含位于 `tests/jvm/` 下的测试源码格式检查，默认后端反应堆仍不构建桌面。CI 的 `desktop` 矩阵在
Windows 与 Linux/Xvfb 下运行它，用 `cicd/build/check_test_counts.py --project desktop` 核对实际执行数：
Linux 至少 380 项，Windows 至少 386 项。后者另测真实控件、本机文本范围、UIA 属性契约、标题栏颜色与测试目录的清理。各自只运行本平台保险库测试，
`verify` 不运行 `e2e` 测试。测试目录由 `PatientDeletion` 删除：Windows 的扫描程序会短暂打开刚关闭的数据库，
它最多等 5 秒；应用自己没有关闭的文件会一直占用，仍然报失败。通过时把数目写成公开注解；再运行打包脚本，
把界面截图、全部启动样本和原生库来源清单保存为带平台名称的构件。
在本机运行时会在桌面上短暂打开真实窗口，不要关闭它们：窗口一关，JavaFX 就丢弃它的样式，之后的检查会报
`Could not resolve '-dc-…'` 或界面停顿，这不是程序缺陷。调用栈里有 `WindowPeerListener.closing` 就是这种情况。

`CacheSyncTest` 用临时 SQLite 触发器令第二次删除失败，验证两张表都回滚、没有提前发送通知，
随后重试只清一次并保留草稿。窄窗滚动到本机数据区后，`MainWindowTest` 检查刷新和清除按钮边界，
输出 `settings-cache-compact-light.png`。长路径截断与完整无障碍文本分别断言。
并发刷新测试在 UI 队列暂停时连续请求 50 次，检查待处理通知上限和最终计数。另测无关文件、
计数读取失败后恢复、清除前的迟到结果、刷新期间的连接草稿和真实确认框关闭后的焦点。

窗口恢复测试等待初次显示、用户调整尺寸和重新显示后的布局脉冲。分别精确核对保存前原生窗口、
重新打开 SQLite 后的配置、恢复后的原生窗口，包含坐标、宽高与最大化状态。

Ubuntu CI 先运行 `cicd/desktop/prepare-linux.sh`，补齐 `fonts-noto-cjk`、`at-spi2-core`、`dbus-daemon` 与 `unzip`；
验证和打包均在 `dbus-run-session -- xvfb-run --auto-servernum` 下启动，保留无障碍能力且不会留下会话总线。
`unzip` 确保 Maven Wrapper 使用与已锁定校验和对应的 zip 发行包。

本轮新增的回归覆盖：已排到界面队列的旧轮询不能覆盖暂停操作；切换连接会清空日志与续读状态；
成功响应必须为 JSON 对象，空白或非对象响应不能伪装成正常的空结果；HTTP 错误即使没有正文也保留状态码；
最小窗口宽度下，流水线操作可见且页面无需横向滚动；打包训练的 JVM 参数在路径含空格时仍是一个参数。
抽屉关闭过程中重新打开会取消旧动画；较早触发请求的响应不能关闭后来打开的面板；连接切换会关闭旧触发表单。
作业取消用可控请求复现，要求活动记录先于结果通知、重复取消只记录一次，且实际请求被中断。
原生无障碍回归在修补前稳定复现同一空指针；修补后还检查活控件的读写和重新挂载，避免只验证“没有异常”。
HTTP 客户端按需在后台初始化；回归用同步闩锁验证并发请求只创建一个客户端、初始化前取消不发送请求、
初始化中关闭不泄漏客户端，以及初始化失败会完成所有等待者。请求总时限也覆盖初始化等待，过期请求不会迟发。
未连接配置不再为首帧初始化 TLS。
本轮验证与限制见 [2026-12-17 复核记录](../reports/review-2026-12-17.md)。
[2026-12-12 复核记录](../reports/review-2026-12-12.md)，
[L8 循环记录](loop/log.md#l8-启动与原生无障碍专项2026-10-28)保留历史证据；下限不是当前测试总数。

## 端到端

`-Pe2e` 只运行带 `e2e` 标签的测试，后台由环境变量给出（见 [README](README.md#端到端验证)）：

1. 引擎：`java -jar datacraft-cli.jar --command serve-api --host 127.0.0.1 --port 18088`，令牌放在
   环境变量 `DATACRAFT_API_TOKEN` 里；`DATACRAFT_E2E_DATA_DIR` 指向一个本机目录。
2. 引擎与 Airflow：`deploy/scripts/compose-up.sh` 部署的 Compose 栈，引擎 `http://127.0.0.1:8088`，
   Airflow `http://127.0.0.1:8080`，令牌与口令取自 `deploy/compose/.env`。部署里的 DAG 默认是暂停的，
   触发测试会先恢复调度、结束后再暂停。

窗口测试自行触发并等待 `datacraft_engine_jobs` 成功，在新部署上单独运行也不依赖其他测试的顺序。
测试仅应指向可写的测试部署；运行会保留测试 DAG 记录，暂停状态在成功或失败后均恢复。
改动结果区域或界面文字后，推送前至少按第 1 种方式在本机运行一次：窗口测试查找页面上的实际文字，`verify` 不包含它。
CI 的 `images` 作业先验证 Compose 的单次运行与备份恢复，再通过 D-Bus 和 Xvfb 运行
`-Pe2e clean test`。窗口打开总览、流程、监控、作业，等待实际任务图、引擎状态与默认资源池。
`--project desktop-compose` 要求至少 12 项实际执行（引擎 7、Airflow 4、原生窗口 1），任何跳过都失败。
调度器将测试资源中的两份合成 CSV 写入一次性数据卷。客户端只传引擎侧路径，
核对文件摘要、画像行列数、质量拒绝和精确阈值放行。API 始终以非特权用户只读挂载，测试栈退出时移除卷。

完整桌面门禁使用与打包程序相同的 32 MiB 初始堆、256 MiB 最大堆，包含大日志与动效检查。
截图直接填充 PNG 编码需要的像素数组。系统主题观察器使用弱引用，避免跨窗口持有已关闭场景。
Windows 工作流即使从 Git Bash 运行也使用 `mvnw.cmd`，确保冷缓存下载的是校验值对应的 ZIP。

Windows 的受限运行环境若在进入测试前报 `Unable to establish loopback connection`，先检查完整原因。
本轮可用只含 JDK 的 `Selector.open()` 复现 `UnixDomainSockets.connect0` 的 `Invalid argument: connect`，
普通 TCP 监听正常；仅把测试子进程的 `TEMP` / `TMP` 指向项目内专用临时目录后，选择器、HTTP 服务和
真实引擎测试均通过。无需更改系统设置或关闭安全能力；这类启动失败不算测试通过，诊断和清理记录见 L7。

每次的结果记在 [循环记录](loop/log.md)。

## 约定

- 单元到界面测试只访问本机测试桩，不连接外部服务或真实后台，不读写用户的 `~/.datacraft`（应用的数据目录指到临时目录）。
- 不依赖等待时间：轮询与退避用可控的时钟推进；界面测试等待的是界面上的条件，十秒为上限。
- 截图与布局验证等待三个真实 JavaFX 脉冲，不把三个空的 `runLater` 回调当作已经完成布局。
- 要在动效打开时测的界面测试，经设置项打开动效（`reducedMotion(false)`）：每次写设置（包括导航时记住
  上次的视图）都会重新应用这个设置项，直接改 `Motion` 只能维持到下一次导航。
- 每个缺陷先写一个能复现它的失败测试，再修复。
- 构建零警告：编译、测试 JVM 与 JavaFX 运行时都不得输出警告（JavaFX 的本机访问通过
  `--enable-native-access=javafx.graphics,ALL-UNNAMED` 显式授权）；界面测试把 JavaFX 记录的警告当作失败。
- 每个窗口测试结束时还核对 FX 线程未捕获的异常；原生回调或事件异常会让 JUnit 失败，不能只打印到标准错误。
- 构建的 AOT 训练保留 HotSpot 对 JFR 事件类及动态 JDK 代理的已知排除提示；这些类不进入缓存。
  仅识别完整匹配的信息；虚拟线程 Start / End 事件的 `Not in loaded state` 只有在同一训练日志
  确认同一个类也因 `JFR event class` 排除时才接受。未配对、其他类、错误状态及其他训练警告失败，
  所有排除仍完整输出。正常缓存启动仍拒绝全部警告，并确认实际使用 AOT。
  原因见 [OpenJDK 25 的缓存排除实现](https://github.com/openjdk/jdk/blob/jdk-25-ga/src/hotspot/share/classfile/systemDictionaryShared.cpp#L235-L280)。

### 原生性能测量的指针前置条件

整窗性能测试在计时前把物理指针移入窗口内容区并等待界面稳定。Windows 标题栏按钮的系统提示会在
`GetMessageW` 内同步执行淡入动画（经 WPR 和匹配的微软符号确认），其 `SleepEx` 会阻塞界面消息。
测试继续启用应用动画、窗口装饰和无障碍，导航/日志 50 ms、主题 100 ms、首次绘制 200 ms 均保持不变；
这项前置条件避免共享桌面上遗留的指针位置影响应用操作场景。详见 [本轮诊断](../reports/review-2026-10-29.md)。
