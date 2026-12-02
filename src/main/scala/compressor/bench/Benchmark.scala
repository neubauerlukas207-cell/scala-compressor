package compressor.bench

import compressor.Compressor

import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.{Deflater, Inflater}
import scala.util.Random

/** Porovnání s `java.util.zip` (Deflater, tedy zlib) na stejných datech: poměr komprese a
  * propustnost komprese i dekomprese. Výsledek vypíše jako tabulku v Markdownu.
  */
object Benchmark:
  final case class Input(name: String, data: Array[Byte])

  final case class Result(
      name: String,
      size: Int,
      scmpSize: Int,
      zipSize: Int,
      scmpCompress: Double,
      zipCompress: Double,
      scmpDecompress: Double,
      zipDecompress: Double
  )

  /** Uměle vygenerovaná data se známou strukturou (deterministicky, pevné semínko). */
  def syntheticInputs(): Seq[Input] =
    Seq(Input("log.txt (generovaný)", logLines(2 << 20)), Input("random.bin", randomBytes(1 << 20)))

  private def logLines(targetSize: Int): Array[Byte] =
    val rnd = new Random(42)
    val levels = Vector("INFO ", "INFO ", "INFO ", "DEBUG", "WARN ", "ERROR")
    val paths = Vector("/api/orders", "/api/users", "/api/products", "/health", "/login")
    val sb = new StringBuilder()
    var second = 0
    while sb.length < targetSize do
      second += rnd.nextInt(3)
      val path = paths(rnd.nextInt(paths.size))
      val status = if rnd.nextInt(20) == 0 then 500 else if rnd.nextInt(10) == 0 then 404 else 200
      sb.append(
        f"2026-11-30T${second / 3600 % 24}%02d:${second / 60 % 60}%02d:${second % 60}%02dZ "
      )
      sb.append(levels(rnd.nextInt(levels.size)))
        .append(" [worker-")
        .append(rnd.nextInt(8))
        .append("] ")
      sb.append(if rnd.nextBoolean() then "GET " else "POST ").append(path)
      if path != "/health" then sb.append('/').append(rnd.nextInt(5000))
      sb.append(' ').append(status).append(' ').append(rnd.nextInt(400)).append("ms user=u")
      sb.append(rnd.nextInt(2000)).append('\n')
    sb.toString.getBytes(StandardCharsets.UTF_8)

  private def randomBytes(n: Int): Array[Byte] =
    val data = new Array[Byte](n)
    new Random(7).nextBytes(data)
    data

  /** Výsledky se sčítají sem, aby JIT měřený kód nevyhodil jako zbytečný. */
  @volatile var blackhole: Long = 0

  def run(inputs: Seq[Input], level: Int): Seq[Result] = inputs.map(measure(_, level))

  private def measure(input: Input, level: Int): Result =
    val data = input.data
    val scmp = Compressor.compress(data, level, Compressor.DefaultBlockSize)
    val zip = deflate(data, level)
    require(
      java.util.Arrays.equals(Compressor.decompress(scmp), data),
      s"roundtrip failed for ${input.name}"
    )
    require(java.util.Arrays.equals(inflate(zip, data.length), data), "zip roundtrip failed")
    Result(
      input.name,
      data.length,
      scmp.length,
      zip.length,
      throughput(data.length)(Compressor.compress(data, level, Compressor.DefaultBlockSize)),
      throughput(data.length)(deflate(data, level)),
      throughput(data.length)(Compressor.decompress(scmp)),
      throughput(data.length)(inflate(zip, data.length))
    )

  private def deflate(data: Array[Byte], level: Int): Array[Byte] =
    val deflater = Deflater(level)
    try
      deflater.setInput(data)
      deflater.finish()
      val out = java.io.ByteArrayOutputStream(data.length / 2 + 64)
      val buf = new Array[Byte](1 << 16)
      while !deflater.finished() do out.write(buf, 0, deflater.deflate(buf))
      out.toByteArray
    finally deflater.end()

  private def inflate(data: Array[Byte], size: Int): Array[Byte] =
    val inflater = Inflater()
    try
      inflater.setInput(data)
      val out = new Array[Byte](size)
      var n = 0
      while !inflater.finished() do n += inflater.inflate(out, n, size - n)
      out
    finally inflater.end()

  /** MB/s: dvě zahřívací kola, pak nejlepší čas z měření trvajících dohromady aspoň ~0,5 s. */
  private def throughput(bytes: Int)(work: => Array[Byte]): Double =
    blackhole += work.length
    blackhole += work.length
    var best = Long.MaxValue
    var spent = 0L
    var runs = 0
    while runs < 3 || (spent < 500_000_000L && runs < 50) do
      val start = System.nanoTime()
      blackhole += work.length
      val time = System.nanoTime() - start
      best = math.min(best, time)
      spent += time
      runs += 1
    bytes / 1e6 / (best / 1e9)

  def printTable(results: Seq[Result], level: Int, out: PrintStream): Unit =
    def pct(part: Int, whole: Int) = "%.1f %%".formatLocal(Locale.ROOT, 100.0 * part / whole)
    def mbs(v: Double) = "%.0f".formatLocal(Locale.ROOT, v)
    out.println(s"Úroveň $level (scmp) vs. java.util.zip.Deflater úroveň $level, blok 1 MiB.")
    out.println()
    out.println(
      "| Soubor | Velikost | scmp | zip | komprese scmp | komprese zip | dekomprese scmp | dekomprese zip |"
    )
    out.println("|---|---:|---:|---:|---:|---:|---:|---:|")
    for r <- results do
      out.println(
        s"| ${r.name} | ${r.size / 1024} KiB | ${pct(r.scmpSize, r.size)} | ${pct(r.zipSize, r.size)} | " +
          s"${mbs(r.scmpCompress)} MB/s | ${mbs(r.zipCompress)} MB/s | " +
          s"${mbs(r.scmpDecompress)} MB/s | ${mbs(r.zipDecompress)} MB/s |"
      )
