package com.example.datacraft.spark

import com.example.datacraft.engine.JobStatus
import com.example.datacraft.spark.FileFixtures.deleteRecursively

import java.io.FileOutputStream
import java.nio.charset.Charset
import java.nio.file.{Files, Path}
import java.util.zip.GZIPOutputStream
import scala.util.Using

/** What the jobs find in the text of a CSV before Spark parses it: open quotes, line endings. */
class CsvTextSpec extends SparkJobFixture {

  private def withDirectory(body: Path => Unit): Unit = {
    requireNioSelectors()
    val workDir = Files.createTempDirectory("datacraft-spark-text")
    try body(workDir)
    finally deleteRecursively(workDir)
  }

  /** The message with which both jobs refuse `input`; an existing output stays as it was. */
  private def refusal(workDir: Path, input: Path, parameters: (String, String)*): String = {
    val output = Files.createDirectories(workDir.resolve("existing"))
    Files.writeString(output.resolve("sentinel"), "keep")
    val values  = parameters.toMap + ("input" -> input.toString)
    val results = Seq(
      execute(newEngine(), "csv-to-parquet", values + ("output" -> output.toString)),
      execute(newEngine(), "row-count", values + ("inputFormat" -> "csv"))
    )
    results.foreach(result => assert(result.status() == JobStatus.FAILED, result.metrics()))
    assert(Files.readString(output.resolve("sentinel")) == "keep")
    assert(results.map(_.message()).distinct.size == 1, results.map(_.message()))
    results.head.message()
  }

  test("a quote that is never closed fails instead of swallowing the records after it") {
    withDirectory { workDir =>
      val input =
        Files.writeString(workDir.resolve("open.csv"), "id,note\n1,\"first\n2,second\n3,third\n")
      assert(
        refusal(workDir, input) ==
          "requirement failed: input ends inside a quoted value: 1 file(s), the first is " +
          s"${input.toUri}; the file is cut off, or a quote in it is not closed"
      )
      assert(
        refusal(workDir, input, "multiLine" -> "false") ==
          "requirement failed: input has a quoted value that does not end on its line: 1 line(s), " +
          s"the first in ${input.toUri}; set multiLine=true when values hold line breaks"
      )
    }
  }

  test("text behind a closing quote fails with every delimiter") {
    withDirectory { workDir =>
      // With a delimiter of several characters Spark reads on, and the second record is lost.
      // So it does behind the first characters of one, which are text like any other.
      for {
        (delimiter, behind) <- Seq("," -> "b", "||" -> "b", "|~|" -> "|~b")
        multiLine           <- Seq("true" -> "file", "false" -> "line")
      } {
        val lines = Seq("id", "1", "2", "3").zip(Seq("note", s"\"a\" $behind", "c", "\"d\""))
        val input = Files.writeString(
          workDir.resolve("behind.csv"),
          lines.map { case (id, note) => s"$id$delimiter$note\n" }.mkString
        )
        val message =
          refusal(workDir, input, "delimiter" -> delimiter, "multiLine" -> multiLine._1)
        assert(message.startsWith("requirement failed: input has text behind a closing quote: 1 "))
        assert(message.contains(s"1 ${multiLine._2}(s), the first "), message)
        assert(message.contains(input.toUri.toString), message)
      }
    }
  }

  test("a delimiter written with a backslash separates the values it stands for") {
    withDirectory { workDir =>
      for ((written, meant) <- Seq("\\t" -> "\t", "\\\\" -> "\\", "|\\t" -> "|\t")) {
        for (multiLine <- Seq("true", "false")) {
          val options = Map("delimiter" -> written, "multiLine" -> multiLine)
          val view = inferred(s"id${meant}note\n1$meant\"a${meant}b\"\n\"2\"$meant\"c\"\n", options)
          assert(view.rows == Seq(Seq("1", s"a${meant}b"), Seq("2", "c")), written)
        }
        val input = Files.writeString(
          workDir.resolve("open.csv"),
          s"id${meant}note\n1$meant\"x\n2${meant}y\n"
        )
        val message = refusal(workDir, input, "delimiter" -> written)
        assert(
          message.startsWith("requirement failed: input ends inside a quoted value: "),
          message
        )
      }
    }
  }

  test("an open quote is found in compressed files and in every charset") {
    withDirectory { workDir =>
      // The second byte of this character is the one ASCII uses for the backslash.
      val text  = "id;note\n1;\"\u8868\"\n2;\"\u8868\n3;x\n"
      val input = workDir.resolve("open.csv.gz")
      Using.resource(new GZIPOutputStream(new FileOutputStream(input.toFile)))(
        _.write(text.getBytes(Charset.forName("Shift_JIS")))
      )
      for (multiLine <- Seq("true", "false")) {
        val message = refusal(
          workDir,
          input,
          "encoding"  -> "Shift_JIS",
          "escape"    -> "\\",
          "delimiter" -> ";",
          "multiLine" -> multiLine
        )
        assert(message.contains("/open.csv.gz"), message)
      }
    }
  }

  test("quotes that open no value are text, and a closed value may end the file") {
    val records = Seq("1,5\" pipe", "2,\"5\"\" pipe\"", "3,\"a,b\"", "4,say \"no", "5,\"end\"")
    val values  = Seq("5\" pipe", "5\" pipe", "a,b", "say \"no", "end")
    for (multiLine <- Seq("true", "false"); mark <- Seq("", "\ufeff")) {
      val view = inferred(
        mark + ("\"id\",note" +: records).mkString("\n"),
        Map("multiLine" -> multiLine)
      )
      assert(view.types == Map("id" -> "integer", "note" -> "string"))
      assert(view.rows.map(_.last) == values, multiLine)
    }
  }

  test("an empty value is NULL, and a line of blanks no record without multiLine") {
    requireNioSelectors()
    val text = "id\tnote\n1\t\"\"\n\t\n2\tx\n"

    def rows(multiLine: String): Seq[Seq[String]] =
      inferred(text, Map("delimiter" -> "\t", "multiLine" -> multiLine)).rows
    assert(rows("true") == Seq(Seq("1", "null"), Seq("null", "null"), Seq("2", "x")))
    assert(rows("false") == Seq(Seq("1", "null"), Seq("2", "x")))
  }

  test("a line break inside a quoted header leaves the line ending of the file as it is") {
    requireNioSelectors()
    for ((ending, inside) <- Seq("\r\n" -> "\n", "\n" -> "\r\n", "\r" -> "\n")) {
      val lines = Seq(s"id,\"two${inside}lines\",note", "1,a,x", "2,\"b\",y")
      val view  = inferred(lines.mkString("", ending, ending))
      assert(view.types.keySet == Set("id", s"two${inside}lines", "note"))
      assert(view.rows == Seq(Seq("1", "a", "x"), Seq("2", "b", "y")))
    }
  }
}
