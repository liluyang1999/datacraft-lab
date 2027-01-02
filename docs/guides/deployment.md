# 云部署教程

当前交付范围是代码与部署准备，不包含购买云资源或正式上线。费用比较以用户指定的东京、新加坡为准，
同时覆盖按需与常开。当前的综合评估、云平台选择、费用比较与可调计算器见
[项目评估报告](../reports/evaluation-report.html)，价格来源见[价格依据](../reports/pricing-evidence.md)，
云平台决策记录见 [design/decisions.md](../../design/decisions.md)。数据处理契约见
[design/data-contracts.md](../../design/data-contracts.md)，架构见
[design/architecture.md](../../design/architecture.md)，历次改动见 [CHANGELOG](../CHANGELOG.md)。

监控汇总可以按需接入[独立的 PostgreSQL 服务](postgresql.md)。下文的 `POSTGRES_DB` 只管理
Airflow 元数据。备份、还原这套元数据不会覆盖独立的 `datacraft` 库。

## 1. 起步方案

**按主机数量选择部署方式：**只有一台主机，用 Docker Compose（第 2 至 5 节）；有两台或更多主机，用
Docker Swarm（第 6 节）。两种方式使用同一份 `.env`、同样的两个运行镜像和同样的 DAG，区别在执行器
（LocalExecutor 对 CeleryExecutor 加 Redis）以及镜像要先推送到各节点都能拉取的 registry。一台主机不需要
Swarm：CI 在单节点上运行 Swarm 只是为了演练部署步骤。

