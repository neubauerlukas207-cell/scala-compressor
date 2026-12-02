package compressor

import org.scalacheck.Gen
import org.scalacheck.Prop.forAll

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, InputStream}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

class CompressorSuite extends munit.ScalaCheckSuite:
  private val HeaderSize = 10
  private val BlockHeaderSize = 13
  private val TrailerSize = 13

  private lazy val alice: Array[Byte] = Files.readAllBytes(Path.of("samples/alice.txt"))

  private val randomData: Gen[Array[Byte]] =
    Gen.sized(n => Gen.containerOfN[Array, Byte](n * 40, Gen.choose(Byte.MinValue, Byte.MaxValue)))

  /** Text s opakováním – náhodná slova z malé zásoby. */
  private val textData: Gen[Array[Byte]] =
    val words = Vector("blok", "okno", "kód", "strom", "bit", "délka", " ", " ", "\n", "Huffman")
    Gen.listOf(Gen.oneOf(words)).map(_.mkString.getBytes(StandardCharsets.UTF_8))

  property("roundtrip náhodných dat s náhodnou velikostí bloku a úrovní") {
    forAll(Gen.oneOf(randomData, textData), Gen.choose(1, 5000), Gen.choose(1, 9)) {
      (data, blockSize, level) =>
        val packed = Compressor.compress(data, level, blockSize)
        Compressor.decompress(packed).sameElements(data)
    }
  }

  test("prázdný vstup: jen hlavička a zakončení") {
    val packed = Compressor.compress(Array.emptyByteArray)
    assertEquals(packed.length, HeaderSize + TrailerSize)
    assertEquals(Compressor.decompress(packed).length, 0)
  }

  test("jeden bajt se uloží jako nekomprimovaný blok") {
    val packed = Compressor.compress(Array[Byte](42))
    assertEquals(packed.length, HeaderSize + BlockHeaderSize + 1 + TrailerSize)
    assertEquals(packed(HeaderSize).toInt, 1, "typ bloku = uložený")
    assertEquals(Compressor.decompress(packed).toSeq, Seq[Byte](42))
  }

  test("vysoce opakovaná data se zmenší pod 0,5 %") {
    val data = Array.fill(1 << 20)('a'.toByte)
    val packed = Compressor.compress(data)
    assert(packed.length < data.length / 200, s"${packed.length} B")
    assert(Compressor.decompress(packed).sameElements(data))
  }

  test("opakovaný vzor delší než jeden bajt") {
    val data = ("0123456789abcdef" * 50_000).getBytes(StandardCharsets.US_ASCII)
    val packed = Compressor.compress(data)
    assert(packed.length < data.length / 200, s"${packed.length} B")
    assert(Compressor.decompress(packed).sameElements(data))
  }

  test("náhodná data se nezvětší víc než o režii hlaviček") {
    val data = new Array[Byte](300_000)
    new scala.util.Random(3).nextBytes(data)
    val blockSize = 64 * 1024
    val packed = Compressor.compress(data, 6, blockSize)
    val blocks = (data.length + blockSize - 1) / blockSize
    assertEquals(packed.length, HeaderSize + TrailerSize + blocks * BlockHeaderSize + data.length)
    assert(Compressor.decompress(packed).sameElements(data))
  }

  test("text Alenky v říši divů: lepší než 40 % a vyšší úroveň neprohraje") {
    val level1 = Compressor.compress(alice, 1, Compressor.DefaultBlockSize)
    val level9 = Compressor.compress(alice, 9, Compressor.DefaultBlockSize)
    assert(level9.length < alice.length * 0.40, s"${level9.length} / ${alice.length}")
    assert(
      level9.length <= level1.length,
      s"úroveň 9: ${level9.length}, úroveň 1: ${level1.length}"
    )
    assert(Compressor.decompress(level9).sameElements(alice))
  }

  test("data přes více bloků a statistiky") {
    val data = alice.take(35_000)
    val out = ByteArrayOutputStream()
    val stats = Compressor.compress(ByteArrayInputStream(data), out, 6, 10_000)
    assertEquals(stats.blocks, 4)
    assertEquals(stats.inputBytes, 35_000L)
    assertEquals(stats.outputBytes, out.size.toLong)
    val back = ByteArrayOutputStream()
    val dstats = Compressor.decompress(ByteArrayInputStream(out.toByteArray), back)
    assertEquals(dstats.blocks, 4)
    assertEquals(dstats.outputBytes, 35_000L)
    assert(back.toByteArray.sameElements(data))
  }

  test("vstup čtený po malých kouscích dá stejný výsledek") {
    val data = alice.take(50_000)
    // Proud, který při každém čtení vrátí nejvýš 7 bajtů – jako pomalá síť nebo roura.
    val trickle = new InputStream:
      private val underlying = ByteArrayInputStream(data)
      override def read(): Int = underlying.read()
      override def read(b: Array[Byte], off: Int, len: Int): Int =
        underlying.read(b, off, math.min(len, 7))
    val out = ByteArrayOutputStream()
    Compressor.compress(trickle, out, 6, 16_384)
    assert(out.toByteArray.sameElements(Compressor.compress(data, 6, 16_384)))
  }

  test("neplatná velikost bloku nebo úroveň") {
    intercept[IllegalArgumentException](Compressor.compress(Array[Byte](1), 6, 0))
    intercept[IllegalArgumentException](Compressor.compress(Array[Byte](1), 10, 1024))
  }
