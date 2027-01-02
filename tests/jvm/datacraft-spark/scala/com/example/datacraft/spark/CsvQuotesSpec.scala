package com.example.datacraft.spark

import com.univocity.parsers.common.TextParsingException
import com.univocity.parsers.csv.CsvParser
import org.apache.spark.sql.catalyst.csv.CSVOptions
import org.scalatest.funsuite.AnyFunSuite

import java.io.StringReader
import scala.jdk.CollectionConverters._

/** Checks [[CsvQuotes]] against the parser whose reading of quotes it has to foresee. */
class CsvQuotesSpec extends AnyFunSuite {

  private def read(text: String, delimiter: String = ",", escape: Char = '"'): CsvQuotes = {
    val quotes = new CsvQuotes(delimiter, escape)
    text.foreach(quotes.accept)
    quotes
  }

  /** Every text of up to `length` characters from `alphabet`. */
  private def texts(alphabet: String, length: Int): Iterator[String] =
    Iterator
      .iterate(Seq(""))(shorter => shorter.flatMap(text => alphabet.map(text + _)))
      .take(length + 1)
      .flatten

  /**
   * What Spark's parser makes of the record `Z` behind `text`: a record of its own, or a part of a
   * value that is still open. None when the parser refuses the text.
   */
  private def parserIsOpen(parser: CsvParser, text: String): Option[Boolean] =
    try {
      val records = parser.parseAll(new StringReader(text + "\nZ")).asScala
      Some(!records.last.sameElements(Array("Z")))
    } catch { case _: TextParsingException => None }

  for {
    (delimiter, escape, alphabet) <- Seq(
      (",", "\"", "a\", \n"),
      (",", "\\", "a\",\\\n"),
      ("\t", "\"", "a\"\t \n"),
      ("||", "\"", "a\"| \n"),
      ("|~|", "\"", "a\"|~ \n"),
      ("||~", "\"", "a\"|~ \n")
    )
  } test(s"quotes are open where the parser says so: delimiter [$delimiter], escape [$escape]") {
    val options = CsvReadOptions(
      Map("delimiter" -> delimiter, "escape" -> escape, "header" -> "false"),
      inferSchema = false
    )
    val parser =
      new CsvParser(new CSVOptions(options, columnPruning = true, "UTC").asParserSettings)
    val outcomes = texts(alphabet, length = 6)
      .map { text =>
        val expected = parserIsOpen(parser, text)
        val quotes   = read(text, delimiter, escape.head)
        // With a longer delimiter the parser reads on behind such a quote, over any record.
        if (delimiter.length == 1) assert(quotes.malformed == expected.isEmpty, s"[$text]")
        if (!quotes.malformed) assert(expected.contains(quotes.open), s"[$text]")
        if (quotes.malformed) None else expected
      }
      .toSeq
      .groupBy(identity)
      .map { case (outcome, all) => outcome -> all.size }
    // The comparison means something only when each of the outcomes was met often.
    for (outcome <- Seq(Some(true), Some(false), None)) assert(outcomes(outcome) > 500, outcomes)
  }

  test("the line ending is the first one outside quotes") {
    for (ending <- Seq("\n", "\r\n", "\r"); inside <- Seq("\n", "\r\n", "\r")) {
      val quotes = read(s"a,\"b${inside}c\"${ending}1,2$ending")
      assert(quotes.lineEnding == ending)
      assert(quotes.misleads == (inside != ending))
      assert(!quotes.open)
    }
    assert(read("a,b").lineEnding == "")
    assert(!read("\"a\nb\",c").misleads, "a single record ends with the text")
  }

  test("another line ending than the first is found outside quotes only") {
    for (first <- Seq("\n", "\r\n", "\r"); other <- Seq("\n", "\r\n", "\r")) {
      assert(read(s"a${first}b${other}c${first}d").mixed == (first != other))
      assert(read(s"a${first}b$other").mixed == (first != other), "the text ends with it")
      assert(!read(s"a$first\"b${other}c\"$first").mixed)
    }
    assert(!read("a\r\r\rb").mixed)
    assert(!read("a\n\nb\n").mixed)
  }

  test("the parser finds every record of one column in a text with one line ending") {
    val options = CsvReadOptions(Map("header" -> "false"), inferSchema = false)
    val parser  =
      new CsvParser(new CSVOptions(options, columnPruning = true, "UTC").asParserSettings)
    // The jobs refuse an input without any text before the parser sees it, and the parser does not
    // recognise a CR that ends a text of four characters or fewer.
    val (mixed, sound) =
      texts("ab\r\n", length = 7)
        .filter(text => text.exists(_.isLetter) && (text.length > 4 || !text.endsWith("\r")))
        .partition(read(_).mixed)
    val misread = sound.filter { text =>
      val records = parser.parseAll(new StringReader(text)).asScala.map(_.toSeq).toSeq
      records != text.split("\r\n|\r|\n").filter(_.nonEmpty).map(Seq(_)).toSeq
    }.toSeq
    val shown = misread.map(_.replace("\r", "\\r").replace("\n", "\\n"))
    assert(shown.isEmpty, shown.length)
    // Some of the others are read in another way, which is why they are refused.
    assert(mixed.exists { text =>
      parser.parseAll(new StringReader(text)).asScala.exists(_.exists(_.contains('\n')))
    })
  }

  test("a carriage return ends a record only in a file without line feeds") {
    assert(read("a\r\"b").open)
    assert(read("a\r1\r\"b").open)
    assert(!read("a\nb\r\"c").open)
    assert(!read("a\r\nb\r\"c").open)
  }

  test("a reset follower knows nothing of the text before") {
    val quotes = read("a,\"b\r\nc")
    assert(quotes.open)
    quotes.reset()
    assert(!quotes.open && quotes.lineEnding.isEmpty && !quotes.misleads)
    "\"x\"y".foreach(quotes.accept)
    assert(quotes.malformed)
    quotes.reset()
    assert(!quotes.malformed)
    "x\n\"y\"".foreach(quotes.accept)
    assert(!quotes.open && quotes.lineEnding == "\n")
  }
}
