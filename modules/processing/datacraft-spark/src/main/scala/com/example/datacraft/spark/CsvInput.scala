package com.example.datacraft.spark

import com.example.datacraft.engine.ParameterKeys
import org.apache.spark.sql.{Column, DataFrame, SparkSession}
import org.apache.spark.sql.functions.bool_or
import org.apache.spark.sql.types.{
  DataType,
  DecimalType,
  DoubleType,
  StringType,
  StructField,
  StructType,
  TimestampNTZType,
  TimestampType
}

import java.nio.charset.Charset
import java.util.Locale

/**
 * A CSV dataset to convert: `frame` holds its typed columns, `last` is the last one of its files,
 * which partition directories (`day=.../a.csv`) follow in the frame.
 */
private[spark] final class CsvInput private (val frame: DataFrame, last: Option[StructField]) {

  /**
   * Fails when the last column kept a carriage return from the end of its lines. The CSV reader
   * learns the line ending from the first line of a file; in a file that starts with LF and goes on
   * with CRLF, every later record then ends in a CR that nobody sees and no comparison matches. The
   * columns are read already, so this costs no further pass over the input.
   */
  def requireOneLineEnding(): Unit =
    last.foreach { column =>
      CsvInput.requireNoStrayReturn(
        column,
        column.name.endsWith("\r") || column.dataType == StringType &&
          !frame.filter(CsvInput.column(frame, column).endsWith("\r")).isEmpty
      )
    }
}

