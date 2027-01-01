package com.example.datacraft.spark

import org.scalatest.funsuite.AnyFunSuite

import java.math.{BigDecimal, MathContext}
import scala.util.Random

class CsvInputSpec extends AnyFunSuite {

  test("a double read back from what a program wrote for it is the same number") {
    val random = new Random(20270101L)
    val usual  =
      Iterator.continually(random.nextDouble() * math.pow(10, random.nextInt(12).toDouble))
    val any = Iterator.continually(java.lang.Double.longBitsToDouble(random.nextLong()))
    // Beside a power of two the gaps to the two neighbours differ, and so does the rounding.
    val powers = (-1074 to 1023).iterator.map(Math.scalb(1.0, _))
    for (double <- usual.take(20000) ++ any.filter(_.isFinite).take(20000) ++ powers) {
      val exact = new BigDecimal(double)
      // The shortest text, as Java, Python and JavaScript write it, and 17 digits, as C and R do.
      for (text <- Seq(double.toString, exact.round(new MathContext(17)).toString))
        assert(text.toDouble == double && !CsvInput.changedByDouble(text), text)
      // Fifteen digits always survive, whatever the number.
      val rounded = exact.round(new MathContext(15))
      assert(
        rounded.toString.toDouble.isInfinite || double.abs < 1e-290 ||
          !CsvInput.changedByDouble(rounded.toString),
        rounded
      )
    }
    for (
      text <- Seq(
        "",
        " ",
        "NaN",
        "-Infinity",
        "0",
        "-0.0",
        "0E-9",
        "+5",
        "5.",
        " 1e5 \r",
        "0E2147483647"
      )
    )
      assert(!CsvInput.changedByDouble(text), text)
    for (
      text <- Seq(
        "12D",
        "1.5f",
        "0x1p3",
        "12e4567",
        "-7e1234",
        "1E-400",
        "1E-99999999999",
        "9007199254740993",
        "1234567890123456.78"
      )
    )
      assert(CsvInput.changedByDouble(text), text)
  }
}
