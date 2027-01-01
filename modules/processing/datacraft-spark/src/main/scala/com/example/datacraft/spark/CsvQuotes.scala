package com.example.datacraft.spark

/**
 * Follows the quotes of a CSV text, one character at a time, as the parser of Spark does with the
 * options of [[CsvReadOptions]]: a quote opens a value only as its first character, a value that is
 * not quoted ends with its line, and `escape` in front of a quote makes it part of the value.
 *
 * It answers what the parser does not report, or not for every delimiter: whether the text ends
 * inside a quoted value, whether one has text behind its closing quote, and which line ending
 * stands between the records.
 */
private[spark] final class CsvQuotes(delimiter: String, escape: Char) {
  import CsvQuotes._

  private var state: Int = FieldStart
  // How many characters of the delimiter the text shows right now.
  private var matched     = 0
  private var textBehind  = false
  private val anywhere    = new FirstLineEnding
  private val afterRecord = new FirstLineEnding

  def accept(character: Char): Unit = {
    anywhere.accept(character)
    state match {
      case Quoted =>
        if (character == Quote) state = Closed
        else if (character == escape) state = Escaped
      // An escape in front of anything but a quote or itself stands for itself.
      case Escaped => state = Quoted
      case _       =>
        afterRecord.accept(character)
        if (character == '\n' || character == '\r' && afterRecord.found == "\r") {
          if (state == Behind) textBehind = true
          startField()
        } else if (character == delimiter.charAt(matched)) {
          matched += 1
          if (matched == delimiter.length) startField()
          else
            state = state match {
              case Closed | Blank | Behind => Behind
              case _                       => Unquoted
            }
        } else {
          matched = if (character == delimiter.charAt(0)) 1 else 0
          outsideDelimiter(character)
        }
    }
  }

  private def outsideDelimiter(character: Char): Unit = state match {
    case FieldStart => state = if (character == Quote) Quoted else Unquoted
    // Two quotes are one when the quote escapes itself.
    case Closed if character == Quote       => if (escape == Quote) state = Quoted
    case Closed | Blank if character <= ' ' => state = Blank
    case Closed | Blank | Behind            =>
      textBehind = true
      state = Unquoted
    case _ => ()
  }

  private def startField(): Unit = {
    state = FieldStart
    matched = 0
  }

  /** Whether the text so far ends inside a quoted value. */
  def open: Boolean = state == Quoted || state == Escaped

  /** Whether anything but blanks stands between a closing quote and the end of its value. */
  def malformed: Boolean = textBehind || state == Behind

  /** The line ending after the first record, or "" without one. */
  def lineEnding: String = afterRecord.found

  /**
   * Whether the first line break of the text is another one than that after the first record: it
   * stands in a quoted value then. Spark takes the first it sees for the one between records.
   */
  def misleads: Boolean = lineEnding.nonEmpty && anywhere.found != lineEnding

  /** Starts over, for the next text. */
  def reset(): Unit = {
    startField()
    textBehind = false
    anywhere.reset()
    afterRecord.reset()
  }
}

private object CsvQuotes {
  private val Quote = '"'

  private val FieldStart = 0
  private val Unquoted   = 1
  private val Quoted     = 2
  // Behind the escape character inside a quoted value.
  private val Escaped = 3
  // Behind a quote inside a quoted value: its end, unless another quote follows.
  private val Closed = 4
  // Behind blanks that follow a closing quote.
  private val Blank = 5
  // Behind the first characters of a delimiter that follows a closing quote.
  private val Behind = 6

  /** Finds the first of LF, CRLF and CR in the characters it is given. */
  private final class FirstLineEnding {
    private var ending = ""
    private var known  = false

    def accept(character: Char): Unit =
      if (!known) {
        if (ending.nonEmpty) {
          if (character == '\n') ending = "\r\n"
          known = true
        } else if (character == '\n') {
          ending = "\n"
          known = true
        } else if (character == '\r') ending = "\r"
      }

    /** What was found so far; a CR that ends the text, or has just been given, counts as one. */
    def found: String = ending

    def reset(): Unit = {
      ending = ""
      known = false
    }
  }
}
