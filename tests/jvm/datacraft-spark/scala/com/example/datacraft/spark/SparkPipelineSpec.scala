package com.example.datacraft.spark

import com.example.datacraft.engine.{JobExecutionResult, JobStatus, ParameterKeys}
import com.example.datacraft.spark.FileFixtures.{deleteRecursively, filesUnder}
import org.apache.spark.sql.SparkSession

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.TimeZone
import java.util.zip.GZIPOutputStream

/**
 * End-to-end check that Spark really starts on the running JDK and that [[AbstractSparkDataJob]]
 * produces genuine results through the engine. The other Spark specs only assert pure
 * configuration, so this is the suite that actually exercises the Spark runtime.
 */
class SparkPipelineSpec extends SparkJobFixture {

  private val GlobRejection = "input must be a literal file or directory path"

  private val NoDataFiles =
    "requirement failed: input contains no data files (Spark skips names starting with _ or .)"

  private val EmptyInput = "requirement failed: input is empty: it holds no line of text"

  /** Two records whose second field holds a byte (0xE9, 0xEF) that is no UTF-8 sequence. */
  private val Latin1Csv =
    "id,name\n1,caf\u00e9\n2,na\u00efve\n".getBytes(StandardCharsets.ISO_8859_1)

  /** One record whose second field is two GBK characters; the bytes are not valid UTF-8 either. */
  private val GbkCsv = "id,name\n1,\u4e2d\u6587\n".getBytes("GBK")

  /** The three bytes some programs put in front of UTF-8 text. */
  private val Utf8Mark = Array(0xef, 0xbb, 0xbf).map(_.toByte)

  /** The start of the message for `lines` undecodable lines; the name of the first file follows. */
  private def notValid(charset: String, lines: Int): String =
    s"requirement failed: input is not valid $charset: $lines line(s) cannot be decoded, " +
      "the first in "

  private val EncodingHint = "; set encoding to the charset the data was written in"

  private def gzip(bytes: Array[Byte]): Array[Byte] = {
    val buffer = new ByteArrayOutputStream()
    val stream = new GZIPOutputStream(buffer)
    try stream.write(bytes)
    finally stream.close()
    buffer.toByteArray
  }

  test("CSV options preserve identifiers decimals and multiline records", PosixOnly) {
    requireNioSelectors()
    requireLocalHadoopWrites()
    val workDir = Files.createTempDirectory("datacraft-spark-precision")
    try {
      val input  = workDir.resolve("input.csv")
      val output = workDir.resolve("result.parquet")
      Files.writeString(
        input,
        "id;amount;note\n001;9007199254740993.1234;\"first\nsecond\"\n002;0.0001;ok\n"
      )
      val engine    = newEngine()
      val converted = execute(
        engine,
        "csv-to-parquet",
        Map(
          "input"     -> input.toString,
          "output"    -> output.toString,
          "delimiter" -> ";",
          "schema"    -> "id STRING, amount DECIMAL(22,4), note STRING"
        )
      )
      assert(converted.status() == JobStatus.SUCCEEDED, converted.message())
      assert(converted.metrics().get("rows") == "2")
      SparkSessions.withSession(
        SparkRuntimeConfig.local("inspect-precision").copy(master = "local[1]")
      ) { spark =>
        val rows = spark.read.parquet(output.toString).orderBy("id").collect()
        assert(rows(0).getString(0) == "001")
        assert(rows(0).getDecimal(1).toPlainString == "9007199254740993.1234")
        assert(rows(0).getString(2) == "first\nsecond")
      }
      val counted = execute(
        engine,
        "row-count",
        Map(
          "input"        -> input.toString,
          "inputFormat"  -> "csv",
          "delimiter"    -> ";",
          "expectedRows" -> "2"
        )
      )
      assert(counted.status() == JobStatus.SUCCEEDED, counted.message())
      val mismatch =
        execute(engine, "row-count", Map("input" -> output.toString, "expectedRows" -> "3"))
      assert(mismatch.status() == JobStatus.FAILED)
      assert(mismatch.message().contains("Expected 3 rows but found 2"))
    } finally deleteRecursively(workDir)
  }

