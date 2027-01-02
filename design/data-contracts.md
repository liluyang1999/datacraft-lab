# Data contracts

This document specifies what callers of the jobs can rely on: results and failures, parameters and
their messages, metrics, write modes, path confinement, IO boundaries and the HTTP status codes.
It describes the code in `modules/`; the tests that pin each contract are listed at the end. The
module structure behind it is in [architecture.md](architecture.md).

The same `DataJob` runs through CLI, HTTP, and Airflow. Spark jobs (`spark-version`,
`csv-to-parquet`, `row-count`) require the Spark runtime, normally `spark-submit`. On a plain JVM,
such as the `datacraft/jvm` image, they return FAILED with "Spark runtime is not on the classpath
(missing <class>); launch Spark jobs with spark-submit", where `<class>` is, for example,
`org/apache/spark/sql/SparkSession`. That hint appears only when Spark itself cannot be loaded:
under `spark-submit`, a missing class such as a file-system connector built for another Hadoop keeps
its original `NoClassDefFoundError`. The plain-JVM jobs `csv-profile`, `csv-quality` and `file-checksum` need no
Spark: the CSV jobs inspect small files in memory and `file-checksum` streams a file of any
size. Managed Spark jobs in one JVM serialize session ownership, so one request cannot stop another
request's context. An externally owned active session is rejected ("requirement failed: A managed
Spark job requires exclusive session ownership") and left running.

## Failure contract

A run always ends in a result with `jobName`, `status`, `message` and `metrics`; the engine's
result factories add `durationMillis` to the metrics. `JobExecutionEngine` turns an unknown job
name, a `null` result and every `Throwable` a job throws into a FAILED result; only
`VirtualMachineError`s (`OutOfMemoryError`, `StackOverflowError`, `InternalError`) propagate. The
message is the exception's message, or its fully qualified class name when the message is blank.
For an `Error` it is `SimpleClassName: message` (the simple name alone when the message is blank),
e.g. `NoClassDefFoundError: org/apache/spark/sql/SparkSession`. Each such throwable is logged once
at `ERROR` as "Job <name> failed" with its stack trace through `System.Logger` (java.util.logging,
on stderr, by default); stdout JSON and `--result-file` do not change. A FAILED result that a job
returns itself, such as a quality-gate mismatch of a plain-JVM job or the Spark runtime hint above,
and a `null` result are not logged.

The logged throwable carries the result's message, so the log can contain text the caller sent,
such as an `input` path, with a line break in it on a file system that allows one: read the log as
free text, not as one record per line. A rejected number is never logged. The exceptions for
`expectedRows` and `maxBytes` name the key and the range and carry no cause that quotes the value.

Parameter rejections are FAILED results too, not usage errors: the CLI exits 1 and still prints
the `--json` result and writes `--result-file`, and the HTTP API answers 500 with the result body.
Spark messages raised by Scala `require` carry the prefix `requirement failed: `; messages quoted
below without it have none.

## Spark job parameters

Spark jobs check their parameters before a SparkSession starts, in this order:

1. Parameter names are case-sensitive. A key that differs from a Spark job parameter only by case
   or by surrounding whitespace fails with "Unknown parameter <key>; did you mean <name>?", for
   example for `inferschema`, `Schema`, `expectedrows`, `Mode`, `SPARK.MASTER` or `"expectedRows "`
   (a `--param 'expectedRows =3'` or an HTTP query key `expectedRows+`). Correctly spelled unknown keys are still
   ignored, so one `--config` file can serve several jobs.
2. The runtime settings. `spark.shufflePartitions` must be a 32-bit integer >= 1
   ("spark.shufflePartitions must be a 32-bit integer >= 1"); without that parameter, a malformed
   launcher `spark.sql.shuffle.partitions` fails with the same message under that name;
   `spark.enableHive` must be true or false; and a blank `spark.appName` fails with "requirement
   failed: Spark appName must not be blank.".
