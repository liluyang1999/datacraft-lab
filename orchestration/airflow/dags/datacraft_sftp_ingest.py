"""SFTP ingest pipeline: download a remote CSV, convert it to Parquet, verify the row count.

Prerequisites:
  * The SFTP provider (``apache-airflow-providers-sftp``) is installed (see requirements.txt).
  * An Airflow connection named ``datacraft_sftp`` exists (Admin -> Connections, type SSH/SFTP)
    and verifies the server key, e.g. extra ``{"host_key": "ssh-ed25519 AAAA..."}``. The download
    task fails without retrying when the connection would accept any host key.

``local_path`` and ``output`` must be absolute paths inside ``DATACRAFT_DATA_ROOT``, without
``.``/``..`` segments or Hadoop glob characters. Before download, existing symbolic links must
also resolve within the data root; that directory must be controlled by trusted local users.
The SFTP account bounds ``remote_path``, which names one file.

The download appears under ``local_path`` only once it is whole, so a failed one leaves the file of
the run before in place. A file that changes while it is read fails the task, and the retry reads it
again; a sender that pauses for longer than the download takes is not noticed. Senders should
therefore upload under another name and rename the file when it is complete.

Runs share ``local_path`` unless the trigger names another one. To repeat an older run, clear it
from ``download`` on: ``csv_to_parquet`` alone converts what the latest run downloaded.

The download step uses Airflow's native SFTP provider (connection + secret management handled by
Airflow). The JVM ``SftpClient`` is a library for future JVM jobs; no shipped job uses it.
"""

from __future__ import annotations

from datetime import datetime, timezone
from pathlib import Path
from stat import S_ISDIR

from airflow.providers.sftp.hooks.sftp import SFTPHook
from airflow.providers.sftp.operators.sftp import SFTPOperator
from airflow.sdk import DAG, Param, chain
from airflow.sdk.exceptions import AirflowException, AirflowFailException

from datacraft_common import (
    DEFAULT_ARGS, data_path_param, encoding_param, in_order, refuse_unknown_conf, require_safe_sftp_download,
    schema_param, spark_task)


class WholeFileDownload(SFTPOperator):
    """Downloads one file to a temporary name and renames it once it is known to be whole.

    The provider writes straight to the destination, and it cannot tell a finished file from one
    that is still being uploaded: it reads what is there and reports success.
    """

    def execute(self, context):
        target = Path(self.local_filepath)
        # Spark skips names that start with a dot, so the temporary file is never read as input.
        partial = target.with_name(f".{target.name}.part")
        self.sftp_hook = SFTPHook(ssh_conn_id=self.ssh_conn_id)
        with self.sftp_hook.get_managed_conn() as connection:
            before = connection.stat(self.remote_filepath)
            if S_ISDIR(before.st_mode or 0):
                # The provider would copy it in place, file by file, and refuse every later run.
                raise AirflowFailException(f"{self.remote_filepath} is a directory; remote_path names one file")
            # Left behind by a worker that was killed; a link here must not be followed either.
            partial.unlink(missing_ok=True)
            self.local_filepath = str(partial)
            try:
                super().execute(context)
                after = connection.stat(self.remote_filepath)
                if ((before.st_size, before.st_mtime) != (after.st_size, after.st_mtime)
                        or partial.stat().st_size != after.st_size):
                    raise AirflowException(f"{self.remote_filepath} changed while it was downloaded")
                partial.replace(target)
            finally:
                partial.unlink(missing_ok=True)
                self.local_filepath = str(target)
        return str(target)


with DAG(
    dag_id="datacraft_sftp_ingest",
    description="Downloads a CSV over SFTP, converts it to Parquet, and verifies the row count.",
    start_date=datetime(2026, 1, 1, tzinfo=timezone.utc),
    max_active_runs=1,
    schedule=None,
    catchup=False,
    default_args=DEFAULT_ARGS,
    params={
        "remote_path": Param("/upload/input.csv", type="string", minLength=1),
        "local_path": data_path_param("ingest/input.csv", "Download destination for the remote CSV"),
        "output": data_path_param("ingest/output.parquet", "Parquet dataset to overwrite"),
        "header": Param("true", enum=["true", "false"]),
        "delimiter": Param(",", type="string", minLength=1),
        "schema": schema_param(),
        "inferSchema": Param("true", enum=["true", "false"]),
        "multiLine": Param("true", enum=["true", "false"]),
        "encoding": encoding_param(),
    },
    tags=["datacraft", "sftp", "ingest"],
) as dag:
    download = WholeFileDownload(
        task_id="download",
        ssh_conn_id="datacraft_sftp",
        remote_filepath="{{ params.remote_path }}",
        local_filepath="{{ params.local_path }}",
        operation="get",
        create_intermediate_dirs=True,
        pre_execute=in_order(refuse_unknown_conf, require_safe_sftp_download("datacraft_sftp")),
    )

    convert = spark_task(
        "csv_to_parquet",
        "csv-to-parquet",
        params={
            "input": "{{ params.local_path }}", "output": "{{ params.output }}",
            "header": "{{ params.header }}", "delimiter": "{{ params.delimiter }}",
            "schema": "{{ params.schema or '' }}", "inferSchema": "{{ params.inferSchema }}",
            "multiLine": "{{ params.multiLine }}", "encoding": "{{ params.encoding }}",
        },
    )
    count = spark_task(
        "row_count",
        "row-count",
        params={
            "input": "{{ params.output }}", "inputFormat": "parquet",
            "expectedRows": "{{ ti.xcom_pull(task_ids='csv_to_parquet')['metrics']['rows'] }}",
        },
    )

    chain(download, convert, count)