  test("malformed CSV fails before overwriting previously valid output") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-invalid")
    try {
      val input  = workDir.resolve("bad.csv")
      val output = workDir.resolve("existing")
      Files.createDirectory(output)
      Files.writeString(output.resolve("sentinel"), "keep")
      Files.writeString(input, "id,amount\n1,not-a-number\n")
      val engine = newEngine()
      val result = execute(
        engine,
        "csv-to-parquet",
        Map(
          "input"  -> input.toString,
          "output" -> output.toString,
          "schema" -> "id INT, amount DECIMAL(10,2)"
        )
      )
      assert(result.status() == JobStatus.FAILED)
      assert(Files.readString(output.resolve("sentinel")) == "keep")
    } finally deleteRecursively(workDir)
  }

  test("a CSV without a single line of text fails instead of emptying the output") {
    requireNioSelectors()
    // An export that broke off at once leaves such a file, and the schema alone would accept it.
    // Blanks and NULs, what a full disk leaves, are no text either; only one of the two line
    // readers refuses them by itself.
    for {
      content   <- Seq("", "\n", "\r\n\r\n", "\ufeff", "  \n\t\n", "\u0000\u0000\n")
      header    <- Seq("true", "false")
      multiLine <- Seq("true", "false")
    } {
      val workDir = Files.createTempDirectory("datacraft-spark-empty")
      try
        assertRefused(
          workDir,
          Files.writeString(workDir.resolve("empty.csv"), content),
          EmptyInput,
          Map("header" -> header, "multiLine" -> multiLine)
        )
      finally deleteRecursively(workDir)
    }
  }

  test("mixed line endings fail instead of leaving a carriage return in the last column") {
    requireNioSelectors()
    // Text keeps the carriage return; a number read as a double would lose it and its integer type.
    for ((values, column) <- Seq(Seq("a", "b") -> "note", Seq("10", "20") -> "total")) {
      val workDir = Files.createTempDirectory("datacraft-spark-line-endings")
      try {
        val lines = values.zipWithIndex.map { case (value, index) => s"$index,$value\r\n" }
        val input =
          Files.writeString(workDir.resolve("mixed.csv"), s"id,$column\n${lines.mkString}")
        val output = Files.createDirectory(workDir.resolve("existing"))
        Files.writeString(output.resolve("sentinel"), "keep")
        val result = execute(
          newEngine(),
          "csv-to-parquet",
          Map("input" -> input.toString, "output" -> output.toString)
        )
        assert(result.status() == JobStatus.FAILED, result.metrics())
        assert(result.message().contains("mixes line endings"), result.message())
        assert(result.message().contains(s"($column)"), result.message())
        assert(Files.readString(output.resolve("sentinel")) == "keep")
      } finally deleteRecursively(workDir)
    }
  }

  test("a file of one column fails when a line ends in another way than the first") {
    requireNioSelectors()
    // Without a delimiter to stop at, the reader took the lines up to the next ending of the first
    // kind for one value: three rows here instead of five, and two instead of four.
    for {
      content <- Seq(
        "id\r\nA1\r\nA2\nA3\nA4\r\nA5\r\n",
        "id\nA1\rA2\rA3\nA4\n",
        "id\r\n\"A\n1\"\r\nA2\nA3\nA4\r\nA5\r\n"
      )
      schema <- Seq(Map.empty[String, String], Map("schema" -> "id STRING"))
    } {
      val workDir = Files.createTempDirectory("datacraft-spark-one-column")
      try {
        val input  = Files.writeString(workDir.resolve("input.csv"), content)
        val output = Files.createDirectory(workDir.resolve("existing"))
        Files.writeString(output.resolve("sentinel"), "keep")
        val engine    = newEngine()
        val converted = execute(
          engine,
          "csv-to-parquet",
          schema ++ Map("input" -> input.toString, "output" -> output.toString)
        )
        val counted = execute(
          engine,
          "row-count",
          schema ++ Map("input" -> input.toString, "inputFormat" -> "csv")
        )
        for (result <- Seq(converted, counted)) {
          assert(result.status() == JobStatus.FAILED, result.metrics())
          assert(
            result.message().startsWith("requirement failed: input mixes line endings: 1 file(s)"),
            result.message()
          )
          assert(result.message().contains("input.csv"), result.message())
        }
        assert(Files.readString(output.resolve("sentinel")) == "keep")
      } finally deleteRecursively(workDir)
    }
    // Inside quotes a line break belongs to the value, and a file may end without one.
    val sound = inferred("id\r\n\"A\n1\"\r\n\"A\r2\"\r\nA3")
    assert(sound.rows.length == 3, sound.rows)
    // Line by line every ending is one, so nothing is joined.
    val single = inferred("id\r\nA1\r\nA2\nA3\n", Map("multiLine" -> "false"))
    assert(single.rows == Seq(Seq("A1"), Seq("A2"), Seq("A3")))
  }

  test("a column declared NOT NULL fails when a row has no value for it") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-not-null")
    try {
      val input  = workDir.resolve("input.csv")
      val output = Files.createDirectory(workDir.resolve("existing"))
      Files.writeString(output.resolve("sentinel"), "keep")
      Files.writeString(input, "id,b\n,1\n2,\n")
      val engine                                            = newEngine()
      def count(schema: String, format: String, file: Path) = execute(
        engine,
        "row-count",
        Map("input" -> file.toString, "inputFormat" -> format, "schema" -> schema)
      )
      val converted = execute(
        engine,
        "csv-to-parquet",
        Map(
          "input"  -> input.toString,
          "output" -> output.toString,
          "schema" -> "id INT NOT NULL, b INT"
        )
      )
      val json = Files.writeString(workDir.resolve("input.json"), "{\"id\":1}\n{\"b\":2}\n")
      for (
        result <- Seq(
          converted,
          count("id INT NOT NULL, b INT", "csv", input),
          count("id INT NOT NULL, b INT", "json", json)
        )
      ) {
        assert(result.status() == JobStatus.FAILED, result.metrics())
        assert(
          result.message() ==
            "requirement failed: input has rows without a value in the NOT NULL column id"
        )
      }
      assert(Files.readString(output.resolve("sentinel")) == "keep")
      Files.writeString(input, "id,b\n1,1\n2,\n")
      assert(count("id INT NOT NULL, b INT", "csv", input).metrics().get("rows") == "2")
    } finally deleteRecursively(workDir)
  }

  test("a comma in a DECIMAL column fails unless it can only separate thousands") {
    requireNioSelectors()
    // Spark drops every comma, so these became 1999.00, 1234.00, 12.00 and 1.23.
    for (amount <- Seq("19,99", "1,234", "1,2", "1.234,56")) {
      val workDir = Files.createTempDirectory("datacraft-spark-decimal-comma")
      try
        assertRefused(
          workDir,
          Files.writeString(workDir.resolve("input.csv"), s"id;amount\n1;2.50\n2;$amount\n"),
          "requirement failed: input has a comma in the DECIMAL column amount that is not surely a " +
            "thousands separator; write the numbers with a point before the decimals",
          Map("delimiter" -> ";")
        )
      finally deleteRecursively(workDir)
    }
    val grouped = inferred(
      "amount;note\n1,234.50;a,b\n-1,234,567;\n3.5;c\n;d\n",
      Map("delimiter" -> ";", "schema" -> "amount DECIMAL(12,2), note STRING")
    )
    assert(grouped.rows.map(_.head) == Seq("1234.50", "-1234567.00", "3.50", "null"))
  }

  test("inference keeps numbers with a comma, part numbers and months as text") {
    requireNioSelectors()
    val view = inferred(
      "price;part;month;bin;weight;big;total;count\n" +
        "19,99;1234-5;2026-01;12D;1.5;12345678901234567890;19,99;1,234\n" +
        "5;1234-6;2026-02;13;-Inf;1;20,50;5,678\n",
      Map("delimiter" -> ";")
    )
    assert(
      view.types == Map(
        "price"  -> "string",
        "part"   -> "string",
        "month"  -> "string",
        "bin"    -> "string",
        "weight" -> "double",
        "big"    -> "decimal(20,0)",
        "total"  -> "string",
        "count"  -> "string"
      )
    )
    assert(
      view.rows.map(_.take(4)) == Seq(
        Seq("19,99", "1234-5", "2026-01", "12D"),
        Seq("5", "1234-6", "2026-02", "13")
      )
    )
  }

  test("a file that cannot be read says why without quoting its data") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-read-failure")
    try {
      def failure(content: String, parameters: (String, String)*): String = {
        val input  = Files.writeString(workDir.resolve("input.csv"), content)
        val result = execute(
          newEngine(),
          "row-count",
          Map("input" -> input.toString, "inputFormat" -> "csv") ++ parameters
        )
        assert(result.status() == JobStatus.FAILED, result.metrics())
        assert(result.message().contains("/input.csv"), result.message())
        result.message()
      }
      val malformed = failure("id,amount\n1,secret\n", "schema" -> "id INT, amount DECIMAL(10,2)")
      assert(malformed.contains("a record does not fit the columns or their types"), malformed)
      assert(!malformed.contains("secret"), malformed)
      val renamed = failure("id,total\n1,2\n", "schema" -> "id INT, amount INT")
      assert(renamed.contains("Expected: amount but found: total"), renamed)
      assert(!renamed.contains("\n"), renamed)
      val narrow = failure("id,total,note\n1,2,secret\n", "schema" -> "id INT, total INT")
      assert(narrow.contains("Header length: 3, schema size: 2"), narrow)
      // Spark's own message about it holds the record and a stack trace.
      for (infer <- Seq("true", "false"); multiLine <- Seq("true", "false")) {
        val unescaped = failure(
          "id,note\n1,\"se\"cret\"\n",
          "inferSchema" -> infer,
          "multiLine"   -> multiLine
        )
        assert(unescaped.contains("input has text behind a closing quote"), unescaped)
        assert(!unescaped.contains("cret") && !unescaped.contains("\n"), unescaped)
      }
      // Spark names a column without a name after its place, and then misses it in the file.
      val unnamed = failure("id,,note\n1,2,secret\n")
      assert(unnamed.contains("Expected: _c1 but found: a column without a name"), unnamed)
      assert(!unnamed.contains("secret"), unnamed)
    } finally deleteRecursively(workDir)
  }

  test("inference keeps a time of day as text and still recognises timestamps") {
    requireNioSelectors()
    val view = inferred(
      "day,at,iso,zoned,opens,bay\n" +
        "2026-01-05,2026-01-05 10:20:30,2026-01-05T10:20,2026-01-05T10:20:30.5+08:00,08:30,T1\n" +
        "2026-01-06,2026-01-06 10:20:30.123456,2026-01-06T10:20:30,2026-01-06T10:20:30Z,09:45:10,T2\n"
    )
    assert(
      view.types == Map(
        "day"   -> "date",
        "at"    -> "timestamp",
        "iso"   -> "timestamp",
        "zoned" -> "timestamp",
        // A clock time belongs to no day; Spark by itself would add the day of the run.
        "opens" -> "string",
        // Spark reads "T1" as one o'clock, too.
        "bay" -> "string"
      )
    )
    assert(view.rows.map(_.drop(4)) == Seq(Seq("08:30", "T1"), Seq("09:45:10", "T2")))
  }

  test("inference keeps long whole numbers and nanoseconds that its types cannot hold") {
    requireNioSelectors()
    // Beside a fraction Spark takes the whole column for doubles, which hold 15 to 17 digits:
    // 9007199254740993 became 9007199254740992. A timestamp holds microseconds.
    val view = inferred(
      "id,ratio,at,late\n" +
        "9007199254740993,1234567890.123,2026-01-05 10:20:30.123456789,2026-01-05T10:20:30.5000000Z\n" +
        "1.5,2,2026-01-06 10:20:30,2026-01-06T10:20:30.123456000Z\n"
    )
    assert(
      view.types == Map(
        "id"    -> "string",
        "ratio" -> "double",
        "at"    -> "string",
        // Zeros after the sixth digit say nothing that would be lost.
        "late" -> "timestamp"
      )
    )
    assert(view.rows.map(_.head) == Seq("9007199254740993", "1.5"))
    assert(view.rows.head(2) == "2026-01-05 10:20:30.123456789")
  }

  test("inference keeps numbers that a double would change as text") {
    requireNioSelectors()
    // They became Infinity, 0.0, 1234567890123456.8 and 9007199254740992.
    val changed = inferred(
      "code,tiny,long,whole\n" +
        "12e4567,1E-400,1234567890123456.78,9007199254740993.0\n" +
        "7e1234,1.5,1.5,1.5\n"
    )
    assert(changed.types.values.toSet == Set("string"), changed.types)
    assert(
      changed.rows.head == Seq("12e4567", "1E-400", "1234567890123456.78", "9007199254740993.0")
    )
    // What programs write with all the digits of a double is that double.
    val kept = inferred(
      "full,short,power,none\n" +
        "0.10000000000000001,0.30000000000000004,5.684341886080802E-14,NaN\n" +
        "1e23,-0.0,1.7976931348623157E308,-Infinity\n,2.50,4.9E-324,0E-9\n"
    )
    assert(kept.types.values.toSet == Set("double"), kept.types)
    assert(kept.rows.head == Seq("0.1", "0.30000000000000004", "5.684341886080802E-14", "NaN"))
  }

  test("a DATE column fails when a value is not exactly a date") {
    requireNioSelectors()
    // Spark drops whatever follows the day, takes a month or a year for its first day, and the
    // number by which a spreadsheet means 2024-01-05 for a year.
    val others =
      Seq("2026-01-06 23:59", "2026-01-06T08:00:00Z", "2026-01-06 n/a", "2026-01", "2026", "45296")
    for (day <- others) {
      val workDir = Files.createTempDirectory("datacraft-spark-date-rest")
      try {
        val input =
          Files.writeString(workDir.resolve("input.csv"), s"id,day\n1,2026-01-05\n2,$day\n")
        val result = execute(
          newEngine(),
          "row-count",
          Map("input" -> input.toString, "inputFormat" -> "csv", "schema" -> "id INT, day DATE")
        )
        assert(result.status() == JobStatus.FAILED, result.metrics())
        assert(
          result.message() == "requirement failed: input has a value that is not a date alone in " +
            "the DATE column day; write dates as 2026-01-05, or declare the column as STRING, or as " +
            "TIMESTAMP when it holds times of day"
        )
      } finally deleteRecursively(workDir)
    }
    val dates = inferred(
      "day\n2026-01-05\n2026-1-6 \n2026-01-07 00:00:00\n2026-01-08T00:00:00.000+08:00\n",
      Map("schema" -> "day DATE")
    )
    assert(dates.rows.map(_.head) == Seq("2026-01-05", "2026-01-06", "2026-01-07", "2026-01-08"))
    // Inference does not cut them either.
    val mixed = inferred("day,note\n2026-01-05,2026-01-05\n2026-01-06 23:59,2026-01-06 n/a\n")
    assert(mixed.types == Map("day" -> "timestamp", "note" -> "string"))
  }

  test("a TIMESTAMP column fails when a value has no full date") {
    requireNioSelectors()
    // Spark adds the day of the run to a time, so the same file gave another value every day.
    for (time <- Seq("08:30", "T08:30", "2026-01", "45296"); kind <- Seq("", "_NTZ")) {
      val workDir = Files.createTempDirectory("datacraft-spark-timestamp-part")
      try {
        val input =
          Files.writeString(workDir.resolve("input.csv"), s"id,at\n1,2026-01-05 10:20\n2,$time\n")
        val result = execute(
          newEngine(),
          "row-count",
          Map(
            "input"       -> input.toString,
            "inputFormat" -> "csv",
            "schema"      -> s"id INT, at TIMESTAMP$kind"
          )
        )
        assert(result.status() == JobStatus.FAILED, result.metrics())
        assert(
          result.message() == "requirement failed: input has a value without a full date in the " +
            "TIMESTAMP column at; write times as 2026-01-05 08:30:00, or declare the column as STRING"
        )
      } finally deleteRecursively(workDir)
    }
    val times = inferred(
      "at\n2026-01-05\n2026-1-6 8:05\n2026-01-07T10:20:30.5+08:00\n",
      Map("schema" -> "at TIMESTAMP"),
      instants = true
    )
    assert(
      times.rows.map(_.head) ==
        Seq("2026-01-05T00:00:00Z", "2026-01-06T08:05:00Z", "2026-01-07T02:20:30.500Z")
    )
  }

  test("a timestamp without a zone is the same instant on every host") {
    requireNioSelectors()
    val zone = TimeZone.getDefault
    try
      for (host <- Seq("Asia/Shanghai", "America/New_York")) {
        TimeZone.setDefault(TimeZone.getTimeZone(host))
        val view = inferred(
          "at,zoned\n2026-01-05 10:20:30,2026-01-05T10:20:30+08:00\n",
          instants = true
        )
        assert(view.rows == Seq(Seq("2026-01-05T10:20:30Z", "2026-01-05T02:20:30Z")), host)
      }
    finally TimeZone.setDefault(zone)
  }

  test("inference gives a column of dates and timestamps one type in every order of its rows") {
    requireNioSelectors()
    val day     = "1,2026-01-05\n"
    val instant = "2,2026-01-06 10:20:30\n"
    for (rows <- Seq(day + instant, instant + day))
      assert(inferred("id,at\n" + rows).types == Map("id" -> "integer", "at" -> "timestamp"), rows)
    // A time of day in the same file changes its own column only.
    val withTime = inferred("at,opens\n2026-01-05,08:30\n2026-01-06 10:20:30,\n")
    assert(withTime.types == Map("at" -> "timestamp", "opens" -> "string"))
    assert(withTime.rows.map(_.last) == Seq("08:30", "null"))
  }

  // Listing a directory needs Hadoop's native I/O on Windows, like the writing tests.
  test("the last column of partitioned input is the last one in its files", PosixOnly) {
    requireNioSelectors()
    for (values <- Seq(Seq("a", "b"), Seq("10", "20"))) {
      val workDir = Files.createTempDirectory("datacraft-spark-partitions")
      try {
        val input     = workDir.resolve("in")
        val partition = Files.createDirectories(input.resolve("Region=eu"))
        val lines     = values.map(value => s"1,$value\r\n").mkString
        Files.writeString(partition.resolve("mixed.csv"), s"id,note\n$lines")
        val output = Files.createDirectory(workDir.resolve("existing"))
        Files.writeString(output.resolve("sentinel"), "keep")
        val result = execute(
          newEngine(),
          "csv-to-parquet",
          Map("input" -> input.toString, "output" -> output.toString)
        )
        assert(result.status() == JobStatus.FAILED, result.metrics())
        assert(result.message().contains("mixes line endings"), result.message())
        assert(result.message().contains("(note)"), result.message())
        assert(Files.readString(output.resolve("sentinel")) == "keep")
      } finally deleteRecursively(workDir)
    }
  }

  test("inference keeps the partition columns of the input", PosixOnly) {
    requireNioSelectors()
    requireLocalHadoopWrites()
    val workDir = Files.createTempDirectory("datacraft-spark-partition-inference")
    try {
      val input     = workDir.resolve("in")
      val partition = Files.createDirectories(input.resolve("day=2026-01-05"))
      Files.writeString(partition.resolve("a.csv"), "id,opens\n1,08:30\n")
      val output = workDir.resolve("out")
      val result = execute(
        newEngine(),
        "csv-to-parquet",
        Map("input" -> input.toString, "output" -> output.toString)
      )
      assert(result.status() == JobStatus.SUCCEEDED, result.message())
      SparkSessions.withSession(
        SparkRuntimeConfig.local("inspect-partitions").copy(master = "local[1]")
      ) { spark =>
        assert(
          spark.read
            .parquet(output.toString)
            .schema
            .fields
            .map(field => field.name -> field.dataType.typeName)
            .toSeq == Seq("id" -> "integer", "opens" -> "string", "day" -> "date")
        )
      }
    } finally deleteRecursively(workDir)
  }

  /** Name, type and value of every column `csv-to-parquet` writes for one file in `partition`. */
  private def convertedPartition(
      partition: String,
      content: String,
      parameters: Map[String, String]
  ): Seq[(String, String, String)] = {
    val workDir = Files.createTempDirectory("datacraft-spark-partition-types")
    try {
      val input = workDir.resolve("in")
      Files.writeString(
        Files.createDirectories(input.resolve(partition)).resolve("a.csv"),
        content
      )
      val output = workDir.resolve("out")
      val result = execute(
        newEngine(),
        "csv-to-parquet",
        parameters ++ Map("input" -> input.toString, "output" -> output.toString)
      )
      assert(result.status() == JobStatus.SUCCEEDED, result.message())
      SparkSessions.withSession(
        SparkRuntimeConfig.local("inspect-partition-types").copy(master = "local[1]")
      ) { spark =>
        val frame = spark.read.parquet(output.toString)
        val row   = frame.head()
        frame.schema.fields.toSeq.zipWithIndex.map { case (field, index) =>
          (field.name, field.dataType.typeName, String.valueOf(row.get(index)))
        }
      }
    } finally deleteRecursively(workDir)
  }

  test("a partition value is text unless types are inferred or declared for it", PosixOnly) {
    requireNioSelectors()
    requireLocalHadoopWrites()
    for (parameters <- Seq(Map("inferSchema" -> "false"), Map("schema" -> "id STRING")))
      assert(
        convertedPartition("store=001", "id\n7\n", parameters) ==
          Seq(("id", "string", "7"), ("store", "string", "001")),
        parameters
      )
    assert(
      convertedPartition("store=001", "id\n7\n", Map("schema" -> "id STRING, store INT")) ==
        Seq(("id", "string", "7"), ("store", "integer", "1"))
    )
    assert(
      convertedPartition("store=001", "id\n7\n", Map.empty) ==
        Seq(("id", "integer", "7"), ("store", "integer", "1"))
    )
    // Spark makes a time of day in a directory name a moment of the current day as well.
    assert(
      convertedPartition("opens=08%3A30", "id\n7\n", Map.empty) ==
        Seq(("id", "integer", "7"), ("opens", "string", "08:30"))
    )
  }

  test("a partition column that the files hold too leaves the other types as they are", PosixOnly) {
    requireNioSelectors()
    requireLocalHadoopWrites()
    // Spark takes the value of the directory and keeps the column where the file has it.
    assert(
      convertedPartition("day=2026-01-05", "id,day,opens\n7,2026-01-05,08:30\n", Map.empty) ==
        Seq(
          ("id", "integer", "7"),
          ("day", "date", "2026-01-05"),
          ("opens", "string", "08:30")
        )
    )
    // It leaves such a column out of a declared schema, and the header then has one name more.
    val workDir = Files.createTempDirectory("datacraft-spark-partition-declared")
    try {
      val partition = Files.createDirectories(workDir.resolve("in/day=2026-01-05"))
      Files.writeString(partition.resolve("a.csv"), "id,day\n7,2026-01-05\n")
      val result = execute(
        newEngine(),
        "row-count",
        Map(
          "input"       -> workDir.resolve("in").toString,
          "inputFormat" -> "csv",
          "schema"      -> "id INT, day DATE"
        )
      )
      assert(result.status() == JobStatus.FAILED, result.metrics())
      assert(result.message().contains("the header does not match the columns"), result.message())
    } finally deleteRecursively(workDir)
  }

  test("a file Spark treats as hidden fails instead of replacing the output with zero rows") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-hidden")
    try
      // Spark's file listing skips names starting with '_' or '.', even when the input names one.
      assertRefused(
        workDir,
        Files.writeString(workDir.resolve("_export.csv"), "id,amount\n1,2.50\n"),
        NoDataFiles
      )
    finally deleteRecursively(workDir)
  }

  // Listing a directory needs Hadoop's native I/O on Windows, like the writing tests.
  test("a directory without data files fails instead of replacing the output", PosixOnly) {
    requireNioSelectors()
    for (hiddenOnly <- Seq(false, true)) {
      val workDir = Files.createTempDirectory("datacraft-spark-no-data")
      try {
        val input = Files.createDirectory(workDir.resolve("input"))
        if (hiddenOnly) {
          Files.writeString(input.resolve("_SUCCESS"), "")
          Files.writeString(input.resolve(".part-0.csv.crc"), "id,amount\n1,2.50\n")
        }
        assertRefused(workDir, input, NoDataFiles)
      } finally deleteRecursively(workDir)
    }
  }

  test("files in plain subdirectories fail instead of being left out", PosixOnly) {
    requireNioSelectors()
    val record = "id,amount\n1,2.50\n"
    for (beside <- Seq(Seq("top.csv"), Seq.empty)) {
      val workDir = Files.createTempDirectory("datacraft-spark-nested")
      try {
        val input = Files.createDirectory(workDir.resolve("input"))
        for (name <- beside ++ Seq("b/second.csv", "a/first.csv", "a/_hidden.csv")) {
          Files.createDirectories(input.resolve(name).getParent)
          Files.writeString(input.resolve(name), record)
        }
        assertRefused(
          workDir,
          input,
          "requirement failed: input holds 2 data file(s) in subdirectories that Spark does not " +
            s"read, the first is ${input.resolve("a/first.csv").toUri}; name the directory that " +
            "holds the files"
        )
      } finally deleteRecursively(workDir)
    }
  }

  test("files beside partition directories fail instead of being left out", PosixOnly) {
    requireNioSelectors()
    // The source that lists the files calls its own column "value".
    for ((root, key) <- Seq("input" -> "day", "year=2026/plain" -> "day", "input" -> "value")) {
      val workDir = Files.createTempDirectory("datacraft-spark-beside")
      try {
        val input = Files.createDirectories(workDir.resolve(root))
        for (name <- Seq(s"$key=1/part.csv", s"$key=2/deeper/part.csv", "top.csv")) {
          Files.createDirectories(input.resolve(name).getParent)
          Files.writeString(input.resolve(name), "id,amount\n1,2.50\n")
        }
        assertRefused(
          workDir,
          input,
          "requirement failed: input holds 1 data file(s) beside its partition directories that " +
            s"Spark does not read, the first is ${input.resolve("top.csv").toUri}; name the " +
            "directory that holds the files"
        )
      } finally deleteRecursively(workDir)
    }
  }

  test("row-count refuses a directory whose Parquet files it would leave out", PosixOnly) {
    requireNioSelectors()
    requireLocalHadoopWrites()
    val workDir = Files.createTempDirectory("datacraft-spark-nested-parquet")
    try {
      val input  = Files.writeString(workDir.resolve("input.csv"), "id\n1\n2\n")
      val engine = newEngine()
      for (output <- Seq("all", "all/more")) {
        val written = execute(
          engine,
          "csv-to-parquet",
          Map("input" -> input.toString, "output" -> workDir.resolve(output).toString)
        )
        assert(written.status() == JobStatus.SUCCEEDED, written.message())
      }
      val counted = execute(engine, "row-count", Map("input" -> workDir.resolve("all").toString))
      assert(counted.status() == JobStatus.FAILED, counted.metrics())
      assert(counted.message().contains("input holds 1 data file(s) in subdirectories"))
    } finally deleteRecursively(workDir)
  }

  test("error and errorifexists refuse an existing output before reading the input") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-exists")
    try {
      val output = workDir.resolve("existing")
      Files.createDirectory(output)
      Files.writeString(output.resolve("sentinel"), "keep")
      val engine = newEngine()
      for (mode <- Seq("error", " ErrorIfExists ")) {
        val result = execute(
          engine,
          "csv-to-parquet",
          // The input does not exist: the refusal must come first.
          Map(
            "input"  -> workDir.resolve("missing.csv").toString,
            "output" -> output.toString,
            "mode"   -> mode
          )
        )
        assert(result.status() == JobStatus.FAILED, mode)
        assert(result.message() == s"requirement failed: Output already exists: $output", mode)
        assert(Files.readString(output.resolve("sentinel")) == "keep")
      }
    } finally deleteRecursively(workDir)
  }

  test("conversion rejects overlapping paths without destroying the source") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-overlap")
    try {
      val input = workDir.resolve("input.csv")
      Files.writeString(input, "id\n1\n")
      val engine = newEngine()
      for (output <- Seq(input.toString, workDir.toString)) {
        val result =
          execute(engine, "csv-to-parquet", Map("input" -> input.toString, "output" -> output))
        assert(result.status() == JobStatus.FAILED)
        assert(
          result.message().contains("Input and output paths must not overlap"),
          result.message()
        )
        assert(Files.readString(input) == "id\n1\n")
      }
    } finally deleteRecursively(workDir)
  }

  test("conversion rejects output nested inside an input directory") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-descendant")
    try {
      val inputDir = Files.createDirectory(workDir.resolve("indir"))
      Files.writeString(inputDir.resolve("part.csv"), "id\n1\n")
      val engine = newEngine()
      val result = execute(
        engine,
        "csv-to-parquet",
        Map("input" -> inputDir.toString, "output" -> inputDir.resolve("sub").toString)
      )
      assert(result.status() == JobStatus.FAILED)
      assert(result.message().contains("Input and output paths must not overlap"), result.message())
      assert(Files.readString(inputDir.resolve("part.csv")) == "id\n1\n")
      assert(!Files.exists(inputDir.resolve("sub")))
    } finally deleteRecursively(workDir)
  }

  test("conversion rejects a symbolic link alias of the input directory", PosixOnly) {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-alias")
    try {
      val input = workDir.resolve("input.csv")
      Files.writeString(input, "id\n1\n")
      val alias = workDir.resolve("alias")
      FileFixtures.createSymbolicLinkOrCancelOnWindows(alias, workDir)
      val engine = newEngine()
      val result =
        execute(
          engine,
          "csv-to-parquet",
          Map("input" -> input.toString, "output" -> alias.toString)
        )
      assert(result.status() == JobStatus.FAILED)
      assert(result.message().contains("Input and output paths must not overlap"), result.message())
      assert(Files.readString(input) == "id\n1\n")
    } finally deleteRecursively(workDir)
  }

  test("conversion rejects glob inputs that could match its own output") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-pattern-output")
    try {
      Files.writeString(workDir.resolve("input.csv"), "id\n1\n")
      val output = Files.createDirectory(workDir.resolve("out.parquet"))
      Files.writeString(output.resolve("sentinel"), "keep")
      val engine = newEngine()
      val result = execute(
        engine,
        "csv-to-parquet",
        Map("input" -> s"$workDir/*", "output" -> output.toString)
      )
      assert(result.status() == JobStatus.FAILED)
      assert(result.message().contains(GlobRejection), result.message())
      assert(Files.readString(output.resolve("sentinel")) == "keep")
    } finally deleteRecursively(workDir)
  }

  test("a glob input selecting files inside the output directory cannot delete the source") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-pattern-source")
    try {
      val batch = Files.createDirectory(workDir.resolve("batch1"))
      Files.writeString(batch.resolve("raw.csv"), "id\n1\n")
      val engine = newEngine()
      val result = execute(
        engine,
        "csv-to-parquet",
        Map("input" -> s"$workDir/*/raw.csv", "output" -> batch.toString)
      )
      assert(result.status() == JobStatus.FAILED)
      assert(result.message().contains(GlobRejection), result.message())
      assert(Files.readString(batch.resolve("raw.csv")) == "id\n1\n")
    } finally deleteRecursively(workDir)
  }

  test("row-count validates complete CSV records instead of pruned columns") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-count-csv")
    try {
      val engine = newEngine()
      for (
        (content, schema) <- Seq(
          "id,amount\n1,x\n" -> "id INT, amount DECIMAL(10,2)",
          "id\n1\nabc\n"     -> "id INT"
        )
      ) {
        val input  = Files.writeString(Files.createTempFile(workDir, "bad", ".csv"), content)
        val result = execute(
          engine,
          "row-count",
          Map("input" -> input.toString, "inputFormat" -> "csv", "schema" -> schema)
        )
        assert(result.status() == JobStatus.FAILED, s"$content counted as ${result.metrics()}")
        // The message names the file and the malformed record as the cause, without its text.
        assert(result.message().startsWith("Cannot read file:"), result.message())
        assert(result.message().endsWith("a record does not fit the columns or their types"))
      }
      // The same reader accepts a well-formed file, so the failures above are about the records.
      val valid   = Files.writeString(workDir.resolve("valid.csv"), "id,amount\n1,2.50\n2,3\n")
      val counted = execute(
        engine,
        "row-count",
        Map(
          "input"        -> valid.toString,
          "inputFormat"  -> " CSV ",
          "schema"       -> "id INT, amount DECIMAL(10,2)",
          "expectedRows" -> "2"
        )
      )
      assert(counted.status() == JobStatus.SUCCEEDED, counted.message())
      assert(counted.metrics().get("rows") == "2")
      // The metric reports the format as given, trimmed but not lower-cased.
      assert(counted.metrics().get("inputFormat") == "CSV")
    } finally deleteRecursively(workDir)
  }

  test("row-count fails on CSV bytes that are not valid in the encoding and names the file") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-encoding")
    try {
      val engine                                                           = newEngine()
      def count(input: Path, extra: (String, String)*): JobExecutionResult =
        execute(
          engine,
          "row-count",
          Map("input" -> input.toString, "inputFormat" -> "csv") ++ extra
        )

      val latin1 = Files.write(workDir.resolve("latin1.csv"), Latin1Csv)
      for (asUtf8 <- Seq(count(latin1), count(latin1, "encoding" -> "UTF-8"))) {
        assert(asUtf8.status() == JobStatus.FAILED, asUtf8.metrics())
        assert(asUtf8.message().startsWith(notValid("UTF-8", 2)), asUtf8.message())
        assert(asUtf8.message().endsWith("/latin1.csv" + EncodingHint), asUtf8.message())
      }
      val asLatin1 = count(latin1, "encoding" -> " iso-8859-1 ", "expectedRows" -> "2")
      assert(asLatin1.status() == JobStatus.SUCCEEDED, asLatin1.message())

      val gbk = Files.write(workDir.resolve("gbk.csv"), GbkCsv)
      assert(count(gbk).message().startsWith(notValid("UTF-8", 1)), count(gbk).message())
      // Both line readers decode: the multi-line parser and the per-line one.
      for (multiLine <- Seq("true", "false")) {
        val asGbk = count(gbk, "encoding" -> "GBK", "multiLine" -> multiLine, "expectedRows" -> "1")
        assert(asGbk.status() == JobStatus.SUCCEEDED, asGbk.message())
      }
      // The first record is not GBK either: its line ends in half a character (0xE9).
      assert(count(latin1, "encoding" -> "GBK").message().startsWith(notValid("GBK", 1)))

      // A compressed file is checked on its text, as the CSV reader reads it.
      val packed     = Files.write(workDir.resolve("packed.csv.gz"), gzip(Latin1Csv))
      val packedUtf8 = Files.write(
        workDir.resolve("utf8.csv.gz"),
        gzip("id,name\n1,caf\u00e9\n".getBytes(StandardCharsets.UTF_8))
      )
      assert(count(packed).message().startsWith(notValid("UTF-8", 2)), count(packed).message())
      assert(count(packed).message().endsWith("/packed.csv.gz" + EncodingHint))
      val counted = count(packedUtf8, "expectedRows" -> "1")
      assert(counted.status() == JobStatus.SUCCEEDED, counted.message())
    } finally deleteRecursively(workDir)
  }

  test(
    "a partition directory is checked on the bytes of its files whatever it is called",
    PosixOnly
  ) {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-encoding-partition")
    try {
      val engine                                                           = newEngine()
      def count(input: Path, extra: (String, String)*): JobExecutionResult =
        execute(
          engine,
          "row-count",
          Map("input" -> input.toString, "inputFormat" -> "csv") ++ extra
        )

      // Spark's text source calls its line column "value"; a partition of that name replaced it,
      // so the partition's value was checked and the file was not. Nor may a partition take the
      // place of the name the check gives the column instead.
      for (name <- Seq("value", "line0", "VALUE")) {
        val damaged = Files.createDirectories(workDir.resolve(s"damaged-$name/$name=abc"))
        Files.write(damaged.resolve("latin1.csv"), Latin1Csv)
        val refused = count(damaged.getParent)
        assert(refused.status() == JobStatus.FAILED, s"$name: ${refused.metrics()}")
        assert(refused.message().startsWith(notValid("UTF-8", 2)), refused.message())
        assert(
          refused.message().endsWith(s"/$name=abc/latin1.csv" + EncodingHint),
          refused.message()
        )
      }
      // A numeric partition of that name made the check itself fail on a file that is valid.
      val numbered = Files.createDirectories(workDir.resolve("numbered/value=200"))
      Files.writeString(numbered.resolve("ok.csv"), "id,name\n1,café\n")
      val counted = count(numbered.getParent, "expectedRows" -> "1")
      assert(counted.status() == JobStatus.SUCCEEDED, counted.message())
    } finally deleteRecursively(workDir)
  }

  test("a UTF-8 byte order mark fails every other encoding and names the file") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-encoding-mark")
    try {
      val engine                                                           = newEngine()
      def count(input: Path, extra: (String, String)*): JobExecutionResult =
        execute(
          engine,
          "row-count",
          Map("input" -> input.toString, "inputFormat" -> "csv") ++ extra
        )
      // What a spreadsheet's "CSV UTF-8" export writes: the mark, then here plain ASCII.
      val text   = Utf8Mark ++ "id,name\n1,ok\n".getBytes(StandardCharsets.US_ASCII)
      val marked = Files.write(workDir.resolve("marked.csv"), text)
      val packed = Files.write(workDir.resolve("marked.csv.gz"), gzip(text))

      // Hadoop's line reader drops the mark, so the line check never saw it, while the CSV reader
      // decoded its three bytes in the given charset and put them into the first column's name.
      for (
        encoding <- Seq("US-ASCII", "ISO-8859-1", "GBK", "Shift_JIS"); file <- Seq(marked, packed)
      ) {
        val refused = count(file, "encoding" -> encoding)
        assert(refused.status() == JobStatus.FAILED, s"$encoding: ${refused.metrics()}")
        assert(
          refused
            .message()
            .startsWith(
              s"requirement failed: input is not valid $encoding: 1 file(s) start with the UTF-8 " +
                "byte order mark, the first is "
            ),
          refused.message()
        )
        assert(
          refused.message().endsWith(s"/${file.getFileName}; set encoding to UTF-8"),
          refused.message()
        )
      }
      // Read as UTF-8 the mark is no part of the data.
      for (file <- Seq(marked, packed)) {
        val counted = count(file, "expectedRows" -> "1")
        assert(counted.status() == JobStatus.SUCCEEDED, counted.message())
      }
      SparkSessions.withSession(
        SparkRuntimeConfig.local("inspect-mark").copy(master = "local[1]")
      ) { spark =>
        val options = CsvReadOptions(Map.empty, inferSchema = false)
        assert(
          DataFrames.read(spark, "csv", marked.toString, options).columns.toSeq == Seq("id", "name")
        )
      }
    } finally deleteRecursively(workDir)
  }

  private def checkText(session: SparkSession, file: Path, encoding: String): Unit = {
    val options = CsvReadOptions(Map("encoding" -> encoding), inferSchema = false)
    CsvText.check(session, file.toString, options, "input")
    ()
  }

  test("a line longer than the decoding buffer is checked to its last byte") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-encoding-long")
    try {
      val session = SparkSessions.create(
        SparkRuntimeConfig.local("long-lines").copy(master = "local[1]")
      )
      try {
        // 60,000 two-byte characters: many times the buffer the check decodes into.
        val field                                         = "中文" * 30000
        def check(name: String, bytes: Array[Byte]): Unit =
          checkText(session, Files.write(workDir.resolve(name), bytes), "GBK")
        val valid = s"id,name\n1,$field\n".getBytes("GBK")
        check("valid.csv", valid)

        // Half a character in the middle of the long line (a space where the second byte of a
        // character belongs) and at its end (the last character loses its second byte).
        val start  = "id,name\n1,".length
        val middle = valid.clone()
        middle(start + 2 * 15000 + 1) = ' '.toByte
        val end = valid.dropRight(2) :+ '\n'.toByte
        for ((name, bytes) <- Seq("middle.csv" -> middle, "end.csv" -> end)) {
          val refused = intercept[IllegalArgumentException](check(name, bytes))
          assert(refused.getMessage.startsWith(notValid("GBK", 1)), refused.getMessage)
        }
      } finally session.stop()
    } finally deleteRecursively(workDir)
  }

  test(
    "csv-to-parquet converts a GBK file given its encoding and otherwise keeps the output",
    PosixOnly
  ) {
    requireNioSelectors()
    requireLocalHadoopWrites()
    val workDir = Files.createTempDirectory("datacraft-spark-encoding-convert")
    try {
      val engine    = newEngine()
      val input     = Files.write(workDir.resolve("gbk.csv"), GbkCsv)
      val output    = workDir.resolve("names.parquet")
      val converted = execute(
        engine,
        "csv-to-parquet",
        Map("input" -> input.toString, "output" -> output.toString, "encoding" -> "GBK")
      )
      assert(converted.status() == JobStatus.SUCCEEDED, converted.message())
      assert(converted.metrics().get("rows") == "1")

      // Read as UTF-8, the same file must not replace the good output with damaged text.
      val refused = execute(
        engine,
        "csv-to-parquet",
        Map("input" -> input.toString, "output" -> output.toString)
      )
      assert(refused.status() == JobStatus.FAILED, refused.metrics())
      assert(refused.message().startsWith(notValid("UTF-8", 1)), refused.message())
      assert(refused.message().endsWith("/gbk.csv" + EncodingHint), refused.message())
      SparkSessions.withSession(
        SparkRuntimeConfig.local("inspect-encoding").copy(master = "local[1]")
      ) { spark =>
        val names = spark.read.parquet(output.toString).collect().map(_.getString(1)).toSeq
        assert(names == Seq("\u4e2d\u6587"))
      }

      // In a directory every file is checked; the message counts all lines and names one file.
      val batch = Files.createDirectory(workDir.resolve("batch"))
      Files.writeString(batch.resolve("a-valid.csv"), "id,name\n1,ok\n")
      Files.write(batch.resolve("b-latin1.csv"), Latin1Csv)
      Files.write(batch.resolve("c-latin1.csv"), Latin1Csv)
      val directory = execute(
        engine,
        "csv-to-parquet",
        Map("input" -> batch.toString, "output" -> workDir.resolve("batch.parquet").toString)
      )
      assert(directory.status() == JobStatus.FAILED, directory.metrics())
      assert(directory.message().startsWith(notValid("UTF-8", 4)), directory.message())
      assert(directory.message().endsWith("/b-latin1.csv" + EncodingHint), directory.message())
      assert(!Files.exists(workDir.resolve("batch.parquet")))
    } finally deleteRecursively(workDir)
  }

  test("the CSV reader decodes with the given encoding and stores a quoted CRLF as LF") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-decoding")
    try {
      val latin1  = Files.write(workDir.resolve("latin1.csv"), Latin1Csv)
      val gbk     = Files.write(workDir.resolve("gbk.csv"), GbkCsv)
      val crlf    = Files.writeString(workDir.resolve("crlf.csv"), "id,note\r\n1,\"a\r\nb\"\r\n")
      val session = SparkSessions.create(
        SparkRuntimeConfig.local("csv-decoding").copy(master = "local[1]")
      )
      try {
        def secondColumn(path: Path, parameters: (String, String)*): String = {
          val options = CsvReadOptions(parameters.toMap, inferSchema = false)
          DataFrames.read(session, "csv", path.toString, options).collect().head.getString(1)
        }
        assert(secondColumn(latin1, "encoding" -> "ISO-8859-1") == "caf\u00e9")
        for (multiLine <- Seq("true", "false"))
          assert(
            secondColumn(gbk, "encoding" -> "GBK", "multiLine" -> multiLine) == "\u4e2d\u6587",
            multiLine
          )
        // Spark's own reader never fails on such a byte, which is why the jobs check first.
        assert(secondColumn(latin1) == "caf\uFFFD")
        val undecodable = intercept[IllegalArgumentException](
          checkText(session, latin1, "UTF-8")
        )
        assert(undecodable.getMessage.startsWith(notValid("UTF-8", 2)), undecodable.getMessage)
        checkText(session, latin1, "ISO-8859-1")
        // A known limit of the conversion: with multiLine=true a quoted CRLF is stored as LF.
        assert(secondColumn(crlf) == "a\nb")
      } finally session.stop()
    } finally deleteRecursively(workDir)
  }

  test("row-count validates complete JSON records") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-count-json")
    try {
      val engine    = newEngine()
      val truncated = Files.writeString(
        workDir.resolve("truncated.json"),
        "{\"id\":1,\"name\":\"a\"}\n{\"id\":2,\"name\":\"b\"}\n{\"id\":3,\"na\n"
      )
      val truncatedResult = execute(
        engine,
        "row-count",
        Map("input" -> truncated.toString, "inputFormat" -> "json", "expectedRows" -> "3")
      )
      assert(truncatedResult.status() == JobStatus.FAILED, truncatedResult.metrics())
      val mistyped = Files.writeString(
        workDir.resolve("mistyped.json"),
        "{\"id\":1,\"name\":\"a\"}\n{\"id\":\"oops\",\"name\":\"b\"}\n"
      )
      val mistypedResult = execute(
        engine,
        "row-count",
        Map(
          "input"        -> mistyped.toString,
          "inputFormat"  -> " JSON ",
          "schema"       -> "id INT, name STRING",
          "expectedRows" -> "2"
        )
      )
      assert(mistypedResult.status() == JobStatus.FAILED, mistypedResult.metrics())
      val valid = Files.writeString(
        workDir.resolve("valid.json"),
        "{\"id\":1,\"name\":\"a\"}\n{\"id\":2,\"name\":\"b\"}\n"
      )
      val validResult = execute(
        engine,
        "row-count",
        Map("input" -> valid.toString, "inputFormat" -> "json", "expectedRows" -> "2")
      )
      assert(validResult.status() == JobStatus.SUCCEEDED, validResult.message())
      assert(validResult.metrics().get("rows") == "2")
    } finally deleteRecursively(workDir)
  }

  test("row-count refuses JSON with more than one value on a line") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-joined-json")
    try {
      def count(content: String): JobExecutionResult = {
        val input = Files.writeString(workDir.resolve("joined.json"), content)
        execute(newEngine(), "row-count", Map("input" -> input.toString, "inputFormat" -> "json"))
      }
      // Spark counted one record for each of these lines.
      for (line <- Seq("{\"a\":1}{\"a\":2}", "{\"a\":1} {\"a\":2}", "{\"a\":1} rest")) {
        val result = count(s"{\"a\":0}\n$line\n")
        assert(result.status() == JobStatus.FAILED, result.metrics())
        assert(
          result
            .message()
            .matches(
              "requirement failed: input has text behind a JSON value: 1 line\\(s\\), the first in " +
                "file:.*/joined\\.json; write one value per line"
            ),
          result.message()
        )
      }
      val sound =
        count("{\"a\":\"}{\\\"\",\"b\":[{}]} \r\n\n[{\"a\":\"x\"},{\"a\":\"y\"}]\n{'a':'}\"}'}")
      assert(sound.status() == JobStatus.SUCCEEDED, sound.message())
      assert(sound.metrics().get("rows") == "4")
      // A file that means "no records" holds none; a JSON dataset has no header to tell it by.
      assert(count("").metrics().get("rows") == "0")
    } finally deleteRecursively(workDir)
  }

  test("spark converts csv to parquet and counts the result through the engine", PosixOnly) {
    requireNioSelectors()
    requireLocalHadoopWrites()
    val workDir = Files.createTempDirectory("datacraft-spark-pipeline")
    try {
      val input  = workDir.resolve("input.csv")
      val output = workDir.resolve("output.parquet")
      Files.writeString(input, "id,name\n1,alice\n2,bob\n3,carol\n", StandardCharsets.UTF_8)

      val engine = newEngine()

      val converted = execute(
        engine,
        "csv-to-parquet",
        Map(ParameterKeys.INPUT -> input.toString, ParameterKeys.OUTPUT -> output.toString)
      )
      assert(converted.status() == JobStatus.SUCCEEDED, converted.message())
      assert(converted.metrics().get("rows") == "3")

      val counted = execute(
        engine,
        "row-count",
        Map(
          ParameterKeys.INPUT        -> output.toString,
          ParameterKeys.INPUT_FORMAT -> "parquet"
        )
      )
      assert(counted.status() == JobStatus.SUCCEEDED, counted.message())
      assert(counted.metrics().get("rows") == "3")
    } finally
      deleteRecursively(workDir)
  }

  test("spark-version job reports the running spark runtime") {
    requireNioSelectors()
    val engine = newEngine()

    val result = execute(engine, "spark-version", Map.empty[String, String])

    assert(result.status() == JobStatus.SUCCEEDED, result.message())
    assert(result.metrics().get("sparkVersion").startsWith("4."))
  }

  test("ignore preserves existing data and append reports only newly written rows", PosixOnly) {
    requireNioSelectors()
    requireLocalHadoopWrites()
    val workDir = Files.createTempDirectory("datacraft-spark-modes")
    try {
      val input  = workDir.resolve("input.csv")
      val output = workDir.resolve("output.parquet")
      Files.writeString(input, "id\n1\n2\n")
      val engine = newEngine()
      val params = Map("input" -> input.toString, "output" -> output.toString)
      val first  = execute(engine, "csv-to-parquet", params)
      assert(first.status() == JobStatus.SUCCEEDED, first.message())
      assert(first.message() == s"Wrote 2 rows to $output")
      val ignored = execute(
        engine,
        "csv-to-parquet",
        params ++ Map("mode" -> "ignore", "input" -> workDir.resolve("missing.csv").toString)
      )
      assert(ignored.status() == JobStatus.SUCCEEDED)
      assert(ignored.metrics().get("rows") == "0")
      assert(ignored.metrics().get("skipped") == "true")
      assert(ignored.message() == s"Skipped: $output already exists (mode=ignore)")
      assert(
        execute(engine, "csv-to-parquet", params + ("mode" -> "errorifexists"))
          .status() == JobStatus.FAILED
      )
      val appended = execute(engine, "csv-to-parquet", params + ("mode" -> "append"))
      assert(appended.status() == JobStatus.SUCCEEDED)
      assert(appended.metrics().get("rows") == "2")
      assert(
        execute(engine, "row-count", Map("input" -> output.toString, "expectedRows" -> "4"))
          .status() == JobStatus.SUCCEEDED
      )
    } finally deleteRecursively(workDir)
  }

  test("append refuses a partitioned output, where no reader would find the rows", PosixOnly) {
    requireNioSelectors()
    requireLocalHadoopWrites()
    val workDir = Files.createTempDirectory("datacraft-spark-append-partitioned")
    try {
      val output = workDir.resolve("output.parquet")
      // Another tool wrote it; this project writes no partitions.
      SparkSessions.withSession(
        SparkRuntimeConfig.local("seed-partitions").copy(master = "local[1]")
      ) { spark =>
        spark
          .sql("SELECT 1 AS id, 'a' AS note, 'x' AS Day")
          .write
          .partitionBy("Day")
          .parquet(output.toString)
      }
      val before = filesUnder(output)
      val result = execute(
        newEngine(),
        "csv-to-parquet",
        Map(
          "input" -> Files
            .writeString(workDir.resolve("input.csv"), "id,note,day\n2,b,y\n")
            .toString,
          "output" -> output.toString,
          "mode"   -> "append"
        )
      )
      assert(result.status() == JobStatus.FAILED, result.metrics())
      assert(
        result.message() == s"requirement failed: Output $output is partitioned by Day; rows " +
          "appended beside its partitions are never read, so append to another output"
      )
      assert(filesUnder(output) == before)
    } finally deleteRecursively(workDir)
  }

  test("append refuses rows that do not fit the columns of the output", PosixOnly) {
    requireNioSelectors()
    requireLocalHadoopWrites()
    val workDir = Files.createTempDirectory("datacraft-spark-append-schema")
    try {
      val output                                       = workDir.resolve("output.parquet")
      val engine                                       = newEngine()
      def convert(content: String): JobExecutionResult = execute(
        engine,
        "csv-to-parquet",
        Map(
          "input"  -> Files.writeString(workDir.resolve("input.csv"), content).toString,
          "output" -> output.toString,
          "mode"   -> "append"
        )
      )
      def refused(content: String, difference: String): Unit = {
        val result = convert(content)
        assert(result.status() == JobStatus.FAILED, result.metrics())
        assert(
          result
            .message() == s"requirement failed: Output $output has other columns than the rows " +
            s"to append: $difference; set schema to the columns of the output"
        )
      }
      assert(convert("id,amount\n1,10\n").status() == JobStatus.SUCCEEDED)
      // Reading the dataset left the column out, or failed on the type.
      refused("id,total\n2,20\n", "amount is INT there and missing here")
      refused("id,amount,total\n2,20,1\n", "total is missing there and INT here")
      refused("id,amount\n2,20.5\n", "amount is INT there and DOUBLE here")
      // The order and the case of the names do not matter to a reader.
      val reordered = convert("Amount,id\n20,2\n")
      assert(reordered.status() == JobStatus.SUCCEEDED, reordered.message())
      assert(
        execute(engine, "row-count", Map("input" -> output.toString, "expectedRows" -> "2"))
          .status() == JobStatus.SUCCEEDED
      )
    } finally deleteRecursively(workDir)
  }

  test("append refuses an output with the rest of an interrupted write", PosixOnly) {
    requireNioSelectors()
    requireLocalHadoopWrites()
    val workDir = Files.createTempDirectory("datacraft-spark-append-rest")
    try {
      val output = workDir.resolve("output.parquet")
      val engine = newEngine()
      val params = Map(
        "input"  -> Files.writeString(workDir.resolve("input.csv"), "id\n1\n").toString,
        "output" -> output.toString,
        "mode"   -> "append"
      )
      assert(execute(engine, "csv-to-parquet", params).status() == JobStatus.SUCCEEDED)
      // A task that had finished when the job was killed. The next commit published its row too.
      val task = Files.createDirectories(output.resolve("_temporary/0/task_1"))
      val part = Files.list(output).filter(_.toString.endsWith(".parquet")).findFirst().get()
      Files.copy(part, task.resolve("part-00000-left.parquet"))
      val result = execute(engine, "csv-to-parquet", params)
      assert(result.status() == JobStatus.FAILED, result.metrics())
      assert(
        result.message() == "requirement failed: Output holds what an interrupted write left: " +
          s"$output/_temporary; remove it before you append"
      )
      deleteRecursively(output.resolve("_temporary"))
      assert(execute(engine, "csv-to-parquet", params).status() == JobStatus.SUCCEEDED)
      assert(
        execute(engine, "row-count", Map("input" -> output.toString, "expectedRows" -> "2"))
          .status() == JobStatus.SUCCEEDED
      )
    } finally deleteRecursively(workDir)
  }

  test("ignore refuses an output that holds no complete dataset", PosixOnly) {
    requireNioSelectors()
    // What a write leaves that was interrupted before, or while, its files were put in place.
    for (left <- Seq(Seq.empty, Seq("_temporary/0/part-0.parquet"), Seq("_temporary/0/x", "p-0"))) {
      val workDir = Files.createTempDirectory("datacraft-spark-incomplete")
      try {
        val output = Files.createDirectory(workDir.resolve("output"))
        for (name <- left) {
          Files.createDirectories(output.resolve(name).getParent)
          Files.writeString(output.resolve(name), "kept")
        }
        val result = execute(
          newEngine(),
          "csv-to-parquet",
          Map(
            "input"  -> Files.writeString(workDir.resolve("input.csv"), "id\n1\n").toString,
            "output" -> output.toString,
            "mode"   -> "ignore"
          )
        )
        assert(result.status() == JobStatus.FAILED, result.message())
        assert(
          result.message() == s"requirement failed: Output exists but is not complete: $output; " +
            "remove it or use mode=overwrite"
        )
        for (name <- left) assert(Files.readString(output.resolve(name)) == "kept")
      } finally deleteRecursively(workDir)
    }
  }

  test("a configured data root rejects conversions that leave it before touching data") {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-root-reject")
    try {
      val root = Files.createDirectory(workDir.resolve("root"))
      val kept = Files.createDirectories(root.resolve("keep")).resolve("part.parquet")
      Files.writeString(kept, "keep")
      val inside  = Files.writeString(root.resolve("in.csv"), "id\n1\n")
      val outside = Files.createDirectory(workDir.resolve("outside"))
      Files.writeString(outside.resolve("in.csv"), "id\n1\n")
      val engine = newEngine(Some(root.toString))

      val intoRoot = execute(
        engine,
        "csv-to-parquet",
        Map("input" -> outside.resolve("in.csv").toString, "output" -> root.toString)
      )
      assert(intoRoot.status() == JobStatus.FAILED)
      assert(
        intoRoot.message().contains("input must be inside the configured data root"),
        intoRoot.message()
      )
      assert(Files.readString(kept) == "keep")

      val leaving = execute(
        engine,
        "csv-to-parquet",
        Map("input" -> inside.toString, "output" -> outside.resolve("o.parquet").toString)
      )
      assert(leaving.status() == JobStatus.FAILED)
      assert(
        leaving.message().contains("output must be inside the configured data root"),
        leaving.message()
      )
      assert(!Files.exists(outside.resolve("o.parquet")))

      val overRoot =
        execute(
          engine,
          "csv-to-parquet",
          Map("input" -> inside.toString, "output" -> root.toString)
        )
      assert(overRoot.status() == JobStatus.FAILED)
      assert(
        overRoot.message().contains("output must be inside the configured data root"),
        overRoot.message()
      )
      assert(Files.readString(kept) == "keep")
    } finally deleteRecursively(workDir)
  }

  test(
    "a configured data root admits conversions inside it and no root leaves paths unconfined",
    PosixOnly
  ) {
    requireNioSelectors()
    requireLocalHadoopWrites()
    val workDir = Files.createTempDirectory("datacraft-spark-root-accept")
    try {
      val root    = Files.createDirectory(workDir.resolve("root"))
      val inside  = Files.writeString(root.resolve("in.csv"), "id\n1\n")
      val outside = Files.createDirectory(workDir.resolve("outside"))
      val within  = execute(
        newEngine(Some(root.toString)),
        "csv-to-parquet",
        Map("input" -> inside.toString, "output" -> root.resolve("out.parquet").toString)
      )
      assert(within.status() == JobStatus.SUCCEEDED, within.message())
      assert(within.metrics().get("rows") == "1")
      val unconfined = execute(
        newEngine(None),
        "csv-to-parquet",
        Map("input" -> inside.toString, "output" -> outside.resolve("out.parquet").toString)
      )
      assert(unconfined.status() == JobStatus.SUCCEEDED, unconfined.message())
      assert(unconfined.metrics().get("rows") == "1")
    } finally deleteRecursively(workDir)
  }

  test("managed jobs do not stop an externally owned Spark session") {
    requireNioSelectors()
    val session =
      SparkSessions.create(SparkRuntimeConfig.local("external-owner").copy(master = "local[1]"))
    try {
      val refused = execute(newEngine(), "spark-version", Map.empty[String, String])
      assert(refused.status() == JobStatus.FAILED)
      assert(
        refused.message() ==
          "requirement failed: A managed Spark job requires exclusive session ownership"
      )
      assert(session.range(3).count() == 3L)
    } finally session.stop()
  }
}
