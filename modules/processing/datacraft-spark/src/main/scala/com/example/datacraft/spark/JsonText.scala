package com.example.datacraft.spark

import org.apache.spark.sql.SparkSession
import org.apache.spark.sql.functions.{col, input_file_name}

private[spark] object JsonText {

  /**
   * Fails on a JSON input with a line that goes on after its first object or array. Spark reads
   * that one and drops the rest of the line without a word, also in FAILFAST mode, so two files
   * that were joined without a line break between them would count one record too few.
   */
  def check(spark: SparkSession, path: String, parameter: String): Unit = {
    val lines = DataFrames.lines(spark, path)
    val found = lines
      .select(input_file_name(), col(lines.columns.head))
      .rdd
      .collect { case row if goesOn(row.getString(1)) => row.getString(0) }
      .countByValue()
    require(
      found.isEmpty,
      s"$parameter has text behind a JSON value: ${found.values.sum} line(s), the first in " +
        s"${found.keys.min}; write one value per line"
    )
  }

  /**
   * Whether `line` holds anything but white space after the object or array it starts with. What is
   * no such value, or is never closed, is left to the JSON reader, which fails on it. That reader
   * also takes strings in single quotes.
   */
  private[spark] def goesOn(line: String): Boolean = {
    val start = line.indexWhere(c => !c.isWhitespace && c != ByteOrderMark)
    if (start < 0 || line(start) != '{' && line(start) != '[') return false
    var depth = 0
    var quote = NoQuote
    var at    = start
    while (at < line.length) {
      val c = line(at)
      if (quote != NoQuote) {
        if (c == '\\') at += 1 // the escaped character says nothing
        else if (c == quote) quote = NoQuote
      } else if (c == '"' || c == '\'') quote = c
      else if (c == '{' || c == '[') depth += 1
      else if (c == '}' || c == ']') {
        depth -= 1
        if (depth == 0) return line.indexWhere(!_.isWhitespace, at + 1) >= 0
      }
      at += 1
    }
    false
  }

  private val ByteOrderMark = '\uFEFF'
  private val NoQuote       = '\u0000'
}
