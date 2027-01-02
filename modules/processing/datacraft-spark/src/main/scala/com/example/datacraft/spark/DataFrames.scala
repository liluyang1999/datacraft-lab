package com.example.datacraft.spark

import org.apache.hadoop.fs.Path
import org.apache.hadoop.mapreduce.lib.output.FileOutputCommitter
import org.apache.spark.sql.functions.bool_or
import org.apache.spark.sql.types.{StringType, StructField, StructType}
import org.apache.spark.sql.{Column, DataFrame, SparkSession}

import java.net.URI
import java.util.Locale

/** Reusable, format-agnostic Spark read/write helpers shared by all data jobs. */
object DataFrames {

  def read(
      spark: SparkSession,
      format: String,
      path: String,
      options: Map[String, String] = Map.empty,
      schema: Option[String] = None
  ): DataFrame = {
    // Since 4.0 Spark's readers accept only a short list of charsets unless this conf is set. The
    // session belongs to one job run, so no other query sees the change.
    if (options.get("encoding").exists(!SparkCharsets.contains(_)))
      spark.conf.set(JdkCharsetsConf, "true")
    val reader = spark.read.format(format).options(options)
    schema.foreach(reader.schema)
    reader.load(path)
  }

  /** Lets Spark's readers decode with any charset of the JDK, such as GBK or Shift_JIS. */
  private val JdkCharsetsConf = "spark.sql.legacy.javaCharsets"

  /**
   * The canonical names of the ASCII-compatible charsets Spark reads without [[JdkCharsetsConf]].
   */
  private val SparkCharsets = Set("UTF-8", "ISO-8859-1", "US-ASCII")

  /**
   * The lines of the files that a read of `path` covers: their text in the first column, then the
   * columns that come from partition directories, `day=1`.
   *
   * The text source calls its one column "value", and a partition of that name takes its place. So
   * the text gets a name that no partition of this input has.
   */
  def lines(spark: SparkSession, path: String): DataFrame = {
    val source = spark.read.format("text")
    val names  = source.load(path).columns.map(_.toLowerCase(Locale.ROOT)).toSet
    val line   = Iterator.from(0).map(number => s"line$number").filterNot(names).next()
    source.schema(StructType(Seq(StructField(line, StringType)))).load(path)
  }

  /**
   * Fails when a file-based read of `path` would cover no data file, or not all of them. Spark's
   * file listing skips names starting with `_` or `.`, so such a file, a directory holding only
   * such files and an empty directory all read as zero rows once a schema is given, and an
   * overwrite would then replace good output with an empty dataset. A header-only file is a data
   * file: it reads as zero rows and passes.
   *
   * Spark leaves other files out without a word, so these fail as well: those in subdirectories of
   * a directory, unless the subdirectories name partitions, `day=1`; and, once one of them does,
   * those that lie beside the partitions.
   */
  def requireDataFiles(spark: SparkSession, path: String, parameter: String): Unit = {
    val listed      = lines(spark, path)
    val files       = dataFiles(spark, path)
    val partitioned = listed.columns.length > 1
    // The listing of partitioned data names every file, also those that a read then leaves out.
    val omitted =
      if (partitioned) files.filterNot(isInPartition(new Path(path), _))
      else files.filterNot(listed.inputFiles.toSet)
    require(
      omitted.isEmpty,
      s"$parameter holds ${omitted.length} data file(s) " +
        (if (partitioned) "beside its partition directories" else "in subdirectories") +
        s" that Spark does not read, the first is ${omitted.min}; name the directory that holds " +
        "the files"
    )
    require(
      files.nonEmpty,
      s"$parameter contains no data files (Spark skips names starting with _ or .)"
    )
  }

  /** Whether a directory between `root` and `file` names a partition. */
  private def isInPartition(root: Path, file: String): Boolean = {
    val above = root.toUri.getPath
    Iterator
      .iterate(new Path(new URI(file)).getParent)(_.getParent)
      .takeWhile(directory => directory != null && !above.endsWith(directory.toUri.getPath))
      .exists(_.getName.contains("="))
  }

  /** The data files at `path` and in every directory below it. */
  def dataFiles(spark: SparkSession, path: String): Seq[String] =
    spark.read.format("text").option("recursiveFileLookup", "true").load(path).inputFiles.toSeq