3. The job's own parameters: "Missing required parameter: <key>", "requirement failed: Invalid
   write mode", "<key> must be true or false", "requirement failed: delimiter must be nonempty and
   must not contain quotes, newlines or NUL", "requirement failed: escape must contain exactly one
   character", the `encoding` rule in [CSV and numeric precision](#csv-and-numeric-precision), the
   glob rule below, and the `row-count` rules in
   [Write and verification behavior](#write-and-verification-behavior).

Data-root confinement, the input/output overlap guard and the existing-output check need Spark's
Hadoop configuration, so they run after the session starts. On a JVM without Spark, `row-count`
still reports every parameter error first. `csv-to-parquet` reports case variants, missing
`input`/`output`, an invalid mode and CSV option errors first, but its glob check needs Hadoop
classes, so a glob input gets the spark-submit hint there.

`csv-to-parquet` input must be a literal file or directory path. An input containing any of
`{ } [ ] * ?` or a backslash fails with "requirement failed: input must be a literal file or
directory path; glob patterns cannot be overlap-checked". On Windows, Hadoop converts backslash
separators to `/` before this check.

Master precedence: `--param spark.master` > `--master` > `spark.master` in `--config` >
`spark-submit --master` > `local[*]`. Shuffle partitions: `spark.shufflePartitions` (`--param`
over `--config`) > `spark-submit --conf spark.sql.shuffle.partitions` > 8. Session time zone:
`spark-submit --conf spark.sql.session.timeZone` > UTC; the zone of the host plays no part, so a
timestamp without a zone is the same instant wherever the job runs. `spark.master`,
`spark.appName` and `spark.warehouseDir` are trimmed, and a blank `spark.master` parameter falls
back to the launcher or `local[*]`. Without an explicit master a job therefore runs on whatever
master `spark-submit` names. The application name is never taken from `spark-submit --name`: it
defaults to `datacraft-lab-<job name>`; set it with `--param spark.appName`. `spark.enableHive`
defaults to `false`. `spark.warehouseDir` has no default; when given, it becomes
`spark.sql.warehouse.dir`.

A Spark job that succeeds reports these metrics, besides `durationMillis`, and this message:

| Job | Metrics | Message |
| --- | --- | --- |
| `csv-to-parquet` | `rows`, `input`, `output`, `skipped` (`true` only when `mode=ignore` found the destination) | "Wrote <rows> rows to <output>", or "Skipped: <output> already exists (mode=ignore)" |
| `row-count` | `rows`, `input`, `inputFormat` | "<rows> rows in <input>" |
| `spark-version` | `sparkVersion` | "Spark <version>" |

## CSV and numeric precision

`csv-to-parquet` accepts `input`, `output`, `mode`, `header`, `delimiter`, `schema`, `inferSchema`,
`multiLine`, `escape` and `encoding`. CSV defaults are header=true, delimiter=comma,
inferSchema=true, multiLine=true, RFC double-quote escaping and encoding=UTF-8. The delimiter may
have several characters (for
example `||`) but must not contain a double quote, CR, LF or NUL. As in Spark, a backslash
begins an escape: `\t` stands for a tab and `\\` for one backslash. Invalid booleans and malformed
records fail visibly; headers must agree with an explicit schema. Use `multiLine=false` for known
single-line CSV files when splitting large files across tasks matters. Backslash-escaped sources
can set `escape=\`.

`encoding` names the charset of the CSV input, UTF-8 by default. The value is trimmed and may be
any name or alias the JVM knows for a charset that encodes ASCII as ASCII: UTF-8, the ISO-8859 and
Windows code pages, GBK, GB18030, Big5, Shift_JIS, the EUC family. Spark splits a file into lines
at the bytes LF and CR before it decodes them, which is wrong for UTF-16, UTF-32 and EBCDIC, so
those, an unknown name and a blank value fail before Spark starts with "encoding must name a
charset this JVM supports that encodes ASCII as ASCII, such as UTF-8, GBK or ISO-8859-1" (the value
is not repeated). Only CSV input has an encoding: `row-count` on another format ignores the
parameter.

Input that is not valid text in its encoding fails the job. Spark's own CSV reader would not: it
replaces such bytes with U+FFFD and succeeds, so a GBK or Latin-1 export read as UTF-8 would be
converted into damaged text. `csv-to-parquet` and `row-count` on CSV therefore first read the input
once more as raw lines, decompressed the way the CSV reader would, and decode every line strictly.
A failure reads "requirement failed: input is not valid <charset>: <n> line(s) cannot be decoded,
the first in <file URI>; set encoding to the charset the data was written in", and
`csv-to-parquet` reports it before anything is written, so an existing output stays as it was.
A file that begins with the UTF-8 byte order mark is UTF-8: under any other `encoding` the job
fails with "requirement failed: input is not valid <charset>: <n> file(s) start with the UTF-8
byte order mark, the first is <file URI>; set encoding to UTF-8". Without this rule the mark's
three bytes would be decoded in the named charset and end up in the first column's name, which
is what a spreadsheet's "CSV UTF-8" export read as Shift_JIS or US-ASCII produced.
Two limits remain: the check costs one more pass over the input (and, for an encoding other
than UTF-8, one short read of each file), and a wrong encoding whose bytes happen to be valid in
the named charset is not detected otherwise (UTF-8 text without a mark is always valid
ISO-8859-1, and often valid GBK).

A quote that opens a value must be closed, and nothing but blanks may follow the closing one. The
reader ends an open value by itself at the end of the file, or of the line with `multiLine=false`, so
one missing quote would turn every later record into a part of that value and the job would succeed
with a fraction of the rows; behind a delimiter of several characters it does the same with text that
follows a closing quote. Both jobs follow the quotes first and fail with one of:

- "requirement failed: input ends inside a quoted value: <n> file(s), the first is <file URI>; the
  file is cut off, or a quote in it is not closed" (`multiLine=true`);
- "requirement failed: input has a quoted value that does not end on its line: <n> line(s), the first
  in <file URI>; set multiLine=true when values hold line breaks" (`multiLine=false`);
- "requirement failed: input has text behind a closing quote: <n> file(s), the first is <file URI>; a
  quote inside a value is not escaped, or one before it is not closed" (or `line(s), the first in`).

A quote that is not the first character of its value is text: `5" pipe` needs no escaping. An open
quote that a later one happens to close cannot be told from a value with line breaks; `expectedRows`
is the check for that. With `multiLine=true` this reads files that hold a quote one more time. On
188 MiB that read took about 1 s and all checks of the text 2.7 s, beside 8.2 s for the parse.

The same pass requires some text. An export that broke off at once leaves a file of zero bytes or
of line ends only; with a `schema` Spark would read it as zero rows, and the default overwrite would
replace good output with an empty dataset. `csv-to-parquet` and `row-count` fail with "requirement
failed: input is empty: it holds no line of text". A batch that has no records says so with a header
line. With `header=false` there is no such line, so a batch without records cannot be told from one
that broke off, and it fails as well: do not start the job for it. Blanks and NUL characters, which a
full disk can leave, are no text. The rule looks at the input as a whole: an empty file beside others
with records is normal, since Hive and MapReduce write one for every task without rows.

A file has one kind of line ending. The reader learns it from the first line, so a file that starts
with LF and goes on with CRLF would keep a carriage return at the end of every later record. When
the last column's name or any of its values ends in one, `csv-to-parquet` fails before it writes:
"requirement failed: input mixes line endings: values of the last column (<name>) end in a carriage
return; write the file with one kind of line ending, and no carriage return at the end of a quoted
value". The last column is the last one of the files, not a partition column taken from their paths.
Most other types already fail as a malformed record. `DOUBLE` does not, because its parser ignores
the character, so an inferred last column of that type is looked at as text.

With `multiLine=true` the reader ends a record at that first kind of line ending alone. In a file of
one column, where no delimiter stops it, it would take all lines up to the next one for one value:
five identifiers joined from a Windows and a Linux list became three rows. Both jobs therefore fail
when a file of one column has two kinds outside quotes: "requirement failed: input mixes line endings:
<n> file(s) of one column, the first is <file URI>; write the file with one kind of line ending, and
values that hold a line break in quotes". With more columns the joined lines have too many values and
fail by themselves; `multiLine=false` ends a record at any of the three. The check reads files of one
column once more.

The line ending of a file is the first one outside quotes. Spark takes the first of all, also one
inside a quoted header such as spreadsheets write, and would then keep a carriage return in every
record or join several of them. Where the two differ the jobs name the right one to Spark, in which
case a CRLF inside a quoted value stays as it is and a NUL character inside one is dropped. Spark can
be told only one ending for all files: when they differ, such an input fails with "requirement failed:
input mixes line endings between its files, and a quoted value hides the one of <file URI>; write all
files with one kind of line ending".

Since 4.0 Spark's readers accept only UTF-8, ISO-8859-1, US-ASCII and the UTF-16/32 family by
themselves. For any other charset the job sets `spark.sql.legacy.javaCharsets=true` on its own
session, which makes Spark use the JDK's charsets; no other session sees the setting.

With the default `multiLine=true`, a CRLF inside a quoted field is stored as LF, whereas
[`CsvFiles`](#csvfiles) keeps it. Spark reads an empty value as NULL, quoted (`""`) or not. With
`multiLine=false` it skips lines of blanks only, and with a tab as the delimiter a record without any
value is one: it is not converted and not counted.

Schema inference is convenient, but it cannot know whether `001` is an identifier or whether a
number requires decimal precision. For identifiers, money, and contractual schemas, pass explicit
types:

```bash
spark-submit --master 'local[2]' --class com.example.datacraft.cli.Runner \
  modules/interfaces/datacraft-cli/target/datacraft-cli.jar \
  --command csv-to-parquet --master 'local[2]' \
  --param input=data/input.csv --param output=data/output.parquet \
  --param 'schema=id STRING, amount DECIMAL(22,4), note STRING' --json
```

`inferSchema=false` preserves text columns when no schema is supplied. Without inference the value
of a partition directory is text as well: `store=001` stays `001` unless `schema` declares `store`
with another type. With inference it is the number 1, like a column of the file.

Inference recognises dates and timestamps in the spellings Spark reads by default, such as
`2026-01-05`, `2026-01-05 10:20` and `2026-01-05T10:20:30.5+08:00`; a column that holds both is a
timestamp in whatever order its rows come. Values that Spark would change stay text, with their
whole column:

- a time without a date, `08:30` or `T08:30`, to which Spark adds the day of the run, so the same file
  would give another value tomorrow;
- a month or a part number, `2026-01` or `1234-5`, which it reads as the first day of a month;
- a number with a type suffix, `12D` or `12F`, which it reads as 12;
- a whole number of 16 digits or more in a column of fractions, `9007199254740993` beside `1.5`, which
  becomes the `DOUBLE` 9007199254740992 (a column of whole numbers only is `BIGINT` or `DECIMAL` and
  keeps them);
- a number that a `DOUBLE` does not give back: `1234567890123456.78`, which has more digits than it
  holds, and codes or values beyond its range, `12e4567` and `1E-400`, which became `Infinity` and 0.
  `0.10000000000000001`, a double written with all its digits, is that double and stays a number;
- a timestamp with a digit other than zero after the sixth of its fraction, since `TIMESTAMP` holds
  microseconds.

A column declared `DOUBLE` in `schema` is read as Spark's cast reads it, and so is the fraction of a
second in one declared `TIMESTAMP`. The checks of inferred types cost one more pass over the input, and only when it has
a `TIMESTAMP` or a `DOUBLE` column.

A partition column that the files hold as well keeps its place in the files and takes its value from
the directory. This works with inferred types or `inferSchema=false`; Spark leaves the column out of
a declared schema, so the header does not match it and the job fails.

A declared `DECIMAL(p,s)` rounds what does not fit its scale: under `DECIMAL(10,2)`, `1.005` is
stored as `1.01` and the job succeeds. Declare the scale the source really has. A value with more
digits before the point than the type holds fails as a malformed record.

A declared `DECIMAL` takes a point as the decimal mark. Spark by itself drops every comma, so `19,99`
would be stored as 1999 and the job would succeed. A comma is accepted only where it can be nothing
but a thousands separator: before a point, `1,234.50`, or several times, `1,234,567`. Any other fails
before anything is written, with "requirement failed: input has a comma in the DECIMAL column <name>
that is not surely a thousands separator; write the numbers with a point before the decimals". That
includes `1,234`, which is one amount in Boston and another in Berlin. The check costs one more pass,
only for a schema with a `DECIMAL` column. Inferred types keep such a column as text.

A declared `DATE` takes a date alone. Spark by itself drops whatever follows the day, so
`2026-01-05 23:59` and `2026-01-05 n/a` would both be stored as the date, and it adds what is missing:
`2026-01` would become the first of January and `45296`, the number by which a spreadsheet means
2024-01-05, the first day of the year 45296. The job would succeed. Any such value fails before anything
is written, with "requirement failed: input has a value that is not a date alone in the DATE column
<name>; write dates as 2026-01-05, or declare the column as STRING, or as TIMESTAMP when it holds times
of day". Midnight, as exports of a date column often write it (`2026-01-05 00:00:00`), says nothing that
would be lost and passes. The check shares its pass with the one of the `DECIMAL` columns.

A declared `TIMESTAMP` needs a full date. To a time alone, `08:30`, Spark adds the day of the run, so
the same file would give another value tomorrow, and `2026-01` or `45296` become a first of January as
above. Such a value fails with "requirement failed: input has a value without a full date in the
TIMESTAMP column <name>; write times as 2026-01-05 08:30:00, or declare the column as STRING".

A column declared `NOT NULL` needs a value in every row. Spark accepts the words and ignores them; the
jobs fail instead, before anything is written, with "requirement failed: input has rows without a value
in the NOT NULL column <name>". `row-count` checks this for every format in which it is given a
`schema`. The words are not checked on a field inside a `STRUCT`.

A file that does not fit its columns fails with "Cannot read <file>: a record does not fit the
columns or their types"; the record itself is not quoted, because messages are stored and displayed.
For the same reason the message of any other Spark failure ends before the stack trace that Spark
writes into it; the log of the process has both.
When the header does not match, the message names the first difference, for example "Cannot read
<file>: the header does not match the columns. Expected: amount but found: total". Without a schema
every column needs a name of its own in the header: Spark names a column without one `_c1`, after its
position, and then misses that name in the file.

## Write and verification behavior

Conversion rejects equal, ancestor, and descendant input/output paths with "requirement failed:
Input and output paths must not overlap". Local paths are compared after resolving relative, `..`
and symbolic-link spellings. HDFS paths are compared after canonicalising the authority (host case,
default port), with scheme-less paths resolved against `fs.defaultFS`: with
`fs.defaultFS=hdfs://nn:8020`, the paths `hdfs://nn:8020/x`, `hdfs://nn/x` and `/x` overlap. Paths
on different file systems never overlap. Conversion validates and caches a complete CSV snapshot
before writing; counting and writing reuse the snapshot, and the cache is released on failure as
well as success. Malformed input cannot erase a previously valid destination. Source files must
remain immutable while a job is running.

Spark does not read every file below a directory. It goes into subdirectories only when they name
partitions, `day=2026-01-05`, and once one of them does it leaves out the files beside them; either way
without a word. `csv-to-parquet` and `row-count`, in every format, fail instead: "requirement failed:
input holds <n> data file(s) in subdirectories that Spark does not read, the first is <file URI>; name
the directory that holds the files", or "... beside its partition directories that Spark does not
read, ...".

An input without data files fails with "requirement failed: input contains no data files (Spark
skips names starting with _ or .)", in `csv-to-parquet` before anything is written and in
`row-count` instead of counting 0. Spark's file listing ignores names that start with `_` or `.`,
so such a file, a directory holding only such files and an empty directory would otherwise read as
zero rows whenever a `schema` is given, and the default overwrite would replace the destination
with an empty dataset. A header-only file is a data file: it converts to zero rows. A file without
any text is not (see [CSV and numeric precision](#csv-and-numeric-precision)).

| Mode | Existing destination | `metrics.rows` |
| --- | --- | --- |
| `overwrite` (default) | Replaced after input validation | Rows in this conversion |
| `append` | Additional data is appended | Newly appended rows only |
| `ignore` | Left unchanged; source is not scanned; message `Skipped: <output> already exists (mode=ignore)` | 0, with `skipped=true` |
| `error` / `errorifexists` | Fails with `requirement failed: Output already exists: <output>` before scanning input | Failed result |

An overwrite retry is appropriate for an immutable batch. Append retries can duplicate records;
callers must supply deduplication or transaction semantics if they choose append. Rows are appended
only to a dataset with the same columns, by name and type, in any order: Spark by itself adds the
files, and a reader then misses columns or fails on a type. The job fails instead, with "requirement
failed: Output <output> has other columns than the rows to append: <name> is <type> there and <type>
here; set schema to the columns of the output". A dataset in partition directories takes no rows
either: the new files would lie beside them, where no reader looks, so the job fails with "requirement
failed: Output <output> is partitioned by <names>; rows appended beside its partitions are never read, so
append to another output". Inferred types follow the values of each file, `10` is
`INT` and `10.5` is `DOUBLE`, so a dataset that grows needs a declared `schema`. Spark output is
not a general atomic transaction: disk/network failure during the write can leave partial output.
What an interrupted write leaves is no dataset to keep: with `mode=ignore` a destination that holds no
data file, or still Spark's `_temporary` directory, fails with "requirement failed: Output exists but
is not complete: <output>; remove it or use mode=overwrite" instead of being reported as skipped. With
`mode=append`, `_temporary` fails with "requirement failed: Output holds what an interrupted write
left: <output>/_temporary; remove it before you append", because the next write would publish the rows
in it as well.
Keep the source and retry to recover; storage-specific atomic publication needs a separate design.

`row-count` accepts `input`, `inputFormat` (default parquet), optional `schema`, and optional
`expectedRows`. `inputFormat` is trimmed; a blank value fails with "requirement failed: inputFormat
must not be blank", and the `inputFormat` metric reports the trimmed value in its original case.
`expectedRows` must be a 64-bit integer >= 0: a blank, malformed or negative value fails before
Spark starts with "expectedRows must be a 64-bit integer >= 0", and a count mismatch fails the job
with "requirement failed: Expected <n> rows but found <m>". `csv` and `json`, in any case, are read
in FAILFAST mode and counted over complete records, so column pruning cannot bypass parser or type
validation; CSV counts share the CSV options above, `encoding` and its strict decoding check
included, and do not infer types by default. JSON holds one object, or one array of objects, per
line. Spark drops what follows on the same line, so two files joined without a line break would count
one record too few; such a line fails with "requirement failed: input has text behind a JSON value:
<n> line(s), the first in <file>; write one value per line". A JSON file without any text holds no
records and counts 0. Other formats (parquet, orc, ...) use Spark's reader
defaults. Airflow passes the conversion count into `expectedRows` automatically. `row-count` is not
confined by `DATACRAFT_DATA_ROOT`.

## Data root (`DATACRAFT_DATA_ROOT`)

`DATACRAFT_DATA_ROOT` confines job paths. The value is trimmed and read when the job catalog is
built (process start for the CLI and `serve-api`); unset or blank means unconfined, which suits
local CLI use.

- `csv-to-parquet`: the root must be absolute ("requirement failed: DATACRAFT_DATA_ROOT must be an
  absolute path"). `input`, then `output`, must lie strictly inside it on the same file system after
  `..` resolution and, for local paths, symbolic-link resolution; the root itself is not inside.
  Otherwise the job fails with "requirement failed: input must be inside the configured data root"
  (or `output`). The check covers the input path itself, not symbolic links that Spark follows
  inside an input directory.
- `csv-profile`, `csv-quality` and `file-checksum`: see [Plain-JVM small-file jobs](#plain-jvm-small-file-jobs).
- `row-count`, `spark-version`, `echo` and `noop` are not confined.

Overwrite, the default mode, recursively deletes the target before writing, so anyone who can
trigger `csv-to-parquet`, including through the Airflow DAGs, can replace or delete data inside the
root.

- The `datacraft/jvm` image sets `DATACRAFT_DATA_ROOT=/opt/datacraft/data` but does not create that
  directory, so the file jobs of a bare `docker run` of the API fail closed ("DATACRAFT_DATA_ROOT
  must name an existing directory") until a volume is mounted there.
- Compose and Swarm set `DATACRAFT_DATA_ROOT=/opt/datacraft/data` under `environment:` for every
  Airflow container and for `datacraft-api`. That overrides `env_file`, so a value in `.env` is
  ignored; change the stack files and the volume mount together. `datacraft-api` mounts the
  `datacraft-data` volume there read-only.
- `serve-api` refuses to start (exit 2, one stderr line) on a non-loopback `--host` unless both
  this variable and `DATACRAFT_API_TOKEN` are set and not blank. The line names what is missing;
  for `--host 0.0.0.0` with neither it is "serve-api refuses --host 0.0.0.0 without
  DATACRAFT_API_TOKEN and DATACRAFT_DATA_ROOT: off loopback, callers must present a token and file
  jobs must be confined to a data root. Bind 127.0.0.1 or set them." (with one variable missing:
  "... without DATACRAFT_DATA_ROOT: ... or set it."). When it cannot open its socket (the port is
  in use, or the host cannot be bound) it exits 1 with "serve-api cannot listen on <host>:<port>:
  <cause>".
- Airflow checks the trigger-conf paths `input`/`output` of `datacraft_spark_etl` and
  `local_path`/`output` of `datacraft_sftp_ingest` against the same root (default
  `$DATACRAFT_HOME/data`) when a run is created. A path must be absolute with at least one segment
  below the root, and must not contain `.` or `..` segments, NUL, CR, LF or any of `{}[]*?\`, or end
  in a space or a C0 control character (U+0000 to U+001F); anything else, including `hdfs://` and
  `s3a://` paths, is a `ParamValidationError`. The root itself must be an absolute directory other
  than `/` that does not start with `//`, carry surrounding whitespace or contain any of those
  characters; duplicate and trailing slashes are collapsed. Otherwise all three DAGs fail to import.
- The SFTP download adds a worker-side guard after template rendering and before the provider
  connects, creates directories or writes. `local_filepath` must be one absolute path beneath
  the configured root; the root must resolve to an existing directory, and the destination,
  including existing parent and file symbolic links, must resolve strictly inside that real root.
  Missing destination directories are allowed. On success the provider uses the resolved path;
  an unsafe or unresolvable destination raises `AirflowFailException` without retrying. The data
  root and its parents must be trusted throughout the download: this pathname check does not
  prevent a hostile local process from changing directories between validation and open.

## Plain-JVM small-file jobs

`csv-profile`, `csv-quality` and `file-checksum` (module `datacraft-jobs`) run with plain
`java -jar datacraft-cli.jar`, in the `datacraft/jvm` image, and through
`POST /jobs/<name>/runs?input=...`.

Rules for these jobs:

- `input` is required and trimmed; it is a local file path, not a URI. A missing or blank value
  fails with "Missing required parameter: input", a missing file with "Input file does not exist:
  <input>", and a directory or other non-regular file with "Input is not a regular file: <input>".
  A value the platform cannot parse as a path fails with "input is not a valid path: <reason>": a
  NUL character anywhere, and on Windows also characters such as `<`, `>`, `"`, `|`, `?` and `*`.
- Parameter names are case-sensitive: a case variant of a documented name fails, for example
  "Unknown parameter expectedrows; did you mean expectedRows?", and so does the name with
  whitespace around it. Other unknown keys are ignored.
  Messages for malformed or out-of-range `header`, `delimiter`, `expectedRows`, `maxBytes`,
  `expectedSha256`, `minRows`, `maxBlankCells` and `maxDuplicateRows` values name the key but never echo the rejected value.
- A quality-gate mismatch (`expectedRows`, `expectedSha256` or a `csv-quality` threshold) returns FAILED and keeps the metrics.
- When `DATACRAFT_DATA_ROOT` is set, it must be an absolute path to an existing directory; otherwise
  the run fails with "DATACRAFT_DATA_ROOT must be an absolute path", "DATACRAFT_DATA_ROOT must name
  an existing directory" or "DATACRAFT_DATA_ROOT is not a valid path", and the directory is never
  created. The root is validated when a job runs, so a bad value does not stop `list-jobs`, `echo`
  or `serve-api`. The input, made absolute (a relative path resolves against the working directory)
  and normalised, must lie strictly inside the root: the root itself, `..` escapes and prefix
  siblings fail with "input must be inside the configured data root". This comparison is lexical,
  so spell inputs the way the root is spelled (a Windows 8.3 short name does not match the long
  name). The file is then read only through `LocalStorageService`, rooted at the root's real path:
  the configured root may itself be a symbolic link, but a symbolic link below it fails with
  "Storage path must not traverse symbolic links: <path>", and a junction or mount point below it
  whose target lies outside the root fails with "Storage path must not leave the root through a
  link or junction: <path>" (see [IO boundaries](#io-boundaries)).
- Source files must not change while a job reads them. Each CSV job computes every metric from one
  read; `file-checksum` reads the size and then streams the hash.

`csv-profile` profiles a small UTF-8 CSV file in memory:

| Parameter | Default | Rule |
| --- | --- | --- |
| `input` | required | Path of the file to profile |
| `header` | `true` | `true`/`false` in any case, surrounding spaces allowed; else "header must be true or false" |
| `delimiter` | `,` | Exactly one character other than `"`, CR, LF or NUL, not trimmed (TAB works); else "delimiter must be exactly one character other than a quote, newline or NUL". Multi-character delimiters are Spark-only |
| `expectedRows` | none | 64-bit integer >= 0, else "expectedRows must be a 64-bit integer >= 0"; a different count fails with "Expected <n> rows but found <m>" |
| `maxBytes` | 67108864 (64 MiB) | Integer from 1 to 1073741819, else "maxBytes must be an integer from 1 to 1073741819". The ceiling is half the largest Java array: the decoded text of a larger file may not fit one String, whatever the heap |

Metrics: `rows` (data records, excluding the header when `header=true`), `columns` (fields in the
first record), `bytes` (file size, including any BOM), `sha256` (lower-case hex of the profiled
bytes) and `durationMillis`. The success message is "<rows> rows, <columns> columns in <input>".

- The file must be valid UTF-8 ("Input <input> is not valid UTF-8 at byte offset <n>"); a leading
  BOM is ignored. Records follow [`CsvFiles`](#csvfiles): RFC 4180 quoting (quoted fields may
  contain delimiters, doubled quotes and line breaks), LF, CRLF or CR record terminators, and
  malformed quoting fails with the `CsvFiles` message, e.g. "Unterminated quoted CSV field.".
- Every record must have as many fields as record 1, e.g. "CSV record 3 has 1 field but the header
  has 2 fields" (with `header=false`: "... but record 1 has 2 fields"). Record numbers are 1-based,
  count the header, and follow records rather than lines when a quoted field spans lines.
- A blank line is a record with one empty field, so it fails a multi-column file. Spark's CSV
  reader skips blank lines, so `row-count` can report a different count for such a file.
- An empty file (0 bytes or only a BOM) gives 0 rows and 0 columns; a header-only file gives 0
  rows and the header's field count as columns.
- A file above `maxBytes` fails before it is read: "Input <input> is <size> bytes, above
  maxBytes=<n>; csv-profile loads the whole file into memory, so use the Spark row-count job
  (inputFormat=csv) for larger files". The size is checked again after the read, so a file that
  grew in between is still refused, but only once it has been loaded: the limit does not bound
  the memory a file takes that is replaced by a larger one during the run. The job also fails when
  a conservative heap estimate exceeds
  a quarter of the JVM's maximum heap: before reading when three times the file size does, and
  before parsing when the estimate for the parsed records does. Parsed records take about six times
  the file size for typical data and far more for very short fields or blank lines. The estimate
  counts a record for every LF, CR or CRLF and a field for every delimiter, inside quotes too, so
  the same data is costed alike whichever line ending it uses. It bounds what the loaded text and
  its parsed records hold, not every transient copy made while decoding and parsing; the quarter
  of the heap leaves room for those. The message is
  "Input <input> needs up to <n> MiB of heap to profile, above the csv-profile budget of <m> MiB (a
  quarter of the maximum heap); use the Spark row-count job (inputFormat=csv) or give the JVM more
  heap".
- The budget is for one run, so a JVM loads one file at a time. Concurrent runs, which the HTTP API
  allows, wait their turn instead of each taking a quarter of the heap; a run interrupted while it
  waits fails with "Interrupted while waiting for another csv-profile run to finish.".

`csv-quality` checks a small CSV against explicit quality thresholds. It shares `csv-profile`'s
`input`, `header`, `delimiter` and `maxBytes` defaults and validation, strict UTF-8 decoding,
CSV record-shape rules, data-root confinement and single-snapshot metrics. It adds:

| Parameter | Default | Rule |
| --- | --- | --- |
| `minRows` | `1` | 64-bit integer >= 0; data-row count must be at least this value |
| `maxBlankCells` | `0` | 64-bit integer >= 0; blank-cell count must not exceed this value |
| `maxDuplicateRows` | `0` | 64-bit integer >= 0; duplicate-row count must not exceed this value |

Metrics are `rows`, `columns`, `blankCells`, `blankRows`, `duplicateRows`, `bytes`, `sha256` and
the engine's `durationMillis`. The header is excluded from every quality count. A blank cell is
one for which Java `String.isBlank()` is true; a blank row has only blank cells. Duplicate rows
compare every parsed field exactly, without trimming or case folding. Only appearances after
the first are counted, so three identical data records contribute two duplicates. Quoting is
CSV syntax: `a` and `"a"` are the same parsed value. No field values are returned in the metrics.

All violated thresholds are reported together in parameter order, while retaining the complete
metrics: "CSV quality failed: rows=<n> is below minRows=<m>; blankCells=<n> exceeds maxBlankCells=<m>;
duplicateRows=<n> exceeds maxDuplicateRows=<m>" (only violated clauses are present). Success is
"CSV quality passed: <n> rows, <b> blank cells, <d> duplicate rows". Empty input fails the default
`minRows=1`; `minRows=0` permits it. Invalid encoding, malformed CSV or an unreadable file fails
before a complete quality report exists. A valid report that exceeds a threshold follows the
ordinary FAILED/CLI exit 1/HTTP 500 contract and does not write or alter the input.

The duplicate index adds a conservative 96-byte budget per potential record to the shared CSV
heap estimate, still bounded by one quarter of the JVM's maximum heap. Both CSV jobs hold the
same JVM-wide lock through reading and analysis, so profile and quality requests cannot each
claim that budget simultaneously. This is a small-file quality gate, not a distributed validator,
schema checker or row-repair operation. A walkthrough is in
[CSV quality checks](../docs/guides/csv-quality.md).

`file-checksum` streams any regular file, text or binary and of any size, through SHA-256 with a
bounded buffer. Parameters: `input` and optional `expectedSha256` (64 hexadecimal characters in any
case, surrounding whitespace trimmed; else "expectedSha256 must be 64 hexadecimal characters"). A
mismatch fails with "Expected SHA-256 <expected, lower-case> but found <actual>". Metrics: `bytes`,
`sha256` (lower-case hex) and `durationMillis`. The success message is "SHA-256 <sha256> for
<bytes> bytes in <input>".

### CsvFiles

`CsvFiles` (`datacraft-io`) is a dependency-free CSV reader/writer for small files, using RFC 4180
quoting. It loads the entire file in memory; use Spark for larger inputs. SHA-256 file hashing in
`LocalFiles` streams through a bounded buffer instead.

- The reader accepts CRLF, LF or CR record terminators and skips a leading BOM. It preserves quoted
  empty records, delimiters, doubled quotes and embedded line breaks, and rejects malformed quoting
  ("Unexpected quote at CSV offset <n>", "Unexpected character after closing CSV quote at offset
  <n>", "Unterminated quoted CSV field.") rather than silently changing data. A CSV offset counts
  UTF-16 code units from the start of the decoded text, a leading BOM included, starting at 0. It
  is not a byte offset: the "not valid UTF-8 at byte offset <n>" message of `csv-profile` counts
  bytes of the file.
- The writer ends every record with LF on every OS, not the RFC 4180 CRLF. It quotes a field that
  contains the delimiter, a quote, CR or LF or that starts with U+FEFF; writes a record made of one
  empty or `null` field as `""`, so it is not a blank line that Spark or Python readers drop; and
  rejects a row with no fields ("A CSV row must contain at least one field.").
- The delimiter must not be a double quote, CR, LF or NUL.

## IO boundaries

`LocalStorageService` accepts only relative paths under its root. It refuses a path that escapes
the root after normalisation, a path that traverses a symbolic link, and a path in which an existing
component's real location is outside the root, such as a Windows directory junction or volume mount
point; a junction whose target stays inside the root is allowed. The root itself (`""`, `.`,
`a/..`) is valid only as a listing directory: file operations on it throw
`IllegalArgumentException`, and `exists` returns true for it. Listings omit symbolic links,
including links to files inside the root. Recursive listings skip reparse-point directories
(junctions, including those whose target is gone, and mount points) and directories whose real
location is outside the root. Any other operation on a path through an existing component whose real
location cannot be resolved, such as a junction whose target was deleted, fails with
`DataCraftException`. `LocalStorageService.at` creates a missing root, and the root must not itself
be a symbolic link. This is an application guard, not an OS sandbox: hard links, Windows reserved
device names such as `NUL`, and concurrent hostile filesystem changes are not detected. Protect the
root with filesystem permissions.

The generic `LocalFiles` helper has no root restriction. `LocalFiles.deleteRecursively` removes
symbolic links and Windows junctions, including dangling ones and a start path that is itself a
link, without deleting their targets. Any other non-empty Windows reparse-point directory makes it
fail with `DataCraftException` instead of descending into it, and traversal errors also surface as
`DataCraftException`.

SFTP:

- Remote paths of `RemoteFileTransfer` and `SftpClient` are literal. `*`, `?` and `\` are escaped
  before they reach JSch, so every operation addresses exactly the named entry, never a pattern
  match.
- `download(remote, Path)` streams into a dot-prefixed sibling `.<name>.<uuid>.part`, with at most
  the first 32 characters of the name so that every name the file system accepts for the target
  also fits the partial file (hidden on POSIX, an ordinary visible file on Windows while the transfer runs) and atomically moves it onto
  the target only after the transfer completes, creating parent directories as needed. A failure
  leaves an existing target unchanged and no partial file behind. Because the target is replaced by
  a new file, it gets default permissions and ownership, hard links to the old file keep the old
  content, and a symbolic link at the target is replaced rather than written through. A target that
  is an existing directory is rejected.
- `upload(Path, remote)` streams the local file to a remote file path; uploading onto an existing
  remote directory fails. Unlike a download, an upload writes in place: one that fails leaves a
  truncated or partial file under the remote name, also where a complete file was before. Upload
  under another name and `rename` it when readers must never see a partial file.
- `list(dir)` returns the sorted names of regular files. Links are followed: links to files are
  included, links to directories and dangling links are not. FIFOs, sockets and devices are
  excluded; entries whose type the server does not report are kept. An empty `dir` is the
  directory the session starts in. A path that is not a directory fails with "SFTP path is not a
  directory: <dir>" instead of answering with that one file. Each name is one path segment as the
  server spells it; a listing with an empty name or one containing `/` or NUL fails. A name may
  contain a backslash, which is an ordinary character on a POSIX server and a separator on
  Windows: check names before resolving them against a local directory there.
- `makeDirectories(dir)` creates the missing directories of the path and accepts the ones that
  exist; a component that exists as something else fails with "SFTP path exists and is not a
  directory: <path>".
- A client serves one call at a time and is not safe for use by several threads. After a transfer
  that failed, the next call opens a new channel on the same session: JSch requests the blocks of
  a transfer ahead of reading the answers, and on the old channel the answers still under way
  would be taken for the answers to later calls.
- `SftpClient.connect(config)` uses `~/.ssh/known_hosts`; the overload accepting a `Path` uses an
  explicit trusted-host file. Strict host-key checking stays on unless the `SftpConfig` disables it
  (`strictHostKeyChecking=false` for `fromProperties`). The timeout is 1..2147483647 milliseconds.
  It bounds the TCP connect, each step of the SSH handshake and the opening of the channel.
  Afterwards it is the longest the connection may stay silent: JSch then sends a keepalive, and
  when a second interval brings no data either it closes the session, which fails the call in
  progress. A server that keeps answering keepalives without ever answering the request is not
  detected, so bound such a call from outside, as the Airflow task timeout does. Failed channel
  setup closes its session; config string representations redact passwords.
  `SftpConfig.fromProperties` trims `host` and `username` and keeps `password` verbatim. Configure
  host trust before use.
- The Airflow SFTP connection uses its own provider-managed credentials and trust settings. The
  `datacraft_sftp_ingest` download fails without retry unless the `datacraft_sftp` connection
  verifies the server key: a `host_key` extra, or `"no_host_key_check": false` with a known_hosts
  file for the Airflow user, and `allow_host_key_change` not enabled. Its rendered local destination
  must also pass the worker-side [data-root guard](#data-root-datacraft_data_root) before connection
  or file creation; the SFTP account separately bounds the remote path. The file is written as
  `.<name>.part` beside its destination and takes its name only when the size and the time of the
  remote file are the same after the download as before and every byte has arrived. Otherwise the task
  fails with "<remote path> changed while it was downloaded" and is retried; the earlier file stays.

## HTTP status contract

| Request | Response |
| --- | --- |
| `GET` or `HEAD /health` | 200 `{"status":"UP","service":"datacraft-api"}` |
| `GET` or `HEAD /status` | 200 `{"status":"UP","service":"datacraft-api","version":...,"startedAt":...,"uptimeMillis":...,"jobs":...,"maxConcurrentRuns":...,"runs":{"active","started","succeeded","failed","rejected"},"activeRuns":[{"job","startedAt","elapsedMillis"}]}`; the version is the product version, `startedAt` an ISO-8601 instant, the counters count since the server started |
| `GET` or `HEAD /jobs` | 200 `{"jobs":[{"name":...,"description":...}]}` |
| `POST /jobs/{name}/runs`, job succeeded | 200 with the result `{"jobName","status","message","metrics"}` |
| `POST /jobs/{name}/runs`, job failed | 500 with the same result body, including parameter rejections such as "Missing required parameter: input" and a missing Spark runtime |
| Any request under `/jobs` or `/status` without the configured token | 401 `{"error":"unauthorized"}` with `WWW-Authenticate: Bearer realm="datacraft-api"` |
| Run request while `--max-concurrent-runs` runs are in progress, or while the server is closing | 503 `{"error":"busy"}` with `Retry-After: 1`; nothing runs |
| Malformed run request | 400 `{"error":"invalid_request"}`: a missing, blank or nested job path, an unknown `lifecycle`, percent-encoded bytes that are not valid UTF-8, or raw non-ASCII bytes in the run path or query |
| Run request with an `Origin` header | 403 `{"error":"cross_origin_forbidden"}`, whatever the value (`null` included) |
| Run request with a body longer than 64 KiB | 413 `{"error":"request_too_large"}`; nothing runs |
| Unknown job | 404 `{"error":"unknown_job"}` |
| Unknown route, e.g. `/`, `/healthz`, `/api/...` | 404 `{"error":"not_found"}` |
| Other method | 405 `{"error":"method_not_allowed"}` with `Allow: GET, HEAD` (`/health`, `/status`, `/jobs`) or `Allow: POST` (runs) |
| Unexpected handler failure | 500 `{"error":"internal_error"}`; a `RuntimeException` is logged at `ERROR` as "Request <METHOD> <raw path> failed" |

A run request is checked in this order: token (401), method (405), `Origin` (403), job path, query
and `lifecycle` (400), job lookup (404), body (413), free capacity (503), then the run (200 or
500). A 400 body
does not say which check failed. `HEAD` returns the status and headers of the matching `GET`,
including its `Content-Length`, without a body. Every exchange is closed; when a handler fails, the
request still gets the JSON 500 unless the response had already started or the client is gone.

Authentication. `serve-api` reads the bearer token from `DATACRAFT_API_TOKEN` (trimmed; unset or
blank means none). A token is 32 to 512 characters from `A-Z a-z 0-9 - . _ ~ + /`, optionally
followed by `=` padding, the token syntax of RFC 6750; any other value stops `serve-api` (exit 2)
with "Invalid DATACRAFT_API_TOKEN: API token must be 32 to 512 characters from A-Z a-z 0-9 - . _ ~
+ / with optional trailing =.", which does not repeat the value. With a token configured:

- Every request under `/jobs`, whatever its method or path, must carry exactly one `Authorization`
  header of the form `Bearer <token>`. The scheme is matched without regard to case and may be
  followed by several spaces. A missing header, another scheme, a wrong token and a repeated header
  all get the same 401, before anything else about the request is examined, so a caller without
  the token learns nothing about jobs, methods or parameters. The server routes by string prefix,
  so a path that merely begins with `/jobs`, such as `/jobsx`, is treated the same way: 401
  without the token, 404 `not_found` with it.
- `/status` needs the token too, before its path and method are checked: it names how many jobs
  the catalogue has and how busy the server is. Its `activeRuns` list job names and start times
  only, never parameters, which may hold paths. A run is counted as started when it takes its place,
  as succeeded or failed when its job returns (a thrown `Error` counts as failed), and as rejected
  when it gets the 503. The list and counters describe one instant. `runs.active` equals the
  length of `activeRuns`, and `started = active + succeeded + failed`. Rejected requests are
  counted separately. Elapsed times and uptime cannot be negative.
- `/health` and unknown routes outside `/jobs` and `/status` need no token: health checks carry
  none.
- The server compares SHA-256 digests of the presented and the configured token, so the comparison
  takes the same time whatever was presented, and it keeps the digest rather than the token.
  Neither is logged; `EngineHttpServerConfig.toString()` prints `<redacted>`.

Without a token the API is open, which `serve-api` allows on loopback only.

Request arrival. A run takes its parameters from the query; a body sent with it is read and thrown
away, up to 64 KiB, before the run takes a place, so a caller that sends slowly occupies none.
`serve-api` gives every request 30 seconds to arrive in full, headers and body, and then closes the
connection without an answer. A run may take as long as it needs, because the limit ends when the
request has arrived. `-Dsun.net.httpserver.maxReqTime=<seconds>` in `JAVA_TOOL_OPTIONS` overrides
the limit.

Concurrency. At most `--max-concurrent-runs` runs (default 4, at least 1) are in progress at one
time. A further run request is not queued: it gets 503 at once and nothing runs. The same answer
goes to a run requested while the server is closing: the JDK server still reads requests from
the connections it already has during its 8 s grace period, and a run started then would be cut
off. A run occupies
its place from the capacity check until its job returns, whether it succeeds, fails or throws, so
runs that wait inside a job (a Spark job for the session, `csv-profile` for its turn) count too
and the number of waiting requests stays bounded. `GET /jobs`, `/status`, `/health` and requests
rejected before the capacity check take no place.

Each run has a platform thread of its own, while requests are read and answered on virtual threads.
A run that only computes therefore never keeps `/health` or `/status` from answering, however few
processors the container has. A run whose request is interrupted because the server closes is
interrupted too.

Query keys and values must be percent-encoded UTF-8; `+` in the query decodes to a space. For
example, against the port that Compose publishes on loopback:

```bash
curl -X POST -G -H "Authorization: Bearer $DATACRAFT_API_TOKEN" \
  --data-urlencode 'input=/opt/datacraft/data/résumé.csv' \
  http://127.0.0.1:8088/jobs/csv-profile/runs
```

A key given more than once keeps its last value, a pair with a blank key is ignored, and a key
without `=` gets the empty string. `lifecycle` is the request's own parameter, so a job parameter
of that name cannot be sent over HTTP.

Run paths are decoded strictly from the raw URI exactly once and keep `+` as a literal character,
unlike query components. Invalid UTF-8, including truncated, overlong and surrogate sequences, gets
400 `invalid_request` before job lookup or execution; it must not become U+FFFD and select a different
registered job. Valid Unicode names, including an explicitly encoded U+FFFD, remain valid; `%2520`
decodes to the literal text `%20`, not a space. JSON escaping is shared with the CLI. The JDK server
itself refuses request targets that `java.net.URI` cannot parse, such as a malformed percent-escape
or raw bytes 0x80-0xA0 (present in unencoded UTF-8 for `€`, `日` or `à`), with its plain HTML 400
before any handler runs; other raw non-ASCII bytes reach the handler and get the JSON 400. A request
target that does not start with `/`, such as `OPTIONS *`, matches no route and gets the JDK's own
404 instead of the JSON one.

Binding to loopback does not stop a browser on the same machine, or one reaching the port through
an SSH tunnel, from sending requests; the `Origin` check blocks browser-originated run requests,
including cross-site and DNS-rebinding POSTs, with or without a token, while curl, `java.net.http`,
Airflow and the healthchecks send no `Origin`. The API speaks plain HTTP, so a token is only as
private as the network it crosses. Compose therefore publishes the API on `127.0.0.1` only:
[`deployment_env.py`](../deploy/scripts/deployment_env.py) `check` rejects a `datacraft-api` port
on any host address other than `127.0.0.1` or `::1`, any non-tmpfs `datacraft-api` volume that is
not read-only, and a `DATACRAFT_API_TOKEN` that is missing, a placeholder, outside the token syntax
or equal to one of the database and Airflow secrets. Swarm leaves the API on the overlay network,
and `serve-api` needs the token and `DATACRAFT_DATA_ROOT` off loopback. Both stacks hand the token
to `datacraft-api` from `.env`; the Airflow containers read the same file and can see it, which is
within the trust the stacks already place in them. Put a gateway that terminates TLS in front
before exposing the API beyond the host.

## Where the contracts are tested

The JVM tests run in the build of the module they test (`./mvnw verify`); the Airflow suites run
in CI's `airflow` job (see [CI gates](build-and-quality.md#ci-gates)).

| Contract | Tests |
| --- | --- |
| Failure contract, result factories | [`JobExecutionEngineTest`](../tests/jvm/datacraft-engine/java/com/example/datacraft/engine/JobExecutionEngineTest.java), [`JobExecutionResultTest`](../tests/jvm/datacraft-engine/java/com/example/datacraft/engine/JobExecutionResultTest.java), [`JobRegistryTest`](../tests/jvm/datacraft-engine/java/com/example/datacraft/engine/JobRegistryTest.java) |
| CLI exit codes, output, `--config` and master precedence | [`RunnerSpec`](../tests/jvm/datacraft-cli/scala/com/example/datacraft/cli/RunnerSpec.scala), [`CliParserSpec`](../tests/jvm/datacraft-cli/scala/com/example/datacraft/cli/CliParserSpec.scala) |
| Spark job parameters, runtime hint and case variants | [`SparkJobsSpec`](../tests/jvm/datacraft-spark/scala/com/example/datacraft/spark/SparkJobsSpec.scala), [`SparkRuntimeConfigSpec`](../tests/jvm/datacraft-spark/scala/com/example/datacraft/spark/SparkRuntimeConfigSpec.scala), [`CsvReadOptionsSpec`](../tests/jvm/datacraft-spark/scala/com/example/datacraft/spark/CsvReadOptionsSpec.scala) |
| Conversion, write modes and `row-count` on a real SparkSession | [`SparkPipelineSpec`](../tests/jvm/datacraft-spark/scala/com/example/datacraft/spark/SparkPipelineSpec.scala) |
| Overlap guard and Spark data root | [`PathGuardsSpec`](../tests/jvm/datacraft-spark/scala/com/example/datacraft/spark/PathGuardsSpec.scala) |
| Plain-JVM jobs and their data root | [`CsvProfileJobTest`](../tests/jvm/datacraft-jobs/java/com/example/datacraft/jobs/CsvProfileJobTest.java), [`CsvQualityJobTest`](../tests/jvm/datacraft-jobs/java/com/example/datacraft/jobs/CsvQualityJobTest.java), [`FileChecksumJobTest`](../tests/jvm/datacraft-jobs/java/com/example/datacraft/jobs/FileChecksumJobTest.java), [`DataRootConfinementTest`](../tests/jvm/datacraft-jobs/java/com/example/datacraft/jobs/DataRootConfinementTest.java), [`JvmJobsTest`](../tests/jvm/datacraft-jobs/java/com/example/datacraft/jobs/JvmJobsTest.java) |
| `CsvFiles` | [`CsvFilesTest`](../tests/jvm/datacraft-io/java/com/example/datacraft/io/CsvFilesTest.java) |
| IO boundaries | [`StorageServiceTest`](../tests/jvm/datacraft-io/java/com/example/datacraft/io/StorageServiceTest.java), [`LocalFilesTest`](../tests/jvm/datacraft-io/java/com/example/datacraft/io/LocalFilesTest.java) |
| SFTP | [`SftpClientTest`](../tests/jvm/datacraft-io/java/com/example/datacraft/io/SftpClientTest.java) (embedded SFTP server), [`RemoteFileTransferTest`](../tests/jvm/datacraft-io/java/com/example/datacraft/io/RemoteFileTransferTest.java), [`SftpConfigTest`](../tests/jvm/datacraft-io/java/com/example/datacraft/io/SftpConfigTest.java) |
| Request arrival limit and discarded body | [`RequestArrivalTest`](../tests/jvm/datacraft-api/java/com/example/datacraft/api/RequestArrivalTest.java) |
| HTTP status contract, token and run limit | [`EngineHttpServerTest`](../tests/jvm/datacraft-api/java/com/example/datacraft/api/EngineHttpServerTest.java), [`EngineHttpServerConfigTest`](../tests/jvm/datacraft-api/java/com/example/datacraft/api/EngineHttpServerConfigTest.java) |
| Airflow data paths, host-key guard and task wiring | [`tests/orchestration/test_dags.py`](../tests/orchestration/test_dags.py), [`tests/smoke/airflow_runtime_smoke.py`](../tests/smoke/airflow_runtime_smoke.py) |
| API token, port and mount checks of `deployment_env.py` | [`tests/deploy/test_deployment_env.py`](../tests/deploy/test_deployment_env.py) |
| Exit codes and results of the shaded jar | [`cicd/build/smoke-cli-jar.sh`](../cicd/build/smoke-cli-jar.sh) and [`cicd/build/check-cli-exit-codes.sh`](../cicd/build/check-cli-exit-codes.sh), run by the `backend` job of [`test.yml`](../.github/workflows/test.yml) |
