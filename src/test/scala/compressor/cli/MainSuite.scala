package compressor.cli

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, PrintStream}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

class MainSuite extends munit.FunSuite:
  private final case class Result(code: Int, out: Array[Byte], err: String)

  private def cli(args: String*)(stdin: Array[Byte] = Array.emptyByteArray): Result =
    val out = ByteArrayOutputStream()
    val err = ByteArrayOutputStream()
    val code = Main.run(
      args.toList,
      ByteArrayInputStream(stdin),
      PrintStream(out, true, StandardCharsets.UTF_8),
      PrintStream(err, true, StandardCharsets.UTF_8)
    )
    Result(code, out.toByteArray, err.toString(StandardCharsets.UTF_8))

  private val tempDir = FunFixture[Path](
    setup = _ => Files.createTempDirectory("scmp-test"),
    teardown = dir =>
      Files.walk(dir).iterator().asScala.toSeq.reverse.foreach(Files.deleteIfExists)
  )

  private def files(dir: Path): Set[String] =
    Files.list(dir).iterator().asScala.map(_.getFileName.toString).toSet

  private val sample = ("Ahoj, světe! " * 1000).getBytes(StandardCharsets.UTF_8)

  tempDir.test("compress a decompress s výchozími jmény souborů") { dir =>
    val input = dir.resolve("text.txt")
    Files.write(input, sample)

    val c = cli("compress", input.toString)()
    assertEquals(c.code, 0, c.err)
    assert(c.err.contains("text.txt -> "), c.err)
    val packed = dir.resolve("text.txt.scmp")
    assert(Files.size(packed) < sample.length / 10)

    Files.delete(input)
    val d = cli("decompress", packed.toString)()
    assertEquals(d.code, 0, d.err)
    assert(Files.readAllBytes(input).sameElements(sample))
    assertEquals(files(dir), Set("text.txt", "text.txt.scmp"))
  }

  tempDir.test("existující výstup se bez -f nepřepíše") { dir =>
    val input = dir.resolve("a.txt")
    Files.write(input, sample)
    Files.write(dir.resolve("a.txt.scmp"), Array[Byte](1, 2, 3))

    val refused = cli("compress", input.toString)()
    assertEquals(refused.code, 1)
    assert(refused.err.contains("už existuje"), refused.err)
    assertEquals(Files.size(dir.resolve("a.txt.scmp")), 3L)

    val forced = cli("compress", "-f", "-l", "9", "-b", "4K", input.toString)()
    assertEquals(forced.code, 0, forced.err)
    assert(forced.err.contains("bloky"), forced.err) // 13 KB po 4 KiB = 4 bloky
  }

  tempDir.test("poškozený archiv: chyba a žádný napůl zapsaný výstup") { dir =>
    val packed = dir.resolve("x.scmp")
    val good = compressor.Compressor.compress(sample)
    good(good.length / 2) = (good(good.length / 2) ^ 0x55).toByte
    Files.write(packed, good)

    val r = cli("decompress", packed.toString, dir.resolve("x.txt").toString)()
    assertEquals(r.code, 1)
    assert(r.err.startsWith("scmp: chyba: "), r.err)
    assertEquals(files(dir), Set("x.scmp"))
  }

  test("standardní vstup a výstup") {
    val c = cli("compress", "-")(sample)
    assertEquals(c.code, 0, c.err)
    val d = cli("decompress", "-")(c.out)
    assertEquals(d.code, 0, d.err)
    assert(d.out.sameElements(sample))
  }

  test("chyby použití vracejí kód 2 a nápovědu") {
    val cases = Seq(
      Nil,
      List("zip"),
      List("compress"),
      List("compress", "-l", "10", "a"),
      List("compress", "-b", "1"),
      List("compress", "--fast", "a"),
      List("decompress", "a.txt")
    )
    for args <- cases do
      val r = cli(args*)()
      assertEquals(r.code, 2, s"$args: ${r.err}")
      assert(r.err.contains("Použití"), r.err)
  }

  test("neexistující soubor") {
    val r = cli("compress", "neexistuje.txt")()
    assertEquals(r.code, 1)
    assert(r.err.contains("neexistuje"), r.err)
  }

  test("nápověda") {
    val r = cli("--help")()
    assertEquals(r.code, 0)
    assert(new String(r.out, StandardCharsets.UTF_8).startsWith("Použití"))
  }
