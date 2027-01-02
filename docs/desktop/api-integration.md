# 后台接口的对接

所有请求经 `api.HttpTransport` 发出：一个共享的 `java.net.http.HttpClient`（HTTP/1.1、连接复用、
连接超时 3 s、虚拟线程执行器、不跟随重定向），每个请求单独设总时限，包含首次后台初始化的等待。
客户端按需创建；并发请求共享初始化，取消、超时或关闭后的请求不会迟发。请求不带 `Origin` 头
（引擎 API 对带 `Origin` 的运行请求一律返回 403）。响应体用 Jackson 在后台线程解析成不可变记录；
未知字段忽略，所需字段缺失视为 `PROTOCOL` 错误。

## 引擎 API（`EngineClient`）

接口与语义以 [design/data-contracts.md](../../design/data-contracts.md) 的 “HTTP status contract” 为准。

| 方法 | 请求 | 成功 | 映射 |
| --- | --- | --- | --- |
| `health()` | `GET /health`（不带令牌） | 200 `{"status":"UP","service":"datacraft-api"}` | `EngineHealth(up, latency)` |
| `status()` | `GET /status` | 200 版本、启动时刻、已运行时长、作业数、并发上限、运行计数与正在运行的作业 | `Status(version, startedAt, uptime, jobs, maxConcurrentRuns, started, succeeded, failed, rejected, active)`；没有该路由的旧引擎得到 404 → `NOT_FOUND`，监控视图只说明“不提供运行状态”，不算故障 |
| `jobs()` | `GET /jobs` | 200 `{"jobs":[{"name","description"}]}` | `List<JobInfo>` |
| `run(name, params, timeout)` | `POST /jobs/{name}/runs?k=v…` | 200 结果体；500 同样的结果体 | `JobResult(jobName, status, message, metrics)` |

- 令牌：`Authorization: Bearer <token>`，用于 `/status` 与 `/jobs` 下的请求。
- 作业名逐段按 UTF-8 百分号编码。服务端从原始路径严格解码一次：非法 UTF-8 返回 400 `invalid_request`，
  不替换成 U+FFFD 后查找作业；合法中文与 U+FFFD 可正常匹配，路径中的 `+` 保持字面值，`%2520` 只解为 `%20`。
- 参数：作为查询串发送，键与值都按 UTF-8 百分号编码（空格编码为 `%20`，不用 `+`）；`lifecycle`
  是请求自身的参数，不作为作业参数发送。
- 运行是同步的：请求一直等到作业结束。总时限默认 30 min，可在设置里调整；超过时限是 `TIMED_OUT`，
  不是“无法连接”。“停止等待”与超时取消的都是客户端的等待，作业在服务端继续，界面与活动记录如实说明这一点。
  关闭窗口时仍在等待的运行同样被取消，应用不会为它挂着不退出。
- 状态码：401 → `UNAUTHORIZED`（令牌缺失或错误）；403 → `FORBIDDEN`；404 `unknown_job` → `NOT_FOUND`；
  503 `busy` → `BUSY`（附 `Retry-After`，界面提示“运行数已满，稍后再试”，不自动重试，避免重复运行）；
  429 → `THROTTLED`；400 与 413 → `REJECTED`；其他 5xx 且没有结果体 → `SERVER`。
- 请求没有发出（客户端无法创建、地址或头部不合法）是 `UNREACHABLE`；已经发出而连接中断是 `INTERRUPTED`，
  证书未通过或对方不是 https 服务时请求没有发出，仍是 `UNREACHABLE`，
  作业是否运行未知，活动记录写“结果未知”，不写失败，也不自动重发。
- 引擎 `/status` 缺少运行列表、启动时间或必需计数，计数越界、为负或并发上限为零时，按协议异常处理，
  保留上次有效状态并提醒。404 表示旧引擎，清空状态和版本。Compose 演练还会用真实凭据核对监控请求与计数恒等式。
