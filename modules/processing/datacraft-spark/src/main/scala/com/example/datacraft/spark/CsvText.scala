package com.example.datacraft.spark

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.compress.CompressionCodecFactory
import org.apache.spark.rdd.RDD
import org.apache.spark.sql.SparkSession
import org.apache.spark.sql.functions.{col, input_file_name}
import org.apache.spark.util.SerializableConfiguration

import java.io.{InputStream, InputStreamReader}
import java.net.URI
import java.nio.{ByteBuffer, CharBuffer}
import java.nio.charset.{Charset, CharsetDecoder, CodingErrorAction, StandardCharsets}
import java.util.Locale
import scala.util.Using

/**
 * What the text of a CSV input says before Spark parses it: `partitions` holds the lower-case names
 * of the columns that come from its directories, `lineEnding` the one to name to Spark where Spark
 * would take another one for it.
 */
private[spark] final case class CsvText(partitions: Set[String], lineEnding: Option[String])

private[spark] object CsvText {

  /**
   * Fails on a CSV input that Spark would read without an error but not as it is meant: one that
   * holds no text at all, bytes that are not valid in the charset of `options`, or a quote that is
   * never closed or has text behind it. `options` are those of [[CsvReadOptions]].
   *
   * An export that broke off at once leaves a file without a header or a record, one on a full disk
   * a file of NULs. With a schema given Spark reads it as zero rows, and an overwrite would replace
   * good output with an empty dataset; a file that means "no records" has its header line.
   *
   * Spark's CSV reader puts U+FFFD in the place of bytes it cannot decode and succeeds, so a file
   * written in another encoding would be converted into damaged text. A wrong encoding whose bytes
   * happen to be valid in the charset cannot be told apart and still passes, with one exception: a
   * file that begins with the UTF-8 byte order mark is UTF-8.
   *
   * At the end of a file, or of a line with `multiLine=false`, the reader closes a quoted value by
   * itself. Every record after a quote that was left open would become part of that one value. So
   * would the records after a closing quote with text behind it where the delimiter has several
   * characters; where it has one, the reader fails and quotes the data.
   *
   * This reads the input once more, as raw lines (decompressed the way the CSV reader would). With
   * `multiLine=true` it reads files that hold a quote another time, because there a value may go on
   * over any number of lines.
   */
  def check(
      spark: SparkSession,
      path: String,
      options: Map[String, String],
      parameter: String
  ): CsvText = {
    val charset   = Charset.forName(options("encoding"))
    val multiLine = options("multiLine").toBoolean
    val lines     = DataFrames.lines(spark, path)
    val files     = lines.inputFiles.toSeq
    if (charset != StandardCharsets.UTF_8) requireNoUtf8Mark(spark, files, charset, parameter)
    val found = readLines(
      // The text source keeps the bytes of each line as they are; the cast hands them over.
      lines.select(input_file_name(), col(lines.columns.head).cast("binary")).rdd.map { row =>
        row.getString(0) -> row.getAs[Array[Byte]](1)
      },
      charset.name(),
      if (multiLine) None else Some(options)
    )
    require(
      found.undecodable.count == 0,
      s"$parameter is not valid ${charset.name()}: ${found.undecodable.count} line(s) cannot be " +
        s"decoded, the first in ${found.undecodable.first}; set encoding to the charset the data " +
        "was written in"
    )
    require(found.text, s"$parameter is empty: it holds no line of text")
    requireNothingBehindQuotes(found.malformed, "line(s), the first in", parameter)
    require(
      found.open.count == 0,
      s"$parameter has a quoted value that does not end on its line: ${found.open.count} " +
        s"line(s), the first in ${found.open.first}; set multiLine=true when values hold line " +
        "breaks"
    )
    val partitions = lines.columns.tail.map(_.toLowerCase(Locale.ROOT)).toSet
    val lineEnding =
      if (multiLine && found.quoted) requireClosedQuotes(spark, files, options, parameter) else None
    CsvText(partitions, lineEnding)
  }

  /** How many things were found, and the first file, by name, that has one. */
  private final case class Found(count: Long = 0L, first: String = "") {
    def +(file: String): Found  = Found(count + 1, earlier(first, file))
    def ++(other: Found): Found = Found(count + other.count, earlier(first, other.first))
  }

  /** What the lines of an input hold: `text` and `quoted` tell whether any has text or a quote. */
  private final case class Lines(
      undecodable: Found,
      malformed: Found,
      open: Found,
      text: Boolean,
      quoted: Boolean
  ) {
    def ++(other: Lines): Lines = Lines(
      undecodable ++ other.undecodable,
      malformed ++ other.malformed,
      open ++ other.open,
      text || other.text,
      quoted || other.quoted
    )
  }

  /**
   * Decodes every line strictly. With `single`, the options of a CSV whose records are lines, it
   * follows the quotes of each line as well.
   */
  private def readLines(
      lines: RDD[(String, Array[Byte])],
      charset: String,
      single: Option[Map[String, String]]
  ): Lines = lines
    .mapPartitions { rows =>
      val decoder = Charset
        .forName(charset)
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
      val scratch     = CharBuffer.allocate(BufferSize)
      val quotes      = single.map(quotesOf)
      var undecodable = Found()
      var malformed   = Found()
      var open        = Found()
      var text        = false
      var quoted      = false
      rows.foreach { case (file, line) =>
        // No charset in use here writes a part of another character as the byte of a quote.
        val holdsQuote = line.contains('"'.toByte)
        val follower   = if (holdsQuote) quotes else None
        follower.foreach(_.reset())
        if (!decode(decoder, scratch, line, follower)) undecodable += file
        else {
          if (follower.exists(_.malformed)) malformed += file
          if (follower.exists(_.open)) open += file
          text ||= line.exists(byte => (byte & 0xff) > ' ')
        }
        quoted ||= holdsQuote
      }
      Iterator.single(Lines(undecodable, malformed, open, text, quoted))
    }
    .fold(Lines(Found(), Found(), Found(), text = false, quoted = false))(_ ++ _)

  /** Characters decoded at a time; the text is only checked, so it is never kept. */
  private val BufferSize = 8192

  /**
   * Whether `bytes` are a complete text in the decoder's charset. The characters go into `scratch`,
   * from there to `quotes`, and are discarded, so a long line costs no second copy of itself.
   */
  private def decode(
      decoder: CharsetDecoder,
      scratch: CharBuffer,
      bytes: Array[Byte],
      quotes: Option[CsvQuotes]
  ): Boolean = {
    def handOver(): Unit = {
      scratch.flip()
      quotes.foreach(follower => while (scratch.hasRemaining) follower.accept(scratch.get()))
      scratch.clear()
      ()
    }
    val input = ByteBuffer.wrap(bytes)
    decoder.reset()
    scratch.clear()
    // With no more input to come, a character cut short at the end is an error as well.
    var result = decoder.decode(input, scratch, true)
    while (result.isOverflow) {
      handOver()
      result = decoder.decode(input, scratch, true)
    }
    if (result.isError) false
    else {
      handOver()
      while (decoder.flush(scratch).isOverflow) handOver()
      handOver()
      true
    }
  }

  private def quotesOf(options: Map[String, String]): CsvQuotes =
    new CsvQuotes(CsvReadOptions.separator(options("delimiter")), options("escape").head)

  private def requireNothingBehindQuotes(found: Found, where: String, parameter: String): Unit =
    require(
      found.count == 0,
      s"$parameter has text behind a closing quote: ${found.count} $where ${found.first}; a " +
        "quote inside a value is not escaped, or one before it is not closed"
    )

  /**
   * Follows the quotes of each file to its end, and fails when one ends inside a quoted value or
   * has text behind one.
   *
   * Returns the line ending of the files when Spark would take another one for it. Spark's reader
   * uses the first line break of a file, even one inside a quoted header such as spreadsheets
   * write, and then keeps a carriage return at the end of every record or joins several of them. It
   * can be given one ending for all files only, so files that differ fail in that case.
   */
  private def requireClosedQuotes(
      spark: SparkSession,
      files: Seq[String],
      options: Map[String, String],
      parameter: String
  ): Option[String] = {
    val configuration = new SerializableConfiguration(spark.sparkContext.hadoopConfiguration)
    val (malformed, open, misled, endings) = overFiles(spark, files)
      .map { file =>
        val quotes = quotesOf(options)
        withText(new Path(new URI(file)), configuration.value)(follow(_, options, quotes))
        def when(holds: Boolean): Found = if (holds) Found() + file else Found()
        (
          when(quotes.malformed),
          when(quotes.open),
          when(quotes.misleads),
          Set(quotes.lineEnding).filter(_.nonEmpty)
        )
      }
      .fold((Found(), Found(), Found(), Set.empty[String])) { case ((a, b, c, d), (w, x, y, z)) =>
        (a ++ w, b ++ x, c ++ y, d ++ z)
      }
    requireNothingBehindQuotes(malformed, "file(s), the first is", parameter)
    require(
      open.count == 0,
      s"$parameter ends inside a quoted value: ${open.count} file(s), the first is " +
        s"${open.first}; the file is cut off, or a quote in it is not closed"
    )
    require(
      misled.count == 0 || endings.size == 1,
      s"$parameter mixes line endings between its files, and a quoted value hides the one of " +
        s"${misled.first}; write all files with one kind of line ending"
    )
    if (misled.count == 0) None else endings.headOption
  }

  /**
   * Fails when a file has two kinds of line ending outside its quotes. Only the reader of whole
   * files, `multiLine=true`, needs this, and only for files of one column: it ends a record at the
   * first kind alone, and with no delimiter to stop at it takes the lines between two of those for
   * one value. With more columns such a record has too many values, which fails by itself.
   */
  def requireOneLineEnding(
      spark: SparkSession,
      path: String,
      options: Map[String, String],
      parameter: String
  ): Unit = {
    val configuration = new SerializableConfiguration(spark.sparkContext.hadoopConfiguration)
    val mixed         = overFiles(spark, DataFrames.lines(spark, path).inputFiles.toSeq)
      .filter { file =>
        val quotes = quotesOf(options)
        withText(new Path(new URI(file)), configuration.value)(follow(_, options, quotes))
        quotes.mixed
      }
      .aggregate(Found())(_ + _, _ ++ _)
    require(
      mixed.count == 0,
      s"$parameter mixes line endings: ${mixed.count} file(s) of one column, the first is " +
        s"${mixed.first}; write the file with one kind of line ending, and values that hold a line " +
        "break in quotes"
    )
  }

  private def follow(
      stream: InputStream,
      options: Map[String, String],
      quotes: CsvQuotes
  ): Unit = {
    val reader = new InputStreamReader(stream, Charset.forName(options("encoding")))
    val buffer = new Array[Char](BufferSize)
    var length = reader.read(buffer)
    // The CSV reader skips a byte order mark, so a quote right behind it opens a value.
    var index = if (length > 0 && buffer(0) == '\ufeff') 1 else 0
    while (length >= 0) {
      while (index < length) {
        quotes.accept(buffer(index))
        index += 1
      }
      length = reader.read(buffer)
      index = 0
    }
  }

  /** The three bytes some programs put in front of UTF-8 text. */
  private val Utf8Mark = Array(0xef, 0xbb, 0xbf).map(_.toByte)

  /**
   * Fails when a file begins with the UTF-8 byte order mark although another charset was named.
   * Hadoop's line reader drops the mark, so the line check never sees it, while the CSV reader
   * decodes its three bytes in the given charset and puts them into the first column's name.
   */
  private def requireNoUtf8Mark(
      spark: SparkSession,
      files: Seq[String],
      charset: Charset,
      parameter: String
  ): Unit = if (files.nonEmpty) {
    val configuration = new SerializableConfiguration(spark.sparkContext.hadoopConfiguration)
    val marked        = overFiles(spark, files)
      .filter(file => startsWithUtf8Mark(new Path(new URI(file)), configuration.value))
      .aggregate(Found())(_ + _, _ ++ _)
    require(
      marked.count == 0,
      s"$parameter is not valid ${charset.name()}: ${marked.count} file(s) start with the UTF-8 " +
        s"byte order mark, the first is ${marked.first}; set encoding to UTF-8"
    )
  }

  private def overFiles(spark: SparkSession, files: Seq[String]): RDD[String] = {
    val context = spark.sparkContext
    context.parallelize(files, math.min(files.length, context.defaultParallelism))
  }

  /** Reads the first three bytes of the text in `file`. */
  private[spark] def startsWithUtf8Mark(file: Path, configuration: Configuration): Boolean =
    withText(file, configuration)(_.readNBytes(Utf8Mark.length).sameElements(Utf8Mark))

  /** Opens the text in `file`, decompressed like the readers of Spark do. */
  private def withText[A](file: Path, configuration: Configuration)(read: InputStream => A): A = {
    val codec = new CompressionCodecFactory(configuration).getCodec(file)
    // Own the raw stream before constructing its wrapper: codec initialization can also fail.
    // Using preserves a read/initialization failure when cleanup throws another exception.
    Using.resource(file.getFileSystem(configuration).open(file)) { raw =>
      if (codec == null) read(raw)
      else Using.resource(codec.createInputStream(raw))(read)
    }
  }

  /** The smaller of two file names, where an empty name stands for none. */
  private def earlier(left: String, right: String): String =
    if (left.isEmpty) right
    else if (right.isEmpty || left <= right) left
    else right
}
