package com.example.datacraft.spark

import com.example.datacraft.common.Lifecycle
import com.example.datacraft.engine.{
  JobExecutionEngine,
  JobExecutionRequest,
  JobExecutionResult,
  JobRegistry,
  JobStatus,
  ParameterKeys
}
import com.example.datacraft.spark.FileFixtures.deleteRecursively
import org.scalatest.funsuite.AnyFunSuite

import java.nio.channels.Selector
import java.nio.file.{Files, Path}
import java.sql.Timestamp
import scala.jdk.CollectionConverters._

/** Runs the Spark jobs through the engine, on one local core, for the specs that need results. */
trait SparkJobFixture extends AnyFunSuite {

  protected val sparkParameters = Map(
    ParameterKeys.SPARK_MASTER             -> "local[1]",
    ParameterKeys.SPARK_SHUFFLE_PARTITIONS -> "1"
  )

  /**
   * Spark's Netty transport cannot start without working NIO selectors. On Windows the selector
   * wakeup pipe is an AF_UNIX socket, which some profile TEMP trees cannot host; the build points
   * `jdk.net.unixdomain.tmpdir` at the module target directory to avoid that. Any host that still
   * cannot open a selector cancels instead of reporting a project defect. CI fails on a cancel.
   */
  protected def requireNioSelectors(): Unit =
    try {
      val selector = Selector.open()
      selector.close()
    } catch {
      case failure: Throwable =>
        cancel(
          "Spark needs NIO selectors, which this host's JVM cannot open " +
            s"(${failure.getClass.getSimpleName}: ${failure.getMessage}). " +
            "Environment limitation, not a project defect - this suite runs on Linux and in CI."
        )
    }

  /**
   * Hadoop's local file system needs `winutils.exe` (HADOOP_HOME or hadoop.home.dir) to write files
   * on Windows. Writing tests cancel on a Windows host without it; other hosts always run them.
   */
  protected def requireLocalHadoopWrites(): Unit =
    if (
      System.getProperty("os.name", "").startsWith("Windows") &&
      sys.env.get("HADOOP_HOME").forall(_.isBlank) &&
      sys.props.get("hadoop.home.dir").forall(_.isBlank)
    )
      cancel(
        "Hadoop needs winutils (HADOOP_HOME or hadoop.home.dir) to write local files on Windows. " +
          "Environment limitation, not a project defect - this test runs on Linux and in CI."
      )

  protected def execute(
      engine: JobExecutionEngine,
      jobName: String,
      parameters: Map[String, String]
  ): JobExecutionResult =
    engine.execute(
      JobExecutionRequest.of(jobName, Lifecycle.DEV, (sparkParameters ++ parameters).asJava)
    )

  /**
   * The Spark jobs with an explicit data root, so an ambient `DATACRAFT_DATA_ROOT` cannot confine
   * the temporary paths these tests use.
   */
  protected def newEngine(dataRoot: Option[String] = None): JobExecutionEngine = {
    val registry = new JobRegistry()
    List(new SparkVersionJob, new CsvToParquetJob(dataRoot), new RowCountJob)
      .foreach(registry.register)
    new JobExecutionEngine(registry)
  }

  /**
   * Converts and counts `input` against an existing output: both must fail with `message`, and the
   * output must stay as it was.
   */
  protected def assertRefused(
      workDir: Path,
      input: Path,
      message: String,
      options: Map[String, String] = Map.empty
  ): Unit = {
    val output = workDir.resolve("existing")
    Files.createDirectory(output)
    Files.writeString(output.resolve("sentinel"), "keep")
    val schema    = "schema" -> "id INT, amount DECIMAL(10,2)"
    val engine    = newEngine()
    val converted = execute(
      engine,
      "csv-to-parquet",
      options ++ Map("input" -> input.toString, "output" -> output.toString, schema)
    )
    assert(converted.status() == JobStatus.FAILED, converted.message())
    assert(converted.message() == message)
    assert(Files.readString(output.resolve("sentinel")) == "keep")
    val counted = execute(
      engine,
      "row-count",
      options ++ Map("input" -> input.toString, "inputFormat" -> "csv", schema)
    )
    assert(counted.status() == JobStatus.FAILED, counted.metrics())
    assert(counted.message() == message)
  }

  /**
   * The columns `csv-to-parquet` would write for `content`, with their inferred types; `instants`
   * shows timestamps in UTC instead of in the zone of this JVM.
   */
  protected def inferred(
      content: String,
      parameters: Map[String, String] = Map.empty,
      instants: Boolean = false
  ): DataFrameView = {
    val workDir = Files.createTempDirectory("datacraft-spark-inference")
    try {
      val file = Files.writeString(workDir.resolve("input.csv"), content)
      SparkSessions.withSession(
        SparkRuntimeConfig.local("inference").copy(master = "local[1]")
      ) { spark =>
        val options = CsvReadOptions(parameters, inferSchema = true)
        val frame   =
          CsvInput.read(spark, file.toString, options, CsvReadOptions.schema(parameters)).frame
        DataFrameView(
          frame.schema.fields.map(field => field.name -> field.dataType.typeName).toMap,
          frame
            .collect()
            .map(_.toSeq.map {
              case time: Timestamp if instants => time.toInstant.toString
              case value                       => String.valueOf(value)
            })
            .toSeq
        )
      }
    } finally deleteRecursively(workDir)
  }

  protected case class DataFrameView(types: Map[String, String], rows: Seq[Seq[String]])
}