- 指标值在协议里是字符串（如 `"rows":"2"`），界面按键名格式化：`durationMillis` 显示为时长，
  `bytes` 显示为大小；`rows`、`columns`、`expectedRows`、`blankCells`、`blankRows`、`duplicateRows` 不到一百万时按千分位写全，更大的缩写为万、亿或科学计数法。
  “结果详情”保留完整消息与全部原始键和值，复制不使用缩写后的显示值；未知指标不按计数猜测转换。

## Airflow REST API v2（`AirflowClient`）

部署目标为 3.4.1。桌面保留 3.3.2 的接口回归，包括 `awaiting_input`。
这项兼容性不改变[部署安全下限](../guides/airflow.md#security-fixes-over-the-constraints)。

接口取自 `apache/airflow:3.3.2` 镜像内的 OpenAPI 定义（`v2-rest-api-generated.yaml` 与 FAB 的
`v2-fab-auth-manager-generated.yaml`）。

| 方法 | 请求 | 用途 |
| --- | --- | --- |
| `login()` | `POST /auth/token` `{"username","password"}` → 201 `{"access_token"}` | 换取 JWT |
| `health()` | `GET /api/v2/monitor/health`（不需认证） | 元数据库、调度器、触发器、DAG 处理器的状态与心跳 |
| `version()` | `GET /api/v2/version` | 版本号 |
| `dags()` | `GET /api/v2/dags?limit=100&order_by=dag_id&exclude_stale=true` | DAG 列表 |
| `setPaused(dag, paused)` | `PATCH /api/v2/dags/{dag_id}` `{"is_paused":…}` | 暂停或恢复调度 |
| `runs(dag, limit)` | `GET /api/v2/dags/{dag_id}/dagRuns?limit={limit}&order_by=-run_after` | 泳道最多 20 次，选中后最多 25 次 |
| `tasks(dag)` | `GET /api/v2/dags/{dag_id}/tasks` → `{"tasks":[{"task_id","task_display_name","downstream_task_ids","operator_name"…}]}` | DAG 的形状：任务与下游任务，画成流水线视图的图；每个 DAG 每个连接只读一次 |
| `trigger(dag, id, conf, note)` | `POST /api/v2/dags/{dag_id}/dagRuns`，含 `dag_run_id`、`logical_date: null`、`conf` 和可选 `note` | 发送一次意图，认证续期保留请求体 |
| `triggeredRun(dag, id)`、`run(dag, id)` | `GET /api/v2/dags/{dag_id}/dagRuns/{dag_run_id}` | 只核对指定 ID，无需依赖近期列表；所选运行已不在近期列表而尚未结束时，按 ID 跟踪到结束 |
| `taskInstances(dag, run)` | `GET /api/v2/dags/{dag_id}/dagRuns/{run_id}/taskInstances?limit=100&order_by=id[&offset=…]` | 所选运行的任务状态与可见总数 |
| `importErrors()` | `GET /api/v2/importErrors?limit=50&order_by=-timestamp` | 首屏与可见总数，含解析失败的文件、时间与堆栈 |
| `pools()` | `GET /api/v2/pools?limit=50&order_by=name` | 首屏与可见总数，含总数、运行、排队、已调度、延后和空闲槽位，`slots` 为 -1 表示不限 |
| `activeTasks()` | `GET /api/v2/dags/~/dagRuns/~/taskInstances?limit=50&order_by=-start_date&state=running&state=queued&state=scheduled&state=deferred&state=up_for_retry&state=up_for_reschedule&state=restarting&state=awaiting_input` | 当前连接可见的任务首屏与 total_entries（`~` 表示任意 DAG 与运行） |
| `log(dag, run, task, map_index, try, token)` | `GET …/taskInstances/{task_id}/logs/{try_number}?full_content=false[&map_index=…][&token=…]`，`Accept: application/json` | 分段读取日志，`continuation_token` 取下一段；映射任务带上 `map_index` |

- 每次新提交分配 `manual__datacraft_<UUID>`。核对两处返回的 DAG、运行 ID、手动类型、已知运行状态和有效
  `run_after`。丢失回执、5xx、409 或无法验证的成功响应，最多自动读一次原 ID。409 本身不能确认。
  读到 403、404、错误身份或非法内容仍待确认。人工核对也只读。登录失败、请求没有发出（`UNREACHABLE`）、写请求明确
  收到 400、401、403、404、422 或 429 才按未触发处理。触发面板在结果到达之前已关闭时，结果以通知说明。收到 401 最多重新登录一次，发送前复核原连接。
  参考 Airflow 3.3.2 的[请求结构](https://github.com/apache/airflow/blob/3.3.2/airflow-core/src/airflow/api_fastapi/core_api/datamodels/dag_run.py#L206-L243)
  和[触发路由](https://github.com/apache/airflow/blob/3.3.2/airflow-core/src/airflow/api_fastapi/core_api/routes/public/dag_run.py#L715-L766)。
- 列表仍按 `run_after` 排序。时间线和开始时间只使用 `start_date`，没有实际开始时不推算耗时或生成纪元时间。
  详情展示原始时刻在本地时区的偏移和 UTC 值。已确认运行可在列表刷新追上之前立即选中。
- 所选运行按不可变的实例 `id` 排序。首批非空、总数可信且仍有余项时，以实际已读行数为 `offset` 再读一次。
  每页至多 100 行。两次请求不是事务快照；总数变化仅保留首批并提示总数未知，超出两页则明示部分覆盖。
  两页都验证 DAG 与运行、任务标识、映射序号和尝试次数；跨页任务与映射序号组合不能重复。
  `state: null` 表示未开始，与未读取到实例不同。非法或缺失总数、总数小于已读行数、
  达到 `total_entries_limit` 的计数下限都不能判为完整。映射日志精确传递 `map_index` 和 `try_number`。
  同一运行的暂时故障标为上次数据，关闭日志并停用入口。最终 401、403、404 清除任务页和日志。日志续读失权也清除已读段。
- 监控三项独立读取。仅当 `total_entries` 是非负长整数、与有效行数相等且每个标识唯一时，才能判为完整。
  等待人工输入和等待重试分别提醒，数量及详情仅来自可见页。任务键包含 DAG、运行、任务和映射序号。丢失或不合法的总数保留可用行并给出范围提醒。
  重复键、超过 50 行、标识无效或 HTTP 故障仅使该项未更新，不覆盖已有行。
  兼容旧任务接口的空占位行仅限仍有有效行且明确提示未读全的情况。连接切换不沿用上一连接的数据。
- DAG 列表首屏最多 100 个。可见总数大于已读行数或无法确认时，总览与流水线视图提示“仅部分流水线”。
  每次最多并发 8 个运行列表请求；某个 DAG 的运行读取失败时保留该行并显示“运行未知”，不写成“还没有运行”。
- 对返回正常的调度器、触发器和已提供的 DAG 处理器，桌面另以本次健康采样时间检查心跳。
  时间缺失、相差超过 5 分钟或明显超前时显示提醒，仍记录请求成功和原状态。5 分钟为桌面提示阈值，
  等于 10 个最长重试间隔，不替代 [Airflow 服务端各自配置的健康阈值](https://airflow.apache.org/docs/apache-airflow/stable/administration-and-deployment/logging-monitoring/check-health.html)。
  元数据库无心跳字段，缺席的可选 DAG 处理器也不参与判断。新样本正常后自动恢复。
- 认证：先用配置中的用户名与口令换取 JWT，放在内存里，按令牌里的 `exp` 提前 60 s 续期；
  任一请求得到 401 时重新登录一次并重试，仍是 401 即报 `UNAUTHORIZED`（“用户名或口令不正确”）。
  并发的请求共用同一次登录。登录被拒后暂停 30 s 再试，连续被拒时逐次加倍，最长 5 min，
  避免轮询用错误口令反复登录；保存连接、手动刷新或再选一次当前连接都立即重试一次，
  正在途中的那次检查作废，因为它可能没有核对凭据。
  被限流（429）时的等待时间由服务端决定，手动刷新不缩短。
  JWT 不写入磁盘。
- 路径中的 `dag_id`、`dag_run_id`、`task_id` 逐段百分号编码（兼容含 `:` 与 `+` 的运行 ID）。
- 状态：DAG 运行 `queued`、`running`、`success`、`failed`；任务实例另有 `scheduled`、`up_for_retry`、
  `up_for_reschedule`、`upstream_failed`、`skipped`、`deferred`、`removed`、`restarting`、
  `awaiting_input`，以及尚未调度时的 `null`。界面把它们归为成功、运行中、等待、失败、无五类（见界面设计）。
- 客户端协议层将 409 和 422 映射为 `REJECTED`，触发服务按上面的规则单独处理冲突并屏蔽服务端正文。
  其他调用的 `detail` 由客户端提取（422 的字段列表写成一行，
  409 的对象只取 `reason`，不显示其中的 SQL 语句）；403 → `FORBIDDEN`
  （账号没有对应权限）；404 → `NOT_FOUND`。

## 已知参数目录

两个后台都不公布参数的定义。应用内置一份目录 `job-catalog.json`，内容取自数据契约与 DAG 代码：
每个作业（`csv-profile`、`csv-quality`、`file-checksum`、`csv-to-parquet`、`row-count`、`spark-version`、`echo`、`noop`）与
每个 DAG（`datacraft_engine_jobs`、`datacraft_spark_etl`、`datacraft_sftp_ingest`）的参数名、说明、
是否必填与默认值。目录只用于提示与表单，不限制输入：未知的作业与 DAG 仍可用自定义键值或 JSON 运行。
后台的作业目录由 `GET /jobs` 实时取得，目录里没有的作业照常显示。

`csv-quality` 沿用同一个运行接口，质量门槛不满足时仍按 FAILED / HTTP 500 返回带指标的结果；
客户端应显示空白与重复计数，而不是将其简化成“服务无法连接”。桌面的搜索和运行位置筛选只作用于
已经读取的目录，不增加网络请求，也不把应用内置的参数目录当作服务端当前支持的作业列表。

## 轮询

| 数据 | 何时轮询 | 间隔 |
| --- | --- | --- |
| 两个后台的健康 | 始终（窗口最小化时暂停） | 5 s；连续失败后依次 5 s、10 s、20 s，最长 30 s；节能模式 15 s |
| 作业目录 | 作业视图可见时 | 60 s，另可手动刷新 |
| DAG 列表与运行柱 | 总览或流水线视图可见时 | 10 s |
| 所选 DAG 的形状 | 第一次选中它时读一次 | 不轮询；切换连接后重新读取 |
| 所选 DAG 的运行 | 流水线视图可见时 | 有 queued 或 running 时 3 s，否则 15 s；所选运行不在列表中且未结束时，同时按 ID 读取它，已被删除则改选最新一次 |
| 所选运行的任务实例 | 同上 | 运行未结束时 3 s，结束后停止 |

同一类数据同时只有一个请求在途：上一次还没返回时跳过这一轮，不排队。节能模式把表中其余的间隔放慢到三倍；
每一类轮询失败时都按健康检查的方式退避，最长 30 s。切换连接或手动刷新立即重新开始，不沿用之前的退避。

停止或重启轮询后，未返回的响应与已经排入界面队列的响应均作废。切换连接还会清空打开的日志、续读令牌、
所选 DAG 的结构和旧错误提示；原连接的暂停或触发请求完成时不能更新新连接的界面。

读取接口的成功响应必须是 JSON 对象；空正文、`null`、数组与标量按 `PROTOCOL` 处理。
暂停操作仍允许成功确认没有正文；HTTP 错误状态的判定不依赖错误正文是否可解析。

停止等待作业与正常完成竞争同一个终态：先排入对应的活动记录，再通知结果的观察者；取消会中断 HTTP 请求。
重复取消只记录一次，停止后到达的结果不能再写入缓存。引擎上的作业仍继续运行。