private[spark] object CsvInput {

  /**
   * Reads the CSV at `path` with [[CsvReadOptions]] and the `declared` schema, and checks that it
   * has data files and holds text in its encoding. Types that Spark inferred are corrected where
   * they are not what the file says; see [[settled]].
   *
   * Values from directory names follow the same rule as those in the files: `store=001` is a number
   * only when types are inferred or the schema says so.
   */
  def read(
      spark: SparkSession,
      path: String,
      options: Map[String, String],
      declared: Option[String]
  ): CsvInput = {
    val infers = declared.isEmpty && options("inferSchema").toBoolean
    if (!infers) readDirectoryValuesAsText(spark)
    val typed = DataFrames.requireDataFiles(
      DataFrames.read(spark, "csv", path, options, declared),
      ParameterKeys.INPUT
    )
    val partitions = DataFrames.requireText(
      spark,
      path,
      Charset.forName(options("encoding")),
      ParameterKeys.INPUT
    )
    if (declared.nonEmpty) requireNoDecimalComma(spark, path, options, typed)
    val header =
      if (partitions.isEmpty || declared.nonEmpty) typed.columns.toSeq
      // What the files themselves hold: a partition column may be one of theirs, too.
      else
        DataFrames
          .read(spark, "csv", path, asText(options) + ("recursiveFileLookup" -> "true"))
          .columns
          .toSeq
    val fromDirectory = (name: String) => partitions(name.toLowerCase(Locale.ROOT))
    val last          = header.reverseIterator
      .dropWhile(name => declared.nonEmpty && fromDirectory(name))
      .nextOption()
      .filterNot(fromDirectory)
      .map(typed.schema(_))
    val frame =
      if (infers) settled(spark, path, options, typed, last, header.exists(fromDirectory))
      else typed
    new CsvInput(frame, last)
  }

  /**
   * Checks inferred types against the text of the columns they may be wrong for; without such a
   * column nothing is read again.
   *
   * Spark takes a time alone, `08:30` or `T8`, for a timestamp and adds the day of the run, so the
   * same file would give another value tomorrow. It reads a month, `2026-01`, or a part number,
   * `1234-5`, as the first day of that month, and `12D` and `12F` as the number 12, because Java
   * writes numbers so. A column that holds one of these is read as text instead.
   *
   * In a file with mixed line endings (see [[CsvInput.requireOneLineEnding]]) a last column of
   * integers is inferred as doubles: only a double may have white space, the carriage return,
   * around it. That fails. Dates have it removed as well but keep their type and value.
   */
  private def settled(
      spark: SparkSession,
      path: String,
      options: Map[String, String],
      typed: DataFrame,
      last: Option[StructField],
      filesHoldPartition: Boolean
  ): DataFrame = {
    val fields   = typed.schema.fields.toSeq
    val suspects = fields.flatMap(field => misread(field.dataType).map(field -> _))
    if (suspects.isEmpty) return typed

    readDirectoryValuesAsText(spark)
    val text   = DataFrames.read(spark, "csv", path, asText(options))
    val double = last.filter(_.dataType == DoubleType)
    val checks = suspects.map { case (field, test) => test(column(text, field)) } ++
      double.map(field => column(text, field).endsWith("\r"))
    val found = anyOf(text, checks)

    double.foreach(field => requireNoStrayReturn(field, found.last))
    val texts = suspects.zip(found).collect { case ((field, _), true) => field.name }.toSet
    if (texts.isEmpty) return typed
    val corrected =
      fields.map(field => if (texts(field.name)) field.copy(dataType = StringType) else field)
    // Spark leaves a partition column out of a given schema, so a file that holds it as well would
    // not match any more. The casts read every value as the inference did: it accepted them all.
    if (filesHoldPartition)
      text.select(corrected.map(f => column(text, f).cast(f.dataType).as(f.name)): _*)
    else
      DataFrames.read(spark, "csv", path, asText(options), Some(StructType(corrected).toDDL))
  }

  /** What shows that a value inferred as `inferred` is something else; none for other types. */
  private def misread(inferred: DataType): Option[Column => Column] = inferred match {
    case TimestampType | TimestampNTZType =>
      Some(value =>
        value =!= "" &&
          !value.rlike("^[\\s\\p{Cntrl}]*[+-]?[0-9]{4,}-[0-9]{1,2}-[0-9]{1,2}")
      )
    case DoubleType => Some(_.rlike("[0-9.][dDfF][\\s\\p{Cntrl}]*$"))
    case _          => None
  }

  /**
   * Fails when a column declared as DECIMAL has a comma that may be the decimal one. Spark drops
   * every comma before it reads the number, so `19,99` would be stored as 1999 and the job would
   * succeed. A comma surely separates thousands when a point follows the groups, `1,234.50`, or
   * when there are several of them, `1,234,567`.
   */
  private def requireNoDecimalComma(
      spark: SparkSession,
      path: String,
      options: Map[String, String],
      typed: DataFrame
  ): Unit = {
    val fields   = typed.schema.fields.toSeq
    val decimals = fields.filter(_.dataType.isInstanceOf[DecimalType])
    if (decimals.nonEmpty) {
      val schema = StructType(fields.map(_.copy(dataType = StringType))).toDDL
      val text   = DataFrames.read(spark, "csv", path, options, Some(schema))
      val found  = anyOf(
        text,
        decimals.map { field =>
          val value = column(text, field)
          value.contains(",") && !value.rlike(
            "^[\\s\\p{Cntrl}]*[+-]?[0-9]{1,3}" +
              "((,[0-9]{2,3})*,[0-9]{3}\\.[0-9]*|(,[0-9]{2,3})+,[0-9]{3})[\\s\\p{Cntrl}]*$"
          )
        }
      )
      decimals.zip(found).collectFirst { case (field, true) => field.name }.foreach { name =>
        throw new IllegalArgumentException(
          s"requirement failed: ${ParameterKeys.INPUT} has a comma in the DECIMAL column $name " +
            "that is not surely a thousands separator; write the numbers with a point before the " +
            "decimals"
        )
      }
    }
  }

  /** Whether each of `checks` holds for any row; one pass over the input answers them all. */
  private def anyOf(frame: DataFrame, checks: Seq[Column]): Seq[Boolean] = {
    // Without a single value to look at, bool_or answers null.
    val answer = frame.agg(bool_or(checks.head), checks.tail.map(bool_or): _*).head()
    checks.indices.map(index => !answer.isNullAt(index) && answer.getBoolean(index))
  }

  private def asText(options: Map[String, String]): Map[String, String] =
    options + ("inferSchema" -> "false")

  /** The session belongs to one job run, so no other query sees the change. */
  private def readDirectoryValuesAsText(spark: SparkSession): Unit =
    spark.conf.set("spark.sql.sources.partitionColumnTypeInference.enabled", "false")

  private def requireNoStrayReturn(last: StructField, stray: Boolean): Unit =
    require(
      !stray,
      s"${ParameterKeys.INPUT} mixes line endings: values of the last column " +
        s"(${last.name.stripSuffix("\r")}) end in a carriage return; write the file with one kind " +
        "of line ending, and no carriage return at the end of a quoted value"
    )

  /** The column of that field, with dots and backticks in its name taken literally. */
  private def column(frame: DataFrame, field: StructField): Column =
    frame.col("`" + field.name.replace("`", "``") + "`")
}
