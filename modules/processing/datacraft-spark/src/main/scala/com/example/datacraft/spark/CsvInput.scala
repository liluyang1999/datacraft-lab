package com.example.datacraft.spark

import com.example.datacraft.engine.ParameterKeys
import org.apache.spark.sql.{Column, DataFrame, SparkSession}
import org.apache.spark.sql.functions.udf
import org.apache.spark.sql.types.{
  DataType,
  DateType,
  DecimalType,
  DoubleType,
  StringType,
  StructField,
  StructType,
  TimestampNTZType,
  TimestampType
}

import java.math.{BigDecimal => JavaBigDecimal}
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
   * Reads the CSV at `path` with [[CsvReadOptions]] and the `declared` schema, after checking that
   * Spark reads all its files and that their text is sound (see [[CsvText]]). Types that Spark
   * inferred are corrected where they are not what the file says; see [[settled]].
   *
   * Values from directory names follow the same rule as those in the files: `store=001` is a number
   * only when types are inferred or the schema says so.
   */
  def read(
      spark: SparkSession,
      path: String,
      requested: Map[String, String],
      declared: Option[String]
  ): CsvInput = {
    val infers = declared.isEmpty && requested("inferSchema").toBoolean
    if (!infers) readDirectoryValuesAsText(spark)
    DataFrames.requireDataFiles(spark, path, ParameterKeys.INPUT)
    val text       = CsvText.check(spark, path, requested, ParameterKeys.INPUT)
    val partitions = text.partitions
    val options    = requested ++ text.lineEnding.map("lineSep" -> _)
    val typed      = DataFrames.read(spark, "csv", path, options, declared)
    val header     =
      if (partitions.isEmpty || declared.nonEmpty) typed.columns.toSeq
      // What the files themselves hold: a partition column may be one of theirs, too.
      else
        DataFrames
          .read(spark, "csv", path, asText(options) + ("recursiveFileLookup" -> "true"))
          .columns
          .toSeq
    val fromDirectory = (name: String) => partitions(name.toLowerCase(Locale.ROOT))
    val inFiles       = header.filterNot(name => declared.nonEmpty && fromDirectory(name))
    if (inFiles.length == 1 && requested("multiLine").toBoolean)
      CsvText.requireOneLineEnding(spark, path, requested, ParameterKeys.INPUT)
    if (declared.nonEmpty) requireWhatTypesHold(spark, path, options, typed)
    val last = inFiles.lastOption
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
   * writes numbers so. Two types hold less than the file may say: a double changes numbers that are
   * long, large or small (see [[changedByDouble]]), and a timestamp keeps microseconds. A column
   * that holds one of these is read as text instead.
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
    val found = DataFrames.anyOf(text, checks)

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
          !value.rlike(Day) ||
          value.rlike("\\.[0-9]{6}[0-9]*[1-9]")
      )
    case DoubleType =>
      val changed = udf((value: String) => value != null && changedByDouble(value))
      // So long a whole number is an identifier, even where a double happens to hold it.
      Some(value =>
        changed(value) || value.rlike("^[\\s\\p{Cntrl}]*[+-]?[0-9]{16,}[\\s\\p{Cntrl}]*$")
      )
    case _ => None
  }

  /**
   * Whether the double that Java reads from `text` is another number than the one written there:
   * `9007199254740993.0` becomes `9007199254740992`, `1E-400` zero and a code like `12e4567`
   * infinity. It is the same when the double, rounded to the digits of the text, gives the text, so
   * `0.10000000000000001` is the 0.1 that a program wrote with all its digits. Programs differ in
   * how they round a tie, so half a unit of the last digit is allowed to both sides. What only Java
   * calls a number, `12D`, counts as changed; `NaN`, `Infinity` and an empty value do not.
   */
  private[spark] def changedByDouble(text: String): Boolean = {
    val number = text.trim
    number.exists(c => c >= '0' && c <= '9') && {
      try {
        val double = number.toDouble
        if (double.isInfinite) true
        else {
          val written = new JavaBigDecimal(number)
          if (double == 0) written.signum != 0
          else
            new JavaBigDecimal(double)
              .subtract(written)
              .abs
              .multiply(JavaBigDecimal.TWO)
              .compareTo(written.ulp) > 0 &&
            // Beside a power of two the shortest text of a double may not be the nearest one.
            new JavaBigDecimal(double.toString).compareTo(written) != 0
        }
      } catch { case _: NumberFormatException => true }
    }
  }

  /**
   * What shows that Spark would store something else than a value declared as `declared` says, and
   * the message that says so about a column; none for other types.
   *
   * It drops every comma before it reads a DECIMAL, so `19,99` would be stored as 1999 and the job
   * would succeed. A comma surely separates thousands when a point follows the groups, `1,234.50`,
   * or when there are several of them, `1,234,567`. Of a DATE it drops all that follows the day,
   * `2026-01-05 23:59` as well as `2026-01-05 n/a`; only midnight says nothing that would be lost.
   * It also adds what a date lacks: `2026-01` is stored as the first of January, and `45296`, the
   * number by which a spreadsheet means 2024-01-05, as the first day of the year 45296. To a
   * TIMESTAMP that is a time alone, `08:30`, it adds the day of the run.
   */
  private def altered(declared: DataType): Option[(Column => Column, String => String)] =
    declared match {
      case _: DecimalType =>
        Some(
          (
            value =>
              value.contains(",") && !value.rlike(
                "^[\\s\\p{Cntrl}]*[+-]?[0-9]{1,3}" +
                  "((,[0-9]{2,3})*,[0-9]{3}\\.[0-9]*|(,[0-9]{2,3})+,[0-9]{3})[\\s\\p{Cntrl}]*$"
              ),
            name =>
              s"a comma in the DECIMAL column $name that is not surely a thousands separator; write " +
                "the numbers with a point before the decimals"
          )
        )
      case TimestampType | TimestampNTZType =>
        Some(
          (
            value => value =!= "" && !value.rlike(Day),
            name =>
              s"a value without a full date in the TIMESTAMP column $name; write times as " +
                "2026-01-05 08:30:00, or declare the column as STRING"
          )
        )
      case DateType =>
        Some(
          (
            value =>
              value =!= "" && !value.rlike(
                s"$Day([ T]00?:00(:00([.]0+)?)?( ?(Z|[+-][0-9]{2}(:?[0-9]{2})?))?)?[\\s\\p{Cntrl}]*$$"
              ),
            name =>
              s"a value that is not a date alone in the DATE column $name; write dates as " +
                "2026-01-05, or declare the column as STRING, or as TIMESTAMP when it holds times " +
                "of day"
          )
        )
      case _ => None
    }

  /** A date at the start of a value. */
  private val Day = "^[\\s\\p{Cntrl}]*[+-]?[0-9]{4,}-[0-9]{1,2}-[0-9]{1,2}"

  /** Fails when a column holds a value that its declared type would change; see [[altered]]. */
  private def requireWhatTypesHold(
      spark: SparkSession,
      path: String,
      options: Map[String, String],
      typed: DataFrame
  ): Unit = {
    val fields   = typed.schema.fields.toSeq
    val suspects = fields.flatMap(field => altered(field.dataType).map(field -> _))
    if (suspects.nonEmpty) {
      val schema = StructType(fields.map(_.copy(dataType = StringType))).toDDL
      val text   = DataFrames.read(spark, "csv", path, options, Some(schema))
      val found  = DataFrames.anyOf(
        text,
        suspects.map { case (field, (test, _)) => test(column(text, field)) }
      )
      suspects.zip(found).collectFirst { case ((field, (_, message)), true) =>
        throw new IllegalArgumentException(
          s"requirement failed: ${ParameterKeys.INPUT} has ${message(field.name)}"
        )
      }
    }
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
    DataFrames.column(frame, field.name)
}