单台 Linux 主机运行 PostgreSQL 18、Airflow 3.4.1（LocalExecutor、API、调度器、DAG 处理器、触发器）
与 JVM API；Spark 4.2.0 在 Airflow 容器内本地执行。Airflow 与核心包的版本下限均为 3.4.1，
FAB 为 3.12.0。安装完 pyspark 再核对 certifi 2026.11.20 和 urllib3 2.8.0。
切换前在隔离环境验证元数据库备份与恢复、角色权限和实际 DAG。连接信息脱敏修复与迁移边界见
[Airflow 指南](airflow.md#security-fixes-over-the-constraints)。规划起点为 8 GB 内存、
至少 64 GB SSD，同时只运行一个任务。这个容量尚不是用户真实数据的性能结论。

常开优先评估腾讯云国际站的小型月付主机；偶尔运行可评估 OCI A1 按需。Oracle 免费额度、ARM 可用性
和库存需单独确认，当前自动化容器运行证据是 Linux amd64。完整价格和适用条件只维护在评估报告与
价格依据，不将旧促销、不同地区、不同内存档混作同一比较。

需要 Docker Engine、Docker Compose v2（支持 `up --wait`）、Docker Buildx、Bash 和 Python 3。按 Docker 官方文档安装时
Compose 与 Buildx 都已包含；Ubuntu 软件源的 `docker.io` 不带它们，要另装 `docker-compose-v2` 与 `docker-buildx`。
Docker 还要随系统启动，主机重启后服务才会自己回来；有的发行版（例如 RHEL 一系）默认不启用：

```bash
sudo systemctl enable --now docker
```

镜像内包含 Java 25 运行时、
Spark 和 Airflow；不要求在云主机上额外安装 Maven、JDK 或 Airflow。构建时要能访问 Docker Hub：
`build-images.sh` 每次都取基础镜像的当前版本（`maven:3.10.0-eclipse-temurin-25`、`eclipse-temurin:25-jre`、
`apache/airflow:slim-3.4.1`，构建 Spark 镜像时还有 `apache/spark`），使重建的镜像带上这些标签当前的系统补丁；
registry 偶尔会断开一次请求，所以每次下载最多尝试三次，间隔 10 秒和 20 秒，三次都失败才退出。
`MAVEN_IMAGE`、`JRE_IMAGE`、`AIRFLOW_IMAGE`、`SPARK_IMAGE` 可改用其他基础镜像。

所有镜像的 Java 不取自官方镜像，而是 `deploy/docker/Dockerfile.temurin` 固定的 Temurin 版本（目前 25.0.5.1+2，
2026 年 10 月的安全更新）：脚本先在官方 Maven 与 JRE 镜像之上换入这个版本，得到 `datacraft/maven` 与
`datacraft/jre`，其余镜像都在这两个之上构建。官方镜像跟进安全更新可能要晚几天（25.0.5 发布五天后官方镜像
仍是 25.0.4.1），固定版本不必等它。压缩包从 Adoptium 的发布页下载，BuildKit 校验 SHA-256，与固定值不符
就拒绝构建；每周的公告工作流会在 Adoptium 出现更新的版本、或者固定的校验和与官方公布的不一致时失败。
构建时会核对换入的就是这个版本；CI 的 `cicd/images/smoke-images.sh` 再检查三个运行镜像，并要求不低于 25.0.5。

只用 `bash deploy/scripts/build-images.sh` 构建镜像。`Dockerfile.jvm`、`Dockerfile.airflow`、
`Dockerfile.spark` 的 `JAR_IMAGE` 没有默认值，由脚本传入本机构建的 `datacraft/jar-builder:latest`；
`docker compose build`、`docker compose up --build` 或直接 `docker build` 缺少这个参数会失败，
不会去 Docker Hub 解析同名镜像。Compose 对 `datacraft/*` 镜像设置 `pull_policy: never`，
`docker compose pull` 也不拉取它们：这些名称在 Docker Hub 上属于本项目以外的命名空间。
`Dockerfile.spark` 是可选的独立 spark-submit 镜像，只有设置 `BUILD_SPARK_IMAGE=true` 时脚本才构建它
（基础镜像约 740 MB）；两个栈和 DAG 都不使用它（DAG 在 Airflow 镜像里运行 spark-submit）。它与其他镜像
一样把 `DATACRAFT_DATA_ROOT` 设为 `/opt/datacraft/data`，转换作业的路径须在该目录内，数据卷挂到那里；
它的 Java 也换成与其他镜像相同的固定 Temurin 版本（2026-10-11 官方 Spark 镜像自带的还是 25.0.3）。CI 的 `smoke-images.sh` 会构建它，并以它的非 root 用户在数据目录内完成一次转换和
计数、拒绝一次目录外的输出。

8 GB 小主机构建时也会占用较多内存和磁盘，可在相同架构的构建机完成镜像。Compose 只使用本机名为
`datacraft/airflow:latest` 与 `datacraft/jvm:latest` 的镜像，因此要以这两个名称导入目标主机
（例如 `docker save` / `docker load`）。

### 镜像与磁盘占用

构建结束后只留下会被部署使用的镜像和它们的公共基础镜像：

| 镜像 | 来源 | 用途 | 大小 | 何时可以删除 |
| --- | --- | --- | --- | --- |
| `datacraft/airflow` | 本机构建 | Airflow 各服务，两种部署都用 | 随依赖变化，以 `docker images` 为准 | 部署期间保留 |
| `datacraft/jvm` | 本机构建 | JVM API，两种部署都用 | 490 MB | 部署期间保留 |
| `datacraft/spark` | 本机构建，可选 | 独立的 spark-submit 镜像，没有部署使用它 | 2.36 GB | 不用即可删除 |
| `apache/airflow:slim-3.4.1` | 官方 | `datacraft/airflow` 的基础镜像，自带 Python 3.13 | 1.34 GB | 与上面共用各层，留着不多占 |
| `postgres:18` | 官方 | 两种部署的 Airflow 元数据库 | 650 MB | 部署期间保留 |
| `redis:8` | 官方 | 只有 Swarm 部署使用（Celery broker） | 218 MB | 只用 Compose 时可删除 |
| `apache/spark:4.2.0-scala2.13-java25-python3-ubuntu` | 官方 | `datacraft/spark` 的基础镜像 | 2.06 GB | 不构建 Spark 镜像时可删除 |
| `registry:3` | 官方 | 只有 Swarm 演练脚本使用 | — | 演练完成即可删除 |

大小是 `docker images` 在 containerd 镜像库下的显示值，含压缩包与解开后的文件，并把共用的层重复计入；实际总量看
`docker system df`。

`build-images.sh` 自己做到的：

- 只用于构建的三个镜像（编译 jar 的、换入固定 JDK 与 JRE 的）构建完就删除；上一次构建留下的无名镜像也一并删除。它只认带
  `com.example.datacraft.project=datacraft-lab` 标签的镜像，有名字的、被容器使用的和其他项目的都不动，所以升级前
  保留的旧标签仍可用于回退。
- Airflow 从官方的精简镜像开始，只装用到的五个 provider。需要完整镜像时用 `AIRFLOW_IMAGE=apache/airflow:3.4.1` 构建；
  只是多用一个 provider 时，把它写进 `orchestration/airflow/requirements.txt` 即可。
- Maven 依赖放在 BuildKit 的缓存挂载里，只有一份；改一个 `pom.xml` 不再重下约 900 MB，也不再多占一层。
  它也算在构建缓存里：两天没有使用，或者缓存已经到了上限，Docker 都可能清掉它，下次构建就重新下载。

构建缓存由同一台机器上的所有项目共用，脚本不清理它。Docker 会自己把它限制在设定的大小之内，Docker Desktop 默认
20 GB；要更小，就在 Docker Desktop 的 Settings → Docker Engine 里（Linux 上是 `/etc/docker/daemon.json`）改这一项，再重启 Docker
（[官方说明](https://docs.docker.com/build/cache/garbage-collection/)）：

```json
{ "builder": { "gc": { "enabled": true, "defaultKeepStorage": "10GB" } } }
```

占用偏高时按这个顺序处理，前一步够用就不必做下一步：

```bash
docker system df                       # 先看清是镜像、缓存还是数据卷
docker builder prune --filter until=168h   # 一周没有用过的构建缓存；其他项目的也算在内
```

不要用 `docker system prune --all --volumes`：它会删除其他项目没有在运行的镜像，连同没有容器使用的匿名数据卷。业务数据在
数据卷里，只按[第 5 节](#清理历史)的方法清理。

不运行部署的机器（例如只做本机验证的开发机）可以把三个 `datacraft/*` 镜像也删掉，需要时再用 `build-images.sh` 重建：

```bash
docker image rm datacraft/airflow:latest datacraft/jvm:latest datacraft/spark:latest
```

用旧版脚本构建过的机器上可能还留着 `maven:3.10.0-eclipse-temurin-25`、`eclipse-temurin:25-jre` 与 `apache/airflow:3.4.1`，
现在的构建不再需要它们，可以用同样的命令删除。

#### Windows 上清理之后 C 盘没有变空

Docker Desktop 把全部数据放在一个虚拟磁盘文件里，默认是 `%LOCALAPPDATA%\Docker\wsl\disk\docker_data.vhdx`。它随使用变大，
在 Docker 里删掉镜像和缓存之后却不会自己变小。文件明显大于 `docker system df` 的总和时，差额就是可以还给 Windows 的空间。

先看两边的大小（PowerShell）：

```powershell
(Get-Item "$env:LOCALAPPDATA\Docker\wsl\disk\docker_data.vhdx").Length / 1GB; docker system df
```

压缩它需要管理员权限，并且要先停掉 Docker 与 WSL：这会中断本机所有项目的容器和打开的 WSL 终端，先保存手头的工作。

1. 从托盘菜单退出 Docker Desktop，然后运行 `wsl --shutdown`。
2. 以管理员身份打开终端，运行 `diskpart`，依次输入（把路径换成自己的用户名）：

   ```text
   select vdisk file="C:\Users\<用户名>\AppData\Local\Docker\wsl\disk\docker_data.vhdx"
   attach vdisk readonly
   compact vdisk
   detach vdisk
   exit
   ```

3. 重新打开 Docker Desktop，用 `docker images` 与 `docker volume ls` 确认内容都在。

`compact vdisk` 是 Windows 自带的命令（[微软说明](https://learn.microsoft.com/windows-server/administration/windows-commands/compact-vdisk)），
只收回空块，不改动内容；即使如此，卷里有重要数据时先按[第 5 节](#备份)备份。C 盘本身偏小时，更长久的办法是在
Docker Desktop 的 Settings → Resources → Advanced 里把 Disk image location 改到另一个盘。

## 2. 初始化并启动单机部署

在已准备好 Docker 的 Linux 主机上，从仓库根目录执行：

```bash
python3 deploy/scripts/deployment_env.py init
bash deploy/scripts/build-images.sh
bash deploy/scripts/compose-up.sh
```

初始化会创建 `deploy/compose/.env`，为数据库、管理员、Airflow API、JWT、Fernet、JVM API 令牌
（`DATACRAFT_API_TOKEN`）和 Swarm 栈的 Redis 口令（`REDIS_PASSWORD`）分别生成独立随机值，
使用仅所有者可读写的权限，不在终端打印密钥，不覆盖已有
文件或符号链接。将文件安全备份，从中读取初始管理员密码与 JVM API 令牌。不要重新生成 Fernet 密钥，
否则已有加密连接可能无法解密。
留在仓库目录里的副本请放到 `backups/`，或命名为 `.env.<后缀>`（如 `.env.bak`）：这两类路径都被
`.gitignore` 与 `.dockerignore` 排除，不会被提交，也不会进入镜像构建上下文。
`AIRFLOW_UID` 保持 50000 即可（Linux 也是）：没有绑定挂载主机目录，不需要与主机用户一致。
改成其他 UID 也能运行（组固定为 0）：一次性初始化与各服务都经镜像自带的入口脚本启动，它会先给镜像里
没有的 UID 补上用户名，Airflow 拒绝以没有用户名的用户运行。CI 的 `cicd/images/smoke-images.sh` 以
UID 1000 运行一次初始化。

Compose 项目名取自目录名，即 `compose`：容器名以 `compose-` 开头，数据卷是 `compose_postgres-db`、
`compose_datacraft-data` 与 `compose_airflow-logs`。同一台主机上本仓库的第二份检出，或任何一个目录也叫
`compose` 的其他项目，都是同一个项目：在那里运行 `compose-up.sh` 会用另一套密钥重建这里的容器，
`compose-down.sh -v` 会删掉这里的数据卷。一台主机只运行一份；确实需要第二份（例如演练升级）时，
对它的每次脚本调用都导出不同的 `COMPOSE_PROJECT_NAME`，并在它的 `.env` 里换用不同的
`AIRFLOW_WEB_PORT` 与 `DATACRAFT_API_PORT`。

部署前会验证 Compose 最终生效配置（包括外部环境变量覆盖），拒绝占位符、空密钥、不一致的
Airflow 密钥和不适合直接放入数据库 URI 的凭据。`compose-up.sh` 与 `compose-down.sh` 都在
`deploy/compose` 目录内、不带 `-f` 调用 Compose，所以被检查的配置就是随后启动和停止的配置：放在该目录的
`docker-compose.override.yml` 或环境变量 `COMPOSE_FILE` 指定的文件同样会被检查，例如把 `datacraft-api`
发布到回环以外的 override 会在启动前被拒绝。当前模板的 Postgres 用户名/库名使用简单标识符，
数据库密码须为至少 32 位 URL 安全字符；自定义复杂密码必须先实现 URI 编码，不能直接拼入现有 URI。
JVM API 令牌须为 32 至 512 个字符（字母、数字与 `- . _ ~ + /`，可以 `=` 结尾），不能是占位符，也不能
与其他密钥相同。这些强度检查只在 `compose-up.sh` 与 `swarm-deploy.sh` 中运行。两个栈文件对
`POSTGRES_PASSWORD`、`AIRFLOW_FERNET_KEY`、`AIRFLOW_API_SECRET_KEY`、`AIRFLOW_JWT_SECRET`、
`DATACRAFT_API_TOKEN` 使用 `${VAR:?...}`：任一值缺失或为空时，直接执行的 `docker compose` 或
`docker stack deploy` 在变量插值阶段即报错，不再回退到公开默认值；但直接执行不检查长度与格式。
Swarm 栈对 `REDIS_PASSWORD` 也是同样的写法；这个口令会被写进 Celery broker 的 URL，所以
`swarm-deploy.sh` 要求它至少 32 位 URL 安全字符，并且与其他密钥都不相同。Compose 栈没有 Redis，不使用它。
修改 `.env` 不会自动轮换已有数据库或管理员密码；JVM API 令牌在重建 `datacraft-api` 容器后生效。
再次运行 `compose-up.sh` 时，Compose 会重建配置有变化的容器。每个 Airflow 容器都通过 `env_file` 得到整份
`.env`，所以改动其中任何一项（哪怕只是 API 令牌）都会重建全部 Airflow 容器，调度器也在内：LocalExecutor
正在运行的任务只有 10 秒的停止宽限，随后被终止并按 DAG 的重试设置处理。请在没有运行中的 DAG 时修改
`.env` 并重新运行脚本。Swarm 的 worker 则会等任务结束（见第 6 节）。

启动脚本先检查 `.env`，再确认本机存在 `datacraft/airflow:latest` 与 `datacraft/jvm:latest`，缺少时
提示先运行 `build-images.sh` 并退出。随后等待容器运行及已配置的健康检查通过，默认最长 300 秒；
迁移失败、检查失败或超时会返回失败。镜像构建不计入这个等待时间。增加等待可设置
`DATACRAFT_START_TIMEOUT`。失败时保留容器便于诊断，不自动删除数据。命令示例：

```bash
docker compose -f deploy/compose/docker-compose.yml ps -a
docker compose -f deploy/compose/docker-compose.yml logs --tail 100 airflow-init airflow-scheduler
```

不要公开粘贴日志中的连接信息或凭据。`airflow-init` 成功退出是正常的一次性初始化状态。它经标准输入把
管理员密码交给 `airflow users create`，密码不出现在进程参数中；日志里的
`Warning: Password input may be echoed.` 无害。账号已存在时只输出
`Airflow admin account already exists; password unchanged.`，不会按 `.env` 改密。
管理员邮箱在 Airflow 中必须唯一：只改 `AIRFLOW_ADMIN_USERNAME` 而保留原邮箱时，`airflow-init` 会因邮箱
已被占用而失败，`compose-up.sh` 不会启动任何 Airflow 服务；要换用户名，请同时换邮箱，或先删除旧账号。

DAG 与 CLI jar 都打包在 Airflow 镜像中，Compose 不再绑定挂载 `orchestration/airflow/dags`。
`git pull` 之后先运行 `build-images.sh` 再运行 `compose-up.sh`，否则运行的仍是旧 DAG 与旧 jar；
不能再通过挂载目录在线修改 DAG。

PostgreSQL 18 数据卷挂在 `/var/lib/postgresql`，数据写入 `/var/lib/postgresql/18/docker`。
旧版挂载到 `/var/lib/postgresql/data` 的现有卷须先检查并备份/恢复，不能假定改挂载点完成迁移。

### 升级已有部署

2026-09-25 一轮引入了不兼容变化（见 [CHANGELOG](../CHANGELOG.md) 的 Breaking）：必需密钥缺失即拒绝
启动，DAG 改由镜像提供，`datacraft_sftp` 连接必须校验主机公钥，DAG 数据路径必须位于
`DATACRAFT_DATA_ROOT` 内。2026-10-09 一轮又增加了一项：JVM API 需要令牌，`.env` 里必须有
`DATACRAFT_API_TOKEN`（可用 `openssl rand -hex 32` 生成），否则两个栈文件在插值阶段报错；调用 API 的
脚本要加上 `Authorization: Bearer <令牌>` 请求头。从更早版本升级的已有部署不要直接套用新初始化文件，
按顺序执行：

1. 暂停 DAG 并等待运行中的任务结束。在 `git pull` 之前按第 5 节备份并另存 `.env`：
   缺少必需密钥时，新的 Compose 文件连 `exec`、`ps`、`down` 都无法解析。旧版本里还没有 `backup.sh` 时，先用下面的
   命令备份数据库，命令成功结束才算数：

   ```bash
   umask 077
   mkdir -p backups
   docker compose -f deploy/compose/docker-compose.yml exec -T postgres \
     sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' > "backups/metadata-$(date -u +%Y%m%dT%H%M%SZ).dump"
   ```

2. 需要回退能力时先保留当前镜像，重建会覆盖 `latest`。标签用当前提交，不用固定的名字：升级失败后再试一次时，
   固定的名字会被有问题的镜像覆盖。

   ```bash
   current=$(git rev-parse --short=12 HEAD)
   docker tag datacraft/airflow:latest "datacraft/airflow:$current"
   docker tag datacraft/jvm:latest "datacraft/jvm:$current"
   ```

   回退需要旧版代码、旧镜像与升级前的数据库备份三者一致：
   按[第 5 节的恢复步骤](#恢复)执行第 1 至第 3 步，检出升级前的提交并放回当时的 `.env`，用 `docker tag` 把这两个
   镜像改回 `latest`，再执行第 5 步。新版本验收之后可以删除旧标签。镜像记着自己来自哪个提交：

   ```bash
   docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' datacraft/airflow:latest
   ```

3. `git pull` 后运行 `bash deploy/scripts/build-images.sh`，并更新数据库镜像；Compose 不会自己去取 `postgres:18`
   的安全更新：

   ```bash
   docker compose -f deploy/compose/docker-compose.yml pull postgres
   ```

4. 检查 `.env`：五个必需密钥（含 `DATACRAFT_API_TOKEN`）都要有值；`compose-up.sh` 还要求它们与
   `AIRFLOW_ADMIN_PASSWORD` 通过上文的强度检查：每个值至少 32 个字符、六个值互不相同，Fernet 密钥须是
   32 字节的 URL 安全 base64 编码。
   旧 Compose 曾回退到 `airflow`、空 Fernet 密钥或 `please-change-me`。新值可用
   `python3 deploy/scripts/deployment_env.py init backups/new.env` 生成到一个新文件（`backups/` 已在
   第 1 步创建），只复制需要替换的项，用完删除该文件。
   - 数据库密码：先把新值写入 `.env`，再进入 psql 运行 `\password` 并两次输入同一新值；
     密码不经过命令行参数。

     ```bash
     docker compose -f deploy/compose/docker-compose.yml exec postgres \
       sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
     ```

   - `AIRFLOW_API_SECRET_KEY` 与 `AIRFLOW_JWT_SECRET`：在没有运行中任务时直接替换。
   - Fernet 密钥：保留原值，否则已加密的连接和变量无法解密。旧文件从未设置时补一个新密钥；此前未加密
     保存的连接和变量仍可读取，但要重新保存才会加密。
   - 管理员密码：见第 7 步。
5. `AIRFLOW_UID` 不是 50000 时，已有的 `datacraft-data` 卷不会得到新镜像的组写权限（Docker 只为空卷
   复制镜像内容）。执行一次下面的命令，或把 `AIRFLOW_UID` 改回 50000：

   ```bash
   docker compose -f deploy/compose/docker-compose.yml run --rm --no-deps --user 0:0 \
     --entrypoint chmod airflow-scheduler g+rwx /opt/datacraft/data
   ```

6. 只有最早的版本需要这一步：它们把 `postgres-db` 卷挂在 `/var/lib/postgresql/data`（PostgreSQL 16）。
   这样的卷根目录里就是数据库文件，现在的 `postgres:18` 容器发现后拒绝启动（日志：`there appears to
   be PostgreSQL data in: /var/lib/postgresql`），`compose-up.sh` 随之失败，数据不会被改动。此时用第 1 步
   的备份迁移：先确认备份可读，再删除旧卷，只启动数据库（得到一个空的新库），把备份恢复进去。

   ```bash
   backup=backups/YOUR_STEP_1_FILE.dump   # 第 1 步生成的备份文件
   docker run --rm -i postgres:18 pg_restore --list < "$backup" | head
   docker compose -f deploy/compose/docker-compose.yml down
   # 下一条命令删除旧数据库文件：只在上面的 pg_restore --list 列出了备份内容之后执行。
   docker volume rm compose_postgres-db
   docker compose -f deploy/compose/docker-compose.yml up -d --wait postgres
   docker compose -f deploy/compose/docker-compose.yml exec -T postgres \
     sh -c 'pg_restore --exit-on-error -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < "$backup"
   ```

   之后的 `compose-up.sh` 会让 `airflow-init` 把恢复出来的旧表结构迁移到当前版本。卷已经挂在
   `/var/lib/postgresql` 的部署（数据在 `18/docker` 子目录）跳过这一步。本机用 `postgres:18` 验证过
   这里的两点：卷根目录有数据库文件时容器拒绝启动；在空卷上启动后按上面的命令恢复备份成功。从
   PostgreSQL 16 的真实旧部署一路升级到当前 Airflow 版本没有演练过。
7. 运行 `bash deploy/scripts/compose-up.sh`。若替换了 `AIRFLOW_ADMIN_PASSWORD`，已有账号仍是旧密码，
   执行下面的命令并两次输入 `.env` 中的新值：

   ```bash
   docker compose -f deploy/compose/docker-compose.yml exec airflow-scheduler \
     airflow users reset-password --username "<管理员用户名>"
   ```

8. 解除暂停前按第 3 节为 `datacraft_sftp` 连接设置 `host_key`、检查触发参数中的路径，再做样本任务验收。

Swarm 部署另需检查旧 `.env`：`swarm-deploy.sh` 拒绝空的或为 `latest` 的 `DATACRAFT_TAG`（旧模板为
`latest`）；旧模板的 `AIRFLOW_WORKER_REPLICAS=2` 仍然生效（新模板为 1）。旧 `.env` 没有
`REDIS_PASSWORD`，需要补一行（`openssl rand -hex 32`），否则 `swarm-deploy.sh` 在部署前退出；已有的
`datacraft-net` 网络不会因为重新部署而变成加密网络，要先 `docker stack rm datacraft`（数据卷保留）再部署。`airflow-init.sh` 不再进入调度器
容器执行初始化，改为等待一次性服务 `datacraft_airflow-init`，见第 6 节。

## 3. 访问与任务验收

默认 Airflow 8080 与 JVM API 8088 都只绑定 `127.0.0.1`。JVM API 要求令牌，但它是明文 HTTP，令牌在
经过的网络上可被读到，所以仍然只发布在回环地址。`compose-up.sh` 与 `swarm-deploy.sh` 对 Compose
生效配置执行的检查拒绝把 `datacraft-api` 发布到 `127.0.0.1`、`::1` 以外的地址，拒绝它的非只读挂载
（tmpfs 除外），也拒绝缺失、过弱或与其他密钥相同的 `DATACRAFT_API_TOKEN`。从自己的电脑建立 SSH 转发：

```bash
ssh -L 8080:127.0.0.1:8080 -L 8088:127.0.0.1:8088 your-user@your-vm
```

随后打开 `http://localhost:8080`，用 `.env` 的管理员账号登录；`http://localhost:8088/health`
检查 JVM API（`/health` 不需要令牌，`/jobs` 以下的请求都需要）。云防火墙仅允许自己的管理来源访问 SSH，
不需要公开应用端口。需要团队访问时可配置
Cloudflare Tunnel 与 Access 或其他认证网关；Tunnel 要有可用出站路由，私网 NAT、域名或额外服务可能收费。
`AIRFLOW_WEB_BIND` 可显式修改，但应先完成相应访问控制。Swarm 的发布端口行为与此不同，见后文。
主机端口可在 `.env` 里改：`AIRFLOW_WEB_PORT`（默认 8080，Compose 与 Swarm 都读取）和
`DATACRAFT_API_PORT`（默认 8088，仅 Compose；Swarm 不发布 JVM API）。

JVM API 容器以非 root 用户（uid 10001）运行，jar 对它只读。它把 `datacraft-data` 卷只读挂载在
`/opt/datacraft/data`，并把 `DATACRAFT_DATA_ROOT` 设为该目录，`csv-profile`、`csv-quality` 与 `file-checksum` 只能读取
该目录以下的文件。每个 `/jobs` 请求都要带上 `.env` 中的 `DATACRAFT_API_TOKEN`，否则得到 401，例如：

```bash
token=<.env 中 DATACRAFT_API_TOKEN 的值>
curl -H "Authorization: Bearer $token" -X POST \
  'http://localhost:8088/jobs/file-checksum/runs?input=/opt/datacraft/data/<文件>'
```

非 ASCII 文件名须先做百分号编码，API 以 400 拒绝未编码的非 ASCII 字节。API 同时最多执行 4 个作业
（`serve-api --max-concurrent-runs`），再来的运行请求立即得到 503 与 `Retry-After`，稍后重试即可。
JVM 镜像本身就设置了 `DATACRAFT_DATA_ROOT`：不挂载数据卷直接 `docker run` 时，这两个作业因目录不存在而
失败；镜像监听所有网卡，没有 `DATACRAFT_API_TOKEN`（`docker run -e DATACRAFT_API_TOKEN ...`）时拒绝启动。
在镜像外运行 `serve-api` 时，若 `--host` 不是回环地址，而 `DATACRAFT_API_TOKEN` 或 `DATACRAFT_DATA_ROOT`
没有设置，进程以退出码 2 拒绝启动，并指出缺少哪一个。JVM 镜像不含 Spark 运行时（Spark 是 provided
依赖），在其中运行的 Spark 作业返回 FAILED 结果，经 HTTP API 调用时状态码为 500。

先解除暂停并触发 `datacraft_engine_jobs`，确认 noop、echo 两个任务成功；再运行：

- `datacraft_spark_etl`：输入与独立输出都必须是 `/opt/datacraft/data` 下的绝对路径，不含 `.`、`..`
  段或 `{}[]*?\` 等字符（完整规则见 [Airflow 指南](airflow.md)），否则触发时即被拒绝；确认转换与
  行数校验均成功。CSV 不是 UTF-8 时在触发参数里写明 `encoding`（例如 `GBK`）；编码不符的文件会让转换
  失败并指出文件，而不是转出乱码。
- `datacraft_sftp_ingest`：在 Airflow 的 `datacraft_sftp` 连接 extra 中设置 `host_key`（或设
  `"no_host_key_check": false` 并为 Airflow 用户提供 known_hosts），否则下载任务不重试、直接失败；
  再验证下载内容、转换、行数。

数据持久化位置为 `/opt/datacraft/data`，由命名卷保存；主机绝对路径不会自动出现在容器内。
先将验收样本放入该数据卷，或把只读输入挂载到该目录以下：DAG 只接受 `/opt/datacraft/data` 以下的路径。
不要用 `compose exec` 的临时容器目录作为长期存储。
两个栈文件都在 `environment:` 中固定 `DATACRAFT_DATA_ROOT=/opt/datacraft/data`，它优先于 `env_file`，
`.env` 中的同名值不生效；要改数据根目录，需同时修改栈文件中的变量和卷挂载。
重复执行 overwrite 场景不应产生重复数据；不可让输入和输出目录相同或相互包含。
完整参数规则见[数据处理契约](../../design/data-contracts.md)。

信任边界：每个 Airflow 容器都通过 `env_file` 收到完整 `.env`（数据库密码、管理员密码、Fernet、API 与
JWT 密钥，以及 JVM API 令牌），DAG 任务进程也继承这些环境变量；`datacraft-api` 容器只拿到自己的令牌，
不读取 `.env`。LocalExecutor 下 DAG 代码、CLI jar 和 Spark 依赖以同一用户
在 Airflow 容器内运行，等同管理员权限，只能部署可信代码。有权触发 DAG 的用户可以替换或删除数据根目录
中的数据。

### 放在 TLS 网关后面

网关（nginx、Caddy、云负载均衡等）终止 HTTPS，再以 HTTP 转给 Airflow。Airflow 因此以为请求是明文的，登录后的两个
Cookie（`_token` 与 `session`）都不带 `Secure`，浏览器以后遇到同名的 HTTP 地址也会把它们发出去。网关要传递原来的主机名
与协议：

```nginx
proxy_set_header Host $http_host;
proxy_set_header X-Forwarded-For $remote_addr;
proxy_set_header X-Forwarded-Proto $scheme;
```

再让 Airflow 采信这个网关。Compose 部署新建 `deploy/compose/docker-compose.override.yml`，然后运行 `compose-up.sh`：

```yaml
services:
  airflow-apiserver:
    command: api-server --proxy-headers
    environment:
      FORWARDED_ALLOW_IPS: 172.18.0.1   # 容器看到的网关地址，见下文
      AIRFLOW__API__BASE_URL: https://airflow.example.com
      AIRFLOW__FAB__COOKIE_SECURE: "true"
```

`FORWARDED_ALLOW_IPS` 只写网关的地址，不要写 `*`：被采信的客户端可以自称任何来源与协议。网关与 Airflow 在同一台主机上时，
容器看到的是 Docker 网络的网关地址：

```bash
docker network inspect compose_default --format '{{(index .IPAM.Config 0).Gateway}}'
```

2027-01-01 在本机用 nginx 与自签名证书核对过：不加设置时两个 Cookie 都没有 `Secure`，加上之后都有，登录正常。
云厂商的负载均衡与 Swarm 部署没有验证过；Swarm 的请求经路由网格进入，容器看到的来源是 `ingress` 网络的地址。

### 文件进出数据卷

数据卷不是主机上的普通目录，文件经调度器容器进出，写入的文件属于 Airflow 用户。先写成临时名字再改名，DAG 就不会读到半个文件：

```bash
compose="docker compose -f deploy/compose/docker-compose.yml"
# 放入一个文件：
$compose exec -T airflow-scheduler sh -c \
  'mkdir -p /opt/datacraft/data/in && cd /opt/datacraft/data/in && cat > orders.csv.part && mv orders.csv.part orders.csv' < orders.csv
# 取回一个结果目录：
$compose exec -T airflow-scheduler tar -C /opt/datacraft/data/out -cf - orders | tar -xf -
```

Swarm 部署在数据节点上执行，把 `$compose exec -T airflow-scheduler` 换成
`docker exec -i "$(docker ps --quiet --filter label=com.docker.swarm.service.name=datacraft_airflow-scheduler)"`。

### 验收的范围

`compose-up` 的服务检查不代替 DAG 执行验收。CI 另运行真实 Compose 下的调度器、Execution API 和
LocalExecutor 流程，并验证 PostgreSQL 备份恢复；正式云主机还需用实际网络、SFTP、数据量复测。

## 4. 资源限制与持续运行

Compose 默认 `AIRFLOW_PARALLELISM=1`、`AIRFLOW_PARSING_PROCESSES=1`、API worker 为 1，
`DATACRAFT_SPARK_MASTER=local[2]`。减少小主机上多个 DAG 同时启动 Spark JVM 的内存竞争。
Swarm 的并发由 `AIRFLOW_PARALLELISM` 与 worker 的位置数共同决定，见第 6 节。
DAG 自身还有 `max_active_runs=1`；它只是每个 DAG 的限制，不能代替全局并发限制。
如果直接调用 JVM API 或手动启动 Spark，它们不受 Airflow 并发控制，应避免和大任务同时运行。
JVM API 自身同时最多执行 4 个作业，超出的运行请求得到 503；对同时到达的 `csv-profile` 请求逐个处理
（内存预算按单次运行计算）；`datacraft/jvm` 镜像以
`-XX:+ExitOnOutOfMemoryError` 启动，内存耗尽时进程退出，由 Compose 的 `restart: unless-stopped` 或
Swarm 的重启策略拉起新实例，而不是留下一个不再响应请求的进程。

两个栈都没有给容器设置内存或 CPU 上限，JVM API 也没有固定的堆上限（JVM 默认取可用内存的四分之一）；
需要限制时按实测值在 `docker-compose.override.yml`（Compose）或栈文件的 `deploy.resources`（Swarm）里添加。
Spark 作业不同：local 模式下全部计算都在一个 JVM 里，它的堆默认只有 1 GB，与主机内存无关，换更大的主机并不会让作业
用上更多内存。作业因内存不足失败时，在 `.env` 里设置 `SPARK_DRIVER_MEMORY`（例如 `2g`），再重新运行启动或部署脚本；
各任务并发时每个作业各占一份。
记录代表性数据的耗时、峰值内存、磁盘余量、CPU 积分（如适用）和出站量，再决定提高并发或升配。
本轮不承诺固定空闲/峰值内存，也不承诺 4 GB 一定够用。Airflow 调度器关闭时不会按时调度任务；
按需停机方案适合手动/批次运行，不适合要求全天准点执行的流程。

Compose 与 Swarm 的每个服务都使用 json-file 日志，每个容器最多 3 份、每份 10 MB。
**这不清理 Airflow 任务日志、数据库历史或数据输出。**
前两者按[第 5 节](#清理历史)定期清理；数据输出要单独制定保留期。磁盘余量由[第 5 节的巡检](#巡检与告警)检查。
不要把失败任务记录全部删掉来表示系统健康，也不要无限累积备份版本。R2 是备份候选；当前 Spark
没有配置 S3A，不能直接把本地路径换成 `s3://` 就视为已经支持。

## 5. 备份、恢复和停机

需要同时保护：PostgreSQL 元数据、Fernet/JWT 等配置、所用镜像版本（DAG 与 jar 已打包在镜像中）、
`datacraft-data` 中的业务文件，以及需要保留的任务日志。存储快照与数据库一致性备份不是同一回事。

### 备份

元数据库与业务文件由一个脚本备份，Compose 与 Swarm 相同。它在存放数据卷的主机上运行，Swarm 部署就是数据节点
（`DATACRAFT_DATA_NODE`，那里也要有一份仓库）：

```bash
bash deploy/scripts/backup.sh              # 写入 backups/；也可以在后面给出另一个目录
```

每次生成三个文件：`metadata-<UTC 时间>.dump`（数据库）、`data-<UTC 时间>.tar.gz`（业务文件）与
`backup-<UTC 时间>.sha256`（两者的校验和）。两个备份都先读回检查，再改成这个名字；任何一步失败都以非零状态退出，
不留下半个文件，也不删除旧备份。所以有正式名称的文件就是完整的备份。

- 动笔之前先比较磁盘余量：写完后若剩不下 2048 MB（`DATACRAFT_BACKUP_RESERVE_MB`），脚本就不开始。备份目录通常与数据库
  在同一块磁盘上，写满会让 PostgreSQL 也停下来。估算用的是压缩前的大小，偏保守。
- 脚本不停止任何服务。有 DAG 正在运行时它会提醒：数据库与文件可能不是同一时刻的。需要同一恢复点时，先暂停相关
  DAG，等运行中的任务结束再备份。打包期间有文件被改写时，脚本会失败。
- 任务日志在 `airflow-logs` 卷里，不在备份中。
- `.env` 另外加密保存，不要和备份放在一起：没有原来的 `AIRFLOW_FERNET_KEY`，恢复出的数据库里已加密的连接与变量
  无法解密。

备份不会自动发生。手工执行成功一次之后，用主机的 cron 每天执行；`DATACRAFT_BACKUP_KEEP_DAYS` 让脚本在当次备份成功
之后删除同一目录里更早的备份，不设置则全部保留：

```cron
15 2 * * * cd /srv/datacraft-lab && DATACRAFT_BACKUP_KEEP_DAYS=3 bash deploy/scripts/backup.sh >> backups/backup.log 2>&1
```

每份都是全量备份，本机最多会同时有“保留天数 + 2”份，按这个数预留磁盘；更长的保留期放到主机之外。

同一台主机上的备份挡不住主机丢失：按既定保留期把文件加密复制到另一处，并定期做一次恢复测试。示例外部备份费用
不是已经配置了自动上传。

### 巡检与告警

服务不健康、磁盘快满或备份停了，Compose 与 Swarm 都不会通知任何人。下面的脚本只读地检查一遍，没有问题时退出码为 0；
有问题时为 1，并逐行写出原因：

```bash
bash deploy/scripts/health-check.sh              # 在存放数据卷的主机上运行；备份在别处时在后面给出目录
```

| 检查 | 何时算问题 | 调整 |
| --- | --- | --- |
| 常驻服务 | 没有运行，或健康检查没有通过（启动中也算，升级时可先停用巡检） | — |
| 磁盘 | Docker 数据目录或备份目录所在的文件系统，可用空间低于 15% | `DATACRAFT_HEALTH_MIN_FREE_PERCENT` |
| 备份 | 26 小时内没有完整的备份 | `DATACRAFT_HEALTH_BACKUP_HOURS` |
| DAG 运行 | 某个 DAG 最近一次运行失败，而且是在 24 小时之内 | `DATACRAFT_HEALTH_FAILED_HOURS` |
| DAG 文件 | Airflow 无法加载 | — |
| Docker 与数据库 | 一次询问 20 秒内没有回答（引擎卡死时也会报告，而不是跟着卡住） | `DATACRAFT_HEALTH_ANSWER_SECONDS` |

放进 cron，并把有问题的结果发到自己的告警地址（企业微信、钉钉、Slack 等，正文格式按对方的要求调整）：

```cron
*/15 * * * * cd /srv/datacraft-lab && { found=$(bash deploy/scripts/health-check.sh 2>&1) || echo "$found" | curl -fsS -m 10 --data-binary @- https://alerts.example.com/datacraft; }
```

主机整个不可用时这条命令也不会运行，所以还要在云平台上为主机本身设置存活告警。

### 清理历史

Airflow 不会自己删除旧的运行记录和任务日志，长期运行后数据库和 `airflow-logs` 卷会一直变大。下面的脚本删除早于指定
天数的运行记录、任务记录与日志文件。定时 DAG 最近的一次定时运行总会保留，手动触发的运行到期就删除；连接、变量和
业务文件不受影响：

```bash
bash deploy/scripts/clean-history.sh 90
```

它与备份脚本在同一台主机上运行，Compose 与 Swarm 相同，天数必须写明。删除后只能从备份找回，所以先有当次备份，
再放进 cron，例如每周一次：

```cron
45 3 * * 0 cd /srv/datacraft-lab && bash deploy/scripts/clean-history.sh 90 >> backups/clean.log 2>&1
```

### 轮换密钥

怀疑密钥泄露、或有权限的人离开时轮换。先暂停 DAG，等运行中的任务结束；改完 `.env` 后 Compose 运行 `compose-up.sh`，
Swarm 运行[第 6 节](#6-多机-swarm-与真实-spark-集群)的三条命令。新值都由 `deployment_env.py` 生成：

```bash
mkdir -p backups
python3 deploy/scripts/deployment_env.py init backups/new.env    # 用完删除
```

| 密钥 | 做法 |
| --- | --- |
| `DATACRAFT_API_TOKEN`、`AIRFLOW_API_SECRET_KEY`、`AIRFLOW_JWT_SECRET`、`REDIS_PASSWORD` | 直接替换 `.env` 中的值；已登录的人要重新登录，控制台里的令牌要换成新的 |
| 管理员密码 | `.env` 中的值只在创建账号时使用；用 `airflow users reset-password` 修改，见[升级步骤](#升级已有部署)第 7 步 |
| `POSTGRES_PASSWORD` | 先在数据库里用 `\password` 修改，见[升级步骤](#升级已有部署)第 4 步，再替换 `.env` 中的值。两步之间 Airflow 连不上数据库 |
| `AIRFLOW_FERNET_KEY` | 不能直接替换，否则已保存的连接和变量解不开；按下面的步骤重新加密 |

Fernet 密钥先用新旧两个值把数据库里的内容重新加密，再换掉 `.env` 中的值。密钥经环境变量传入，不出现在命令行里：

```bash
old=$(sed -n 's/^AIRFLOW_FERNET_KEY=//p' deploy/compose/.env)
new=$(sed -n 's/^AIRFLOW_FERNET_KEY=//p' backups/new.env)
AIRFLOW__CORE__FERNET_KEY="$new,$old" docker compose -f deploy/compose/docker-compose.yml exec \
  -e AIRFLOW__CORE__FERNET_KEY airflow-scheduler airflow rotate-fernet-key
```

Swarm 在数据节点上执行，把 `docker compose … exec` 换成 `docker exec`，容器用
`docker ps --quiet --filter label=com.docker.swarm.service.name=datacraft_airflow-scheduler` 找到；数据库的 `\password`
同样在 `datacraft_postgres` 的容器里执行。

换完立刻备份一次：更早的备份仍是用旧密钥加密的，恢复它们时要用旧密钥，所以旧密钥要和那些备份保留同样久。
Fernet 的步骤 2027-01-01 在 Compose 部署上演练过，轮换前保存的连接在轮换后仍能读出；Swarm 的写法没有演练。

### 恢复

先在隔离环境里恢复一遍，核对 DAG 运行记录与业务输出，再决定是否用于生产。CI 的
`cicd/images/smoke-compose.sh` 每次都用同一个备份脚本备份，把数据库恢复到独立的测试库，并检查成功的运行记录。

恢复会丢掉备份之后的全部运行记录和连接改动，执行第 4 步时还有文件。标着 Compose 与 Swarm 的命令只执行自己的那一组，
第 1 步的变量供后面几步使用：

1. 选定备份，核对校验和（手工备份没有这个文件，跳过这一条），找到数据库容器。Swarm 部署在数据节点上执行：

   ```bash
   stamp=20261231T021500Z                  # 换成要恢复的那一次
   (cd backups && sha256sum --check "backup-$stamp.sha256")
   # Compose：
   postgres=$(docker compose -f deploy/compose/docker-compose.yml ps --quiet postgres)
   volume=compose_datacraft-data
   # Swarm：
   postgres=$(docker ps --quiet --filter label=com.docker.swarm.service.name=datacraft_postgres)
   volume=datacraft_datacraft-data
   ```

2. 暂停 DAG，等运行中的任务结束，再停止所有 Airflow 服务；数据库保持运行。

   ```bash
   # Compose：
   docker compose -f deploy/compose/docker-compose.yml stop \
     airflow-apiserver airflow-scheduler airflow-dag-processor airflow-triggerer
   # Swarm，在 manager 上：
   docker service ls --filter name=datacraft_airflow- --format '{{.Name}}=0' | xargs docker service scale
   ```

   Swarm 部署接着在数据节点上确认 `docker ps --filter name=datacraft_airflow-` 没有列出任何容器。
3. 换掉数据库。第一条命令删除现有的元数据库：

   ```bash
   docker exec "$postgres" sh -c 'dropdb --force -U "$POSTGRES_USER" --maintenance-db=postgres "$POSTGRES_DB" &&
     createdb -U "$POSTGRES_USER" --maintenance-db=postgres "$POSTGRES_DB"'
   docker exec -i "$postgres" sh -c 'pg_restore --exit-on-error -U "$POSTGRES_USER" -d "$POSTGRES_DB"' \
     < "backups/metadata-$stamp.dump"
   ```

4. 只有业务文件也要回到那一刻时才执行。它先清空数据卷，再解开备份：

   ```bash
   docker run --rm -i --network none --volume "$volume:/data" --entrypoint sh postgres:18 \
     -c 'find /data -mindepth 1 -delete && tar --numeric-owner -C /data -xzf -' < "backups/data-$stamp.tar.gz"
   ```

5. 重新启动。Compose 运行 `bash deploy/scripts/compose-up.sh`；Swarm 在 manager 上依次运行第 6 节的三条命令，
   `swarm-deploy.sh` 会把副本数改回原值。然后按第 3 节做样本任务验收，再解除 DAG 的暂停。

原来的主机已经丢失时，先让新主机跑起一个空的部署，再执行上面的步骤：检出同一个版本，把另外保存的 `.env` 放回
`deploy/compose/.env`（不要重新运行 `deployment_env.py init`，新的 Fernet 密钥解不开备份里的连接），使用同一版本的
镜像启动一次，确认服务正常，再从第 1 步开始。Swarm 还要把 `.env` 里的 `DATACRAFT_DATA_NODE` 改成新的数据节点。

2027-01-01 在本机的 Compose 部署上按主机丢失的情形演练过一遍：备份之后删除全部容器与数据卷，只留下 `.env` 和备份，启动空的部署，
再执行第 1 至第 5 步。原来的运行记录、加密保存的连接、业务文件与属主都回来了，恢复后新触发的 DAG 也成功。Swarm 的写法没有演练。

### 停机

```bash
bash deploy/scripts/compose-down.sh
```

上面的命令停止并移除容器，保留命名数据卷。`-v` 会删除数据卷，仅适用于明确要销毁的测试部署。
停止容器不等于停止云主机计费；按需场景须另外在云平台停止/解除分配 VM，并核对计费状态。
数据库磁盘和备份仍需保留和计费。再次启动 VM 后，用启动脚本复核服务与样本任务。

## 6. 多机 Swarm 与真实 Spark 集群

有两台或更多主机时使用本节的 Swarm 部署（CeleryExecutor 与 Redis）；只有一台主机时用前面的 Compose 部署。
默认本地卷要求把所有服务（数据库、Redis、Airflow 各组件、worker 与 JVM API）固定在
`DATACRAFT_DATA_NODE` 这一台数据节点上，其余节点担任 manager 并经路由网格转发入口流量，并非多机高可用。要跨节点扩展，
必须先解决共享输入输出、任务日志、数据库高可用、密钥管理和网络认证；不能仅增加 worker 数就宣称完成扩展。
CI 构建阶段的 `images` 作业在一个单节点 Swarm 上按本节的步骤演练部署与升级
（`cicd/images/smoke-swarm.sh`，见第 7 节）。两个节点的情形在 2026-10-11 手工验证过一次，不属于 CI：在一台
机器上用两个嵌套的 Docker 引擎组成一个 manager 加一个数据节点的 Swarm，用当时的两个脚本（没有 `swarm-check.sh`）从 manager 部署。
结果是全部任务都落在数据节点上，管理员能经没有任何任务的 manager 的 8080 端口登录（路由网格），manager 上
一个接入 `datacraft-net` 的容器能凭令牌访问数据节点上的 JVM API，这些请求在两个节点之间由 ESP 承载
（内核的安全关联计数从 0 增加），一次 DAG 运行经过 Redis 与 Celery worker。没有验证的是：真实主机之间的
防火墙是否放行 ESP 与 Swarm 端口、节点故障之后的行为，以及把服务分散到多个节点所需的共享存储。

先组成 Swarm。在 manager 上明确写出内网地址：网卡上就是公网地址的主机会默认通告公网地址，节点之间的流量便从公网走；有多个
地址时命令则会直接拒绝。在其他节点上执行 `docker swarm init` 打印出的 `join` 命令，再用 `docker node ls` 核对：
`DATACRAFT_DATA_NODE` 要与 `HOSTNAME` 一列完全一致。

```bash
docker swarm init --advertise-addr <manager 的内网地址>
docker node ls
```

在可信 `.env` 中填写实际 registry、精确版本标签和数据节点主机名；Swarm 脚本使用 shell 加载此受信配置，
不要将外部不可信文本当作 `.env`。这份文件在 Swarm 部署里有三个读取者：`swarm-deploy.sh` 的 shell、
做配置检查的 Compose，以及把它交给各服务的 Docker `env_file` 解析器，三者对引号、空格、`$`、`#`、反斜杠
的理解各不相同。所以 `swarm-deploy.sh` 在读取之前先要求每一行都是三者读法一致的 `KEY=value`
（`python3 deploy/scripts/deployment_env.py plain deploy/compose/.env` 是同一项检查）：值里只能有字母、数字和
`_ @ % + = : , . / [ ] * ~ ^ -`，不能有引号和空格，`~` 不能在开头或紧跟冒号；否则指出行号与变量名
（不显示值）并在读取文件之前退出。`deployment_env.py init` 生成的文件满足这一要求。所有节点必须能拉取相同架构的镜像。发布操作由运维者在 manager 上执行：

```bash
bash deploy/scripts/build-images.sh
registry=registry.example.com:5000
tag="$(python3 -B cicd/release/version.py)-$(git rev-parse --short=12 HEAD)"
docker login "$registry"    # 需要认证的 registry
docker tag datacraft/airflow:latest "$registry/datacraft-airflow:$tag"
docker tag datacraft/jvm:latest "$registry/datacraft-jvm:$tag"
docker push "$registry/datacraft-airflow:$tag"
docker push "$registry/datacraft-jvm:$tag"
# 将同样的 DATACRAFT_REGISTRY、DATACRAFT_TAG 与 DATACRAFT_DATA_NODE 填入 deploy/compose/.env，然后：
bash deploy/scripts/swarm-deploy.sh
bash deploy/scripts/airflow-init.sh
bash deploy/scripts/swarm-check.sh
```

标签里带提交号，是因为版本号在两次发布之间不变：只用版本号时，再推送一次就覆盖了旧镜像，把 `DATACRAFT_TAG` 改回原值
也回不到原来的程序。已推送的标签不要重复使用。

三条命令都成功才算部署完成。`docker stack deploy` 在 manager 记下服务定义后就返回，服务起不来也算成功；
`swarm-check.sh` 等到每个常驻服务都以当前配置、按应有的副本数运行（有健康检查的要先变为健康），并且同一批任务
持续运行 60 秒（`DATACRAFT_SETTLE_HOLD_SECONDS`），否则以非零状态退出并逐个写明原因，例如
`datacraft_airflow-worker (rejected: No such image: …)`。它比较的是整份容器配置（镜像、环境变量等），所以只改了
`.env` 的部署也要等新任务。默认最长 900 秒（`DATACRAFT_SETTLE_TIMEOUT`），每 5 秒检查一次
（`DATACRAFT_SETTLE_POLL_SECONDS`）。升级时旧 worker 可能还在完成任务，此时把上限设到任务超时以上再等一次即可。

`swarm-deploy.sh` 在 `DATACRAFT_TAG` 为空或为 `latest` 时于部署前退出；它用 Compose 文件的生效配置检查
同一份 `.env`，并以 `--with-registry-auth` 部署，把 manager 的 registry 登录转发给各节点。
数据库迁移和管理员账号由一次性服务 `datacraft_airflow-init` 完成：失败时间隔 10 秒重试，固定在数据节点；
它完成前其他 Airflow 服务会退出并由 Swarm 重启。更换镜像或修改 `.env` 的重新部署都会再次运行它，迁移可重复执行。
`airflow-init.sh` 同样在 manager 上执行，只负责等待当前服务配置产生的最新任务变为 Complete：它比较任务与服务的
容器配置（镜像、环境变量等），所以只改了 `.env`、标签不变的重新部署，也要等新任务完成，旧任务不算数（2026-10-26
之前只比较镜像，这种情况会立即报告完成）。需要 Python 3。默认最长 600 秒（`DATACRAFT_INIT_TIMEOUT`），每 5 秒检查一次（`DATACRAFT_INIT_POLL_SECONDS`）；
超时时提示用 `docker service ps --no-trunc datacraft_airflow-init` 与
`docker service logs datacraft_airflow-init` 排查。

### 升级与回退

升级前按[第 5 节](#5-备份恢复和停机)暂停 DAG 并在数据节点上备份，记下现用的 `DATACRAFT_TAG`。先在数据节点上用 `docker pull` 取回两个新标签的镜像，
否则服务停下之后才开始下载，中断会更久；再换成新标签，重新执行上面三条命令。

回退分两种情况：

- Airflow 与 FAB provider 的版本都没有变（两者都会改动元数据库的结构）：把 `DATACRAFT_TAG` 改回原值，再执行同样的
  三条命令。
- 其中一个的版本变了：迁移不会随镜像退回，旧版也可能拒绝启动。按[第 5 节的恢复步骤](#恢复)执行第 1 至第 3 步，用的是
  升级前的那份备份；把 `DATACRAFT_TAG` 改回原值，再执行第 5 步。升级之后的运行记录和连接改动会丢失，业务文件不受影响。

两个镜像里的版本可以这样比较，对新旧标签各执行一次：

```bash
docker run --rm --entrypoint python "$registry/datacraft-airflow:$tag" -m pip list | grep -E '^apache-airflow(-providers-fab)? '
```

新版本验收之后，在每个节点上删除不再需要的旧标签，只留当前与上一个版本：Swarm 不会自己删除镜像，
基础镜像或依赖有更新时，一次升级可能多占一到两 GB。Swarm 还会留着此前各次任务停下的容器，被它们用着的镜像删不掉，
所以先清理本栈停下的容器；之后 `docker service logs` 不再显示那些任务的日志。把 `<旧标签>` 换成要删除的版本：

```bash
docker container prune --force --filter label=com.docker.stack.namespace=datacraft
docker image rm "$registry/datacraft-airflow:<旧标签>" "$registry/datacraft-jvm:<旧标签>"
```

不要用 `docker service rollback` 逐个回退：它只还原单个服务，各组件会停在不同版本，`.env` 也与实际不符。

### 连接引擎 API

JVM API 在 Swarm 里没有发布端口，只在 overlay 网络上。要用控制台或采集脚本连接它，在数据节点上放一个只监听回环地址的
中继，再像 Compose 部署那样用 SSH 转发 8088。先在仓库之外的目录里写 `relay.conf`，并在那里启动中继：

```nginx
events {}
stream {
  server {
    listen 8088;
    proxy_pass datacraft-api:8080;
    proxy_connect_timeout 5s;
    proxy_timeout 1h;   # 作业在同一个请求里运行，运行期间没有数据往来
  }
}
```

```bash
docker run -d --name datacraft-relay --restart unless-stopped --network datacraft_datacraft-net \
  -p 127.0.0.1:8088:8088 -v "$PWD/relay.conf:/etc/nginx/nginx.conf:ro" nginx:alpine
```

中继不解析内容，令牌仍由引擎核对。它连接在这个网络上，`docker stack rm datacraft` 之前要先删除它
（`docker rm -f datacraft-relay`），否则网络删不掉。2027-01-01 在普通的 Docker 网络上核对过转发与令牌；overlay 网络上没有
单独验证，但 CI 的演练每次都从同样附加到该网络的容器访问引擎 API。

### 并发、端口与密钥

worker 默认 `AIRFLOW_WORKER_REPLICAS=1`、`AIRFLOW_WORKER_CONCURRENCY=1`。所有副本都在数据节点上，
该节点同时最多运行“副本数 × 并发数”个任务，每个都可能是一个 Spark JVM；提高任一值前先测量该节点内存。
巡检脚本只要看到一个 worker 在运行就算正常；副本是否齐全，在 manager 上用 `docker service ls` 看。
`AIRFLOW_PARALLELISM` 必须等于这个乘积，否则 `swarm-deploy.sh` 会提醒：更大时，多出的任务在队列里等 worker，
等待超过 10 分钟会被 Airflow 收回重排，三次之后判为失败；更小时 worker 空闲。位置不够时，任务留在调度器里等待，
没有时限。`AIRFLOW_PARSING_PROCESSES` 只对 Compose 生效。worker 设置
`DUMB_INIT_SETSID=0`，停止信号只发给 Celery 主进程；重新部署或更换镜像时，旧 worker 的停止宽限期为
`DATACRAFT_TASK_TIMEOUT_MINUTES`（默认 60）分钟加 30 秒，让运行中的任务完成，只有 1 个副本时排队任务在此
期间等待。Airflow API 服务器、调度器、DAG 处理器和触发器使用与 Compose 相同的健康检查，Celery worker
没有健康检查。

Swarm 模板的 Airflow UI 端口经路由网格在各节点发布，不是 Compose 的回环绑定（`AIRFLOW_WEB_BIND` 在这里不起作用），
必须在云防火墙/认证网关处限制访问；`ufw`、`firewalld` 这类主机防火墙通常管不到 Docker 发布的端口。网关要直接指向数据节点：经其他节点进入的请求由 Docker 的 `ingress` 网络转发到数据节点，这个网络默认不加密，
登录口令与会话会以明文经过节点之间。一定要经其他节点进入时，先按 Docker 文档用 `--opt encrypted` 重建 `ingress`。JVM API 不发布端口，只在 overlay 网络内，同样只读挂载数据卷、设置 `DATACRAFT_DATA_ROOT`，
并要求 `.env` 中的 `DATACRAFT_API_TOKEN`。Redis 与数据库不对公网发布。节点间的 2377/tcp、
7946/tcp+udp 与 4789/udp 只允许 swarm 节点互访。overlay 网络 `datacraft-net` 以 `encrypted` 选项创建，
跨节点的流量经 IPsec 加密，因此节点之间还要放行 ESP（IP 协议 50）；Redis 要求 `REDIS_PASSWORD`，
调度器与 worker 通过 broker 的 URL 提供它，没有口令的客户端会被拒绝。CI 的单节点演练每次都验证 Redis 拒绝
未认证的客户端；跨节点的加密流量只在上面 2026-10-11 的双节点验证中看到过，CI 不覆盖。
该网络仍然可被附加，同一网络里的容器之间不加密，JVM API 的令牌在其中仍是明文，所以只有可信节点才能加入 swarm。
Redis 口令和其他密钥一样是服务定义的一部分，能在 manager 上查看服务定义的人可以读到它。

worker 同样通过 `env_file` 收到完整 `.env`，持有 JWT 签名密钥、带密码的数据库与 Celery 结果后端地址、
Fernet 密钥和管理员密码。让 worker 运行不可信代码或部署到不完全可信的主机之前，必须先把这些密钥与 worker
隔离；生产密钥优先迁移到 secret 管理方案。

使用真实 Spark 集群时，把 `DATACRAFT_SPARK_MASTER` 设为集群地址（或在 DAG 代码中给 `spark_task` 传
`master=`），driver 以 client 模式运行在执行任务的 Airflow 容器内。目前只测试过 local 模式。`spark://`
集群还需要：每台主机在相同的 `DATACRAFT_DATA_ROOT` 路径挂载共享存储（未配置 S3A）；executor 能回连
driver（经 `extra_conf` 或 `spark-defaults.conf` 设置 `spark.driver.host`、`spark.driver.port`、
`spark.blockManager.port` 并开放这些端口）；executor 上有 Java 25 与 Spark 4.2.0。详见
[Airflow 指南](airflow.md)。

## 7. 验证与已知范围

以下命令从仓库根目录运行：部署脚本与模板测试、文档一致性测试、费用计算器测试。

```bash
python3 -B -m unittest discover -s tests/deploy -v
python3 -B -m unittest discover -s tests/docs -v
node --test tests/docs/cloud-costs.test.cjs
```

Linux CI（ubuntu-24.04）是权威门禁：完整 JVM verify 与各模块测试数下限、jar 冒烟与退出码、真实
Airflow 3.4.1 流程、ShellCheck、Compose/Swarm 解析与缺失密钥拒绝、镜像构建、实际 Compose 任务与备份恢复、
单节点 Swarm 上的部署与升级演练。
工作流只负责编排，每项检查都是 `cicd/` 下的脚本或 `tests/` 下的测试入口，也可以在本机运行；其中
`cicd/stacks/check-stack-files.sh` 需要 Docker，并且在 `deploy/compose/.env` 已存在时拒绝运行，以免覆盖真实密钥。
镜像检查（`cicd/images/smoke-images.sh`）还包括各镜像的 Java 为固定的 Temurin 版本且 ≥ 25.0.5、Airflow ≥ 3.4.1、FAB ≥ 3.12.0、
`security-overrides.txt` 里的 certifi 与 urllib3 版本，以及
API 镜像没有令牌时拒绝启动、自带的健康检查通过、不带令牌的请求得到 401、以非 root 运行、数据挂载只读。
`cicd/images/smoke-compose.sh` 仅限隔离 CI，会销毁其专用测试项目的数据卷，拒绝覆盖已有 `.env`；它还确认
生成的令牌能打开 `datacraft-api`、镜像内的三个 DAG 都已注册，巡检脚本在备份之前只报告缺少备份、备份之后没有问题。通过 `check_access.py --monitor` 验证
未认证请求被引擎 `/status` 拒绝，认证后运行列表与计数一致，并用真实登录返回的令牌读取 Airflow 的
任务实例（含状态与排序参数）、资源池和 DAG 导入错误。探针仅输出检查结果，不打印响应正文。
元数据恢复核验成功后，脚本在拆除栈前启动真实 JavaFX 窗口，验证作业、任务图和监控联动。
这一步会触发新的 DAG 运行。执行数量要求见[桌面联调](../desktop/testing.md#端到端)。
失败时在拆除之前依次输出各服务的日志、任务日志与容器状态。
`cicd/images/smoke-swarm.sh` 同样仅限隔离 CI：它把当前 Docker 初始化为单节点 Swarm，启动一个只监听回环地址的
registry，然后完全按第 6 节的步骤操作：以精确标签推送两个镜像，运行 `swarm-deploy.sh`、`airflow-init.sh` 与 `swarm-check.sh`。
它要求每个常驻服务都在运行（有健康检查的服务要先变为健康），JVM API 没有发布端口、只在 overlay
网络内凭令牌可用，Airflow UI 经路由网格能用生成的管理员口令登录而拒绝其他口令，Airflow 任务能写共享数据卷而
API 只读，并让 `datacraft_engine_jobs` 经调度器、Redis 与 Celery worker 运行一次。随后它用第二个标签重新部署：
一次性初始化服务必须再次运行，空闲的 worker 必须在收到第一个信号后停止（否则更新要等满一小时的任务宽限期），
升级前的运行记录必须还在，升级后 DAG 再运行一次。脚本拒绝在已加入 Swarm 的 Docker 上或已有 `.env`
时运行，结束时离开 Swarm 并删除栈、数据卷、registry 以及它给两个镜像加上的 registry 标签。单节点演练证明栈文件、三个脚本与镜像能一起工作，
不能说明多节点下的行为；两个节点的一次手工验证见第 6 节。
CI 的每个步骤失败时，原因（失败的命令、指出错误的输出行与最后 30 行输出）会写成一条错误注解；注解不需要
仓库权限即可通过 GitHub 的公开接口读取，读取方法见[开发指南](development.md#ci)。
没有 Docker 的机器可以运行 `bash cicd/build/check-image-build.sh`：它在一份按 `.dockerignore` 过滤的
仓库副本里执行构建镜像的 Maven 命令，提前发现“只有完整检出才能构建”的问题。

有 Docker 的机器可以在本地运行容器阶段的四个脚本（`cicd/stacks/check-stack-files.sh` 与
`cicd/images/` 下的三个），不需要登录任何 registry。它们需要 Linux shell、Docker CLI 与 Compose 插件、
Python 3 和 curl。Compose 联调还需 JDK 25.0.5 及以上的 25 系列、Xvfb、xauth、D-Bus、无障碍服务与中文字体，
Ubuntu 的准备步骤见 [build.yml](../../.github/workflows/build.yml)。
Compose 冒烟与 Swarm 演练只在 `CI=true` 时运行，栈文件检查在 `deploy/compose/.env`
已存在时拒绝运行，镜像冒烟在它的探针文件 `.env` 或 `backups/ci-probe.dump` 已存在时拒绝运行：脚本会创建和删除 `.env`、容器与数据卷，Swarm 演练还会把这台
Docker 初始化为 Swarm 再退出，所以只在不承载其他部署的 Docker 上运行。Linux 或已启用 Docker 集成的 WSL
里按 CI 的顺序直接执行：

```bash
CI=true bash cicd/stacks/check-stack-files.sh
CI=true bash cicd/images/smoke-images.sh
CI=true bash cicd/images/smoke-compose.sh
CI=true bash cicd/images/smoke-swarm.sh
```

Windows 的 Docker Desktop 没有为 WSL 发行版启用集成时，可以在一个带 Docker CLI、挂载了
`/var/run/docker.sock` 并使用主机网络的 Linux 容器里执行同样的命令；仓库必须挂载在 Docker 引擎自己看到的
那个路径上（Docker Desktop 下是 `/run/desktop/mnt/host/<盘符>/...`），容器内外路径相同，因为脚本用
`$PWD` 做绑定挂载。2026-10-11 就是这样在本机的 Docker Desktop 上跑通了全部四个脚本。首次构建要下载
Maven 依赖、pyspark（450 MB）和 Spark 基础镜像（740 MB），慢速网络上以小时计；之后的构建复用已有的缓存。

本地构建需要 JDK 25.0.5 及以上（含 2026 年 10 月的安全修复），更低的版本会被 Enforcer 直接拒绝。
开发环境、构建命令与 `cicd/` 脚本的本地用法见[开发指南](development.md)。

在 Windows 上本地运行 JVM 测试：NIO Selector 需要在临时目录创建 AF_UNIX 套接字，部分 Windows 用户
TEMP 目录做不到，这是主机状态而非 JDK 缺陷；构建在所有系统上为测试 JVM 设置
`-Djdk.net.unixdomain.tmpdir=${project.build.directory}`（根 POM 属性 `test.jvm.args`）。仍打不开
Selector 的主机上 Spark 套件取消，而 CI 中 Spark 套件出现取消即失败。
平台相关测试按标签排除，而不是在运行时跳过：按操作系统自动激活的 `windows-host` profile 排除
`posix-only` 测试（符号链接、文件名含 `?`、需要 winutils 的 Hadoop 本地写入），`posix-host` 排除
`windows-only` 测试（NTFS junction），因此在 Windows 上运行测试不再需要开发者模式或 winutils。
后端各模块合计要求 Linux 至少执行 400 项，Windows 至少执行 379 项。
各模块的数量由[测试下限检查](../../cicd/build/check_test_counts.py)核对。

当前尚未执行真实云部署、ARM 主机测试或多机 Swarm 故障切换；这些边界与“部署资料已准备”分开记录，
不作为已完成上线报告。