  /**
   * Whether the directory or file at `path` holds a dataset that was written to its end. Spark
   * deletes the old files first and keeps the new ones in `_temporary` until all are written, so a
   * write that was interrupted leaves an empty directory or one with that name in it.
   */
  def isComplete(spark: SparkSession, path: String): Boolean = {
    val root       = new Path(path)
    val fileSystem = root.getFileSystem(spark.sparkContext.hadoopConfiguration)
    fileSystem.getFileStatus(root).isFile ||
    !fileSystem.exists(new Path(root, FileOutputCommitter.PENDING_DIR_NAME)) &&
    dataFiles(spark, path).nonEmpty
  }

  /**
   * Fails when rows of `schema` would not become part of the dataset at `path`.
   *
   * Spark appends files without a look at those that are there. Reading the dataset then takes the
   * columns of one of them: others disappear, and a type that differs fails only then. Files beside
   * the partition directories of a dataset are not read at all. A write that was killed leaves the
   * files it had finished in `_temporary`; the commit of the next one would publish them as well,
   * so its rows would be more than it reports.
   */
  def requireAppendable(spark: SparkSession, path: String, schema: StructType): Unit = {
    val pending = new Path(path, FileOutputCommitter.PENDING_DIR_NAME)
    require(
      !pending.getFileSystem(spark.sparkContext.hadoopConfiguration).exists(pending),
      s"Output holds what an interrupted write left: $pending; remove it before you append"
    )
    if (dataFiles(spark, path).nonEmpty) {
      val partitions = lines(spark, path).columns.tail
      require(
        partitions.isEmpty,
        s"Output $path is partitioned by ${partitions.mkString(", ")}; rows appended beside its " +
          "partitions are never read, so append to another output"
      )
      // Spark resolves the columns of a file by name, without regard to case or order.
      def types(of: StructType) =
        of.fields.map(field => field.name.toLowerCase(Locale.ROOT) -> field.dataType.sql).toMap
      val existing = types(spark.read.parquet(path).schema)
      val added    = types(schema)
      (existing.keySet ++ added.keySet).toSeq.sorted
        .find(name => existing.get(name) != added.get(name))
        .foreach { name =>
          throw new IllegalArgumentException(
            s"requirement failed: Output $path has other columns than the rows to append: $name is " +
              s"${existing.getOrElse(name, "missing")} there and ${added.getOrElse(name, "missing")} " +
              "here; set schema to the columns of the output"
          )
        }
    }
  }

  /**
   * Fails when a column that the `declared` schema calls NOT NULL has no value in some row. The
   * readers of Spark accept the words and forget them, so nobody would learn that the rule is
   * broken.
   */
  def requireNotNull(data: DataFrame, declared: Option[String], parameter: String): Unit = {
    val names = declared.toSeq
      .flatMap(StructType.fromDDL(_).fields)
      .filterNot(_.nullable)
      .map(_.name.toLowerCase(Locale.ROOT))
      .toSet
    val required = data.columns.toSeq.filter(name => names(name.toLowerCase(Locale.ROOT)))
    if (required.nonEmpty)
      required
        .zip(anyOf(data, required.map(column(data, _).isNull)))
        .collectFirst { case (name, true) =>
          throw new IllegalArgumentException(
            s"requirement failed: $parameter has rows without a value in the NOT NULL column $name"
          )
        }
  }

  /** Whether each of `checks` holds for any row; one pass over the data answers them all. */
  private[spark] def anyOf(data: DataFrame, checks: Seq[Column]): Seq[Boolean] = {
    // Without a single value to look at, bool_or answers null.
    val answer = data.agg(bool_or(checks.head), checks.tail.map(bool_or): _*).head()
    checks.indices.map(index => !answer.isNullAt(index) && answer.getBoolean(index))
  }

  /** The column of that name, with dots and backticks in it taken literally. */
  private[spark] def column(data: DataFrame, name: String): Column =
    data.col("`" + name.replace("`", "``") + "`")

  def write(
      dataFrame: DataFrame,
      format: String,
      path: String,
      mode: String = "overwrite",
      options: Map[String, String] = Map.empty
  ): Unit =
    dataFrame.write.format(format).mode(mode).options(options).save(path)
}
