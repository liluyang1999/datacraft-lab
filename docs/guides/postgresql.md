# PostgreSQL 引擎汇总

引擎的 `GET /status` 提供当前运行计数。需要跨设备读取汇总时，由运维人员主动采集到独立的
PostgreSQL 18 数据库。默认没有后台采集任务，桌面启动、刷新和清理本机缓存都不访问这套库。

| 数据归属 | 位置 | 内容 |
| --- | --- | --- |
| 桌面 | `~/.datacraft/datacraft.db` | 连接、设置、预设、最近运行及活动 |
| Airflow | 部署配置的 `POSTGRES_DB` | 调度和任务元数据 |
| 引擎汇总 | 库 `datacraft` 的同名模式 | 迁移版本和每个来源最新的一条汇总 |

## 配置与初始化

复制[服务模板](../../deploy/postgres/pg_service.conf.example)到仓库外的私有位置，用
`PGSERVICEFILE` 指定该文件。通过 `PGUSER` 或服务配置选择连接角色，凭据由受保护的
libpq 密码文件或平台托管。模板不含账号及口令。参考 [PostgreSQL 服务文件](https://www.postgresql.org/docs/18/libpq-pgservice.html)。

- 本机选择 `datacraft-local`，连接 `127.0.0.1:5432`。
- 云端在私有副本中替换 `datacraft-cloud` 的占位主机和 CA 文件路径，使用服务商提供的 DNS 名称。
  保留 `sslmode=verify-full`，验证证书链与主机名。详见 [PostgreSQL TLS 校验](https://www.postgresql.org/docs/18/libpq-ssl.html)。
  云端只需切换服务名。模板的 `.invalid` 主机不可用于实际部署。

先在管理连接核对目标实例、库名和编码。**仅在库不存在时**由具备建库权限的账号单独执行下列 SQL。
托管平台也可预先创建同名 UTF-8 库并指定迁移所有者。

```sql
CREATE DATABASE datacraft WITH TEMPLATE template0 ENCODING 'UTF8';
```

在仓库根目录使用迁移所有者执行下列命令，也可在 pgAdmin 连接到目标库后执行
[V001 原文](../../deploy/postgres/V001__engine_snapshots.sql)。

```bash
psql -X -w -d "service=datacraft-local" -v ON_ERROR_STOP=1 -f deploy/postgres/V001__engine_snapshots.sql
```

V001 在单个事务中取得迁移锁，创建 `schema_migrations`、`engine_snapshots` 和
`record_engine_snapshot(text,jsonb)`。重复执行会检查版本、函数签名和快照列，不会重建、覆盖现有数据。
这项检查不能替代完整的结构比对。遇到错误库、未托管模式或版本不匹配时停止，检查连接和现有结构。
后续变更使用新版本脚本，保留已应用的 V001。

```sql
SELECT current_database(), current_setting('server_encoding');
SELECT version, installed_at FROM datacraft.schema_migrations;
SELECT count(*) AS sources, max(observed_at) AS last_observation FROM datacraft.engine_snapshots;
```

初次建库应为版本 1、零个来源。函数按调用者权限运行。若已由管理员配置名为
`datacraft_writer` 的专用写入角色，除数据库连接权限外，按需在目标库授予以下权限。
该角色能直接更新汇总表，应只交给可信的采集端。读取端仅需模式使用权和汇总表查询权。

```sql
GRANT USAGE ON SCHEMA datacraft TO datacraft_writer;
GRANT EXECUTE ON FUNCTION datacraft.record_engine_snapshot(text,jsonb) TO datacraft_writer;
GRANT SELECT, INSERT, UPDATE ON datacraft.engine_snapshots TO datacraft_writer;
```

## 采集一次

切换到写入角色，确保本机的 `DATACRAFT_API_TOKEN` 已由运行环境提供。也可向采集脚本传入
`--env-file deploy/compose/.env`。只连接受信的引擎，远程访问走经过验证的 HTTPS 或安全隧道。
下例在 Bash 下运行。两端任一失败均返回非零状态，空输入不会写入快照。

```bash
set -o pipefail
python3 -B cicd/images/check_access.py --api http://127.0.0.1:8088 --snapshot |
  psql -X -w -qAt -d "service=datacraft-local" -v source=engine-local -f deploy/postgres/record.sql
```

[导入脚本](../../deploy/postgres/record.sql)从标准输入读取一行 JSON。来源标识使用 1 至 63 个
小写字母、数字、下划线或短横线，首字符必须是字母或数字。每台引擎使用稳定的标识和校时可靠的采集端。
返回 `t` 表示写入，`f` 表示相同或更旧的观测已忽略。数据库只保留最新观测，读取时检查
`observed_at` 判断新鲜度。引擎重启会改变 `engine_started_at` 并重置计数。

采集端只输出观测时间、引擎启动时间、作业数、并发上限以及运行中、启动、成功、失败、拒绝五项计数。
启动数必须等于成功、失败与运行中之和，拒绝数单独统计。作业名、参数、路径、连接、口令和原始响应均不入库。

## 验证与恢复

- 升级前为汇总库单独制作备份，并在隔离实例试恢复。Airflow 的备份流程只覆盖它自己的元数据。
- 遇到脚本异常时回滚未提交事务或断开失败的会话，排除原因后重试。已提交的版本通过后续迁移修复。
  暂停采集即可停止新增写入，桌面和引擎仍可单独运行。
- [数据库契约测试](../../tests/smoke/postgres_contract.sql)仅用于一次性测试库。它在事务内验证错误值、
  重复、乱序和更新，最后回滚。Compose 验证先重放迁移两次并检查回滚，再通过真实桌面作业验证汇总写入。
  不在共享实例上执行整套 Compose 或 Swarm 演练。
