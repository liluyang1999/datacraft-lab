# PostgreSQL 引擎汇总

引擎的 `GET /status` 提供当前运行计数。需要跨设备读取汇总时，由运维人员主动采集到独立的
PostgreSQL 18 数据库。默认没有后台采集任务，桌面启动、刷新和清理本机缓存都不访问这套库。

| 数据归属 | 位置 | 内容 |
| --- | --- | --- |
| 桌面 | `~/.datacraft/datacraft.db` | 连接、设置、预设、最近运行及活动 |
| Airflow | 部署配置的 `POSTGRES_DB` | 调度和任务元数据 |
| 引擎汇总 | `datacraft` 库的 `core.engine_snapshot` | 每个来源一行，以 `source_id` 为主键 |
| 迁移历史 | 同库的 `meta.schema_history` | 版本号主键与安装时间 |

模式按职责命名，使用四字母的 `core` 和 `meta`。表名用单数，列、函数和约束用小写下划线。
`core.record_engine_snapshot(text,jsonb)` 按调用者权限执行。业务对象不放在 `public`。

## 选择连接

安装 PostgreSQL 18 的 `psql` 客户端，在仓库根目录执行。将[变量模板](../../deploy/postgres/.env.example)
中的对应组交给本机进程或云平台的环境管理器。[操作工具](../../deploy/postgres/snapshot.py)
只读当前进程环境，必须显式选择 `local` 或 `prod`。它不加载仓库内的私有文件，也不继承其他
`PG*` 连接变量。脚本只向子进程传入选中组对应的 [libpq 参数](https://www.postgresql.org/docs/18/libpq-envars.html)。

| 变量后缀 | 本机前缀 `DATACRAFT_PG_LOCAL_` | 正式前缀 `DATACRAFT_PG_PROD_` |
| --- | --- | --- |
| `HOST` | 默认 `127.0.0.1`，也可指定 `::1` | 必填服务商 DNS 名，替换 `.invalid` 占位 |
| `PORT`、`DBNAME` | 默认 5432，库名固定为 `datacraft` | 相同，按提供商端口配置 |
| `USER`、`PASSFILE` | 本机角色和受保护的口令文件绝对路径 | 该环境独立角色和密钥挂载文件绝对路径 |
| `SSLMODE` | 限本机回环，`disable` | 固定 `verify-full` |
| `SSLROOTCERT` | 不使用 | 必填服务商 CA 文件绝对路径 |

口令文件按[标准格式](https://www.postgresql.org/docs/18/libpq-pgpass.html)精确匹配主机、端口、库和角色，
存放在仓库外并限制读取权限。正式连接[校验证书链及主机名](https://www.postgresql.org/docs/18/libpq-ssl.html)。
配置缺失或验证失败时停止。生产连接没有本机回退。连接超时 5 秒，工具总超时 90 秒。

直接使用 `psql` 的运维人员仍可在仓库外维护[服务文件](../../deploy/postgres/pg_service.conf.example)，
通过 `PGSERVICEFILE`、`PGUSER` 和 `PGPASSFILE` 选择独立配置。本机服务为 `datacraft-local`，
生产为 `datacraft-cloud`。直连时自行核对连接参数并清除与目标冲突的环境覆盖。
参见 [PostgreSQL 服务文件](https://www.postgresql.org/docs/18/libpq-pgservice.html)。

## 建库与升级

先核对实例、库名和编码。仅在库不存在时由具备建库权限的账号单独执行下列 SQL。托管平台也可预建同名库。

```sql
CREATE DATABASE datacraft WITH TEMPLATE template0 ENCODING 'UTF8';
```

暂停采集，单独备份汇总库并在隔离实例试恢复。Airflow 的备份只覆盖自己的元数据。
用具有建模式权限的迁移所有者执行。生产验收时将以下两个命令的 `local` 换为 `prod`。

```bash
python3 -B deploy/postgres/snapshot.py local migrate
python3 -B deploy/postgres/snapshot.py local check
```

[迁移入口](../../deploy/postgres/migrate.sql)使用专用 psql 会话串行选择版本。空库先执行
[V001](../../deploy/postgres/V001__engine_snapshots.sql)，随后进入
[V002](../../deploy/postgres/V002__core_and_meta.sql)。已有 V001 的库直接升级。
**禁止在新版库单独重放 V001**，它会重新创建旧模式。V002 及其
[共用校验](../../deploy/postgres/schema_v2.sql)应随入口一起保留。锁等待上限 5 秒，语句上限 30 秒。

V002 在一个事务内将旧模式重命名为 `core`，快照表改为单数，历史表移入 `meta`。
函数体中的旧表引用一并更新。保留原行、版本 1 时间、对象标识和对象授权。仅迁移所有者需要
访问历史表。若已有专门的审计角色，管理员需单独复核其新模式使用权。旧 SQL 客户端需同步更新，
不保留同名模式别名。重复迁移仅检查结构与版本。错库、模式冲突、未知版本、函数漂移或意外对象
会中止操作。排查后从迁移入口重试。校验覆盖受管对象和关键约束，不能替代完整的结构审计。

只读检查成功时输出 `datacraft|UTF8|2|来源数`。也可直接核对目标对象。

```sql
SELECT current_database(), current_setting('server_encoding');
SELECT version, installed_at FROM meta.schema_history ORDER BY version;
SELECT count(*) AS sources, max(observed_at) AS last_observation FROM core.engine_snapshot;
```

初次安装应有版本 1、2，来源数为零。管理员可向已建好的受信采集角色授予以下权限。
角色还需数据库连接权限。读取端仅需业务模式使用权和汇总表查询权。

```sql
GRANT USAGE ON SCHEMA core TO datacraft_writer;
GRANT EXECUTE ON FUNCTION core.record_engine_snapshot(text,jsonb) TO datacraft_writer;
GRANT SELECT, INSERT, UPDATE ON core.engine_snapshot TO datacraft_writer;
```

## 采集一次

切换到写入角色，确保运行环境已提供 `DATACRAFT_API_TOKEN`。采集脚本也支持
`--env-file deploy/compose/.env`。只连接受信的引擎，远程访问走经过验证的 HTTPS 或安全隧道；
Swarm 部署的引擎先要有[中继](deployment.md#连接引擎-api)。
下例使用 Bash。两端任一失败均返回非零状态，空输入不会写入快照。

```bash
set -o pipefail
python3 -B cicd/images/check_access.py --api http://127.0.0.1:8088 --snapshot |
  python3 -B deploy/postgres/snapshot.py local record --source engine-local
```

[导入脚本](../../deploy/postgres/record.sql)从标准输入读取一行 JSON。来源标识使用 1 至 63 个
小写字母、数字、下划线或短横线，首字符必须是字母或数字。每台引擎使用稳定的标识和校时可靠的采集端。
返回 `t` 表示写入，`f` 表示相同或更旧的观测已忽略。数据库只保留最新观测，读取时检查
`observed_at` 判断新鲜度。引擎重启会改变 `engine_started_at` 并重置计数。

采集端只输出观测时间、引擎启动时间、作业数、并发上限以及运行中、启动、成功、失败、拒绝五项计数。
启动数必须等于成功、失败与运行中之和，拒绝数单独统计。作业名、参数、路径、连接、口令和原始响应均不入库。

## 验证与恢复

[契约测试](../../tests/smoke/postgres_contract.sql)只在一次性数据库执行。Compose 先演练空库安装，
再用非空 V001 检查升级、重放、回退和再次升级，验证无效值、重复、乱序与更新后回滚。
最后使用真实桌面作业验证汇总导入。不要在共享实例执行整套 Compose 或 Swarm 演练。

升级失败后退出失败会话，未提交修改会回滚。若已提交 V002 且必须恢复 V001，暂停写入，先备份并核对
`meta` 的对象与额外授权。仅对确定需要回退的目标，以迁移所有者在专用会话执行
[回退入口](../../deploy/postgres/rollback.sql)。以下命令使用前述本机服务文件。

```bash
psql -X -w -d "service=datacraft-local" -f deploy/postgres/rollback.sql
```

回退会恢复旧表名与函数引用，仅撤销版本 2 记录，删除已空的 `meta` 模式，保留快照。核对版本 1 和来源数，
同步恢复 V001 客户端后再启用采集。升级和回退都不更改桌面 SQLite 或 Airflow 数据库。
