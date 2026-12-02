package compressor.cli

import compressor.bench.Benchmark
import compressor.{Compressor, CorruptedDataException, Level, Stats}

import java.io.{
  BufferedInputStream,
  BufferedOutputStream,
  IOException,
  InputStream,
  OutputStream,
  PrintStream
}
import java.nio.file.{Files, NoSuchFileException, Path, StandardCopyOption}
import java.util.Locale

/** Příkazová řádka: `scmp compress | decompress | bench`. */
object Main:
  private val Usage =
    """Použití:
      |  scmp compress   [-l 1-9] [-b VELIKOST] [-f] VSTUP [VÝSTUP]
      |  scmp decompress [-f] VSTUP [VÝSTUP]
      |  scmp bench      [-l 1-9] [SOUBOR...]
      |
      |Bezztrátová komprese LZ77 + Huffman ve vlastním formátu .scmp s CRC32.
      |VSTUP nebo VÝSTUP „-“ znamená standardní vstup/výstup.
      |Bez VÝSTUPU: compress přidá .scmp, decompress ho odebere.
      |
      |  -l N         úroveň komprese (výchozí 6)
      |  -b VELIKOST  velikost bloku, např. 256K nebo 4M (výchozí 1M)
      |  -f           přepsat existující výstup
      |""".stripMargin

  private final class UsageError(message: String) extends Exception(message)

  private final case class Options(
      positional: List[String] = Nil,
      level: Int = Level.Default,
      blockSize: Int = Compressor.DefaultBlockSize,
      force: Boolean = false
  )

  def main(args: Array[String]): Unit =
    val code = run(args.toList, System.in, System.out, System.err)
    System.out.flush()
    sys.exit(code)

  /** Celý běh CLI s návratovým kódem: 0 = v pořádku, 1 = chyba dat nebo souboru, 2 = špatné
    * použití.
    */
  def run(args: List[String], stdin: InputStream, stdout: PrintStream, stderr: PrintStream): Int =
    try
      args match
        case ("-h" | "--help") :: _ =>
          stdout.print(Usage)
          0
        case "compress" :: rest   => compress(parse(rest), stdin, stdout, stderr)
        case "decompress" :: rest => decompress(parse(rest), stdin, stdout, stderr)
        case "bench" :: rest      => bench(parse(rest), stdout)
        case Nil                  => throw UsageError("chybí příkaz")
        case command :: _         => throw UsageError(s"neznámý příkaz: $command")
    catch
      case e: UsageError =>
        stderr.println(s"scmp: ${e.getMessage}")
        stderr.print(Usage)
        2
      case e: CorruptedDataException =>
        stderr.println(s"scmp: chyba: ${e.getMessage}")
        1
      case e: NoSuchFileException =>
        stderr.println(s"scmp: soubor neexistuje: ${e.getFile}")
        1
      case e: IOException =>
        stderr.println(s"scmp: chyba při čtení nebo zápisu: ${e.getMessage}")
        1

  private def parse(args: List[String]): Options =
    def loop(rest: List[String], acc: Options): Options = rest match
      case Nil                   => acc.copy(positional = acc.positional.reverse)
      case "-f" :: tail          => loop(tail, acc.copy(force = true))
      case "-l" :: value :: tail =>
        val level = value.toIntOption.filter(l => l >= 1 && l <= 9)
        loop(tail, acc.copy(level = level.getOrElse(throw UsageError(s"neplatná úroveň: $value"))))
      case "-b" :: value :: tail => loop(tail, acc.copy(blockSize = parseSize(value)))
      case ("-l" | "-b") :: Nil  => throw UsageError(s"volba ${rest.head} potřebuje hodnotu")
      case option :: _ if option.startsWith("-") && option != "-" =>
        throw UsageError(s"neznámá volba: $option")
      case arg :: tail => loop(tail, acc.copy(positional = arg :: acc.positional))
    loop(args, Options())

  /** `65536`, `64K`, `4M`; povolený rozsah 1 KiB až 64 MiB. */
  private def parseSize(value: String): Int =
    val (digits, multiplier) = value.toUpperCase(Locale.ROOT).lastOption match
      case Some('K') => (value.dropRight(1), 1L << 10)
      case Some('M') => (value.dropRight(1), 1L << 20)
      case _         => (value, 1L)
    digits.toLongOption.map(_ * multiplier) match
      case Some(size) if size >= 1024 && size <= Compressor.MaxBlockSize => size.toInt
      case _ => throw UsageError(s"neplatná velikost bloku: $value (povoleno 1K až 64M)")

  private def inputOutput(options: Options, defaultOutput: String => String): (String, String) =
    options.positional match
      case input :: Nil           => (input, if input == "-" then "-" else defaultOutput(input))
      case input :: output :: Nil => (input, output)
      case Nil                    => throw UsageError("chybí vstupní soubor")
      case _                      => throw UsageError("příliš mnoho argumentů")

  private def compress(
      options: Options,
      stdin: InputStream,
      stdout: PrintStream,
      stderr: PrintStream
  ): Int =
    val (input, output) = inputOutput(options, _ + ".scmp")
    val start = System.nanoTime()
    val stats = transfer(input, output, options.force, stdin, stdout) { (in, out) =>
      Compressor.compress(in, out, options.level, options.blockSize)
    }
    report(stderr, input, output, stats, start)
    0

  private def decompress(
      options: Options,
      stdin: InputStream,
      stdout: PrintStream,
      stderr: PrintStream
  ): Int =
    val (input, output) = inputOutput(
      options,
      name =>
        if name.endsWith(".scmp") then name.dropRight(5)
        else throw UsageError("vstup nemá příponu .scmp – zadejte výstupní soubor")
    )
    val start = System.nanoTime()
    val stats = transfer(input, output, options.force, stdin, stdout)(Compressor.decompress)
    report(stderr, input, output, stats, start)
    0

  private def bench(options: Options, stdout: PrintStream): Int =
    val files = options.positional.map(name =>
      Benchmark.Input(Path.of(name).getFileName.toString, Files.readAllBytes(Path.of(name)))
    )
    val results = Benchmark.run(files ++ Benchmark.syntheticInputs(), options.level)
    Benchmark.printTable(results, options.level, stdout)
    0

  /** Otevře vstup a výstup a spustí `work`. Do souboru se zapisuje přes dočasný soubor, který se
    * přejmenuje až po úspěchu – poškozený archiv tak nezanechá napůl rozbalený výstup.
    */
  private def transfer(
      input: String,
      output: String,
      force: Boolean,
      stdin: InputStream,
      stdout: PrintStream
  )(
      work: (InputStream, OutputStream) => Stats
  ): Stats =
    val in = if input == "-" then stdin
    else BufferedInputStream(Files.newInputStream(Path.of(input)), 1 << 16)
    try
      if output == "-" then work(in, stdout)
      else
        val target = Path.of(output).toAbsolutePath
        if Files.exists(target) && !force then
          throw IOException(s"výstup $output už existuje (přepsat: -f)")
        val tmp = Files.createTempFile(target.getParent, target.getFileName.toString, ".part")
        try
          val out = BufferedOutputStream(Files.newOutputStream(tmp), 1 << 16)
          val stats =
            try work(in, out)
            finally out.close()
          Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
          stats
        finally Files.deleteIfExists(tmp)
    finally if input != "-" then in.close()

  private def report(
      stderr: PrintStream,
      input: String,
      output: String,
      stats: Stats,
      start: Long
  ): Unit =
    val seconds = (System.nanoTime() - start) / 1e9
    val ratio = if stats.inputBytes == 0 then 0.0 else 100.0 * stats.outputBytes / stats.inputBytes
    val blocks = stats.blocks match
      case 1                     => "1 blok"
      case n if n >= 2 && n <= 4 => s"$n bloky"
      case n                     => s"$n bloků"
    stderr.println(
      "%s -> %s: %d B -> %d B (%.1f %%), %s, %.2f s".formatLocal(
        Locale.ROOT,
        input,
        output,
        stats.inputBytes,
        stats.outputBytes,
        ratio,
        blocks,
        seconds
      )
    )
