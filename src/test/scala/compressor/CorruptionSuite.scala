package compressor

import org.scalacheck.Gen
import org.scalacheck.Prop.forAll

import java.nio.charset.StandardCharsets

class CorruptionSuite extends munit.ScalaCheckSuite:
  private val text =
    ("Bezztrátová komprese: LZ77 najde opakování, Huffman zkrátí časté symboly. " * 200)
      .getBytes(StandardCharsets.UTF_8)
  private val packed = Compressor.compress(text, 6, 4096)

  private def corrupted(data: Array[Byte]): String =
    intercept[CorruptedDataException](Compressor.decompress(data)).getMessage

  private def modified(index: Int)(f: Byte => Byte): Array[Byte] =
    val copy = packed.clone()
    copy(index) = f(copy(index))
    copy

  test("chybná hlavička") {
    val message = corrupted("PK\u0003\u0004 tohle je zip".getBytes(StandardCharsets.ISO_8859_1))
    assert(message.contains("nejde o soubor SCMP"), message)
  }

  test("nepodporovaná verze") {
    assertEquals(corrupted(modified(4)(_ => 9)), "nepodporovaná verze formátu 9")
  }

  test("každé zkrácení souboru je čitelná chyba") {
    for length <- 0 until packed.length do
      val message = corrupted(packed.take(length))
      assert(message.nonEmpty, s"délka $length")
    assert(corrupted(packed.take(packed.length - 1)).contains("zkrácený"))
    assert(corrupted(packed.take(20)).contains("zkrácený"))
  }

  test("poškozená data bloku") {
    // Bajt v tabulce délek kódů prvního bloku (hlavička 10 B + hlavička bloku 13 B).
    val message = corrupted(modified(10 + 13 + 40)(b => (b ^ 0x10).toByte))
    assert(message.startsWith("blok č. 1 je poškozený"), message)
  }

  test("nesouhlasné CRC32 bloku") {
    val message = corrupted(modified(10 + 9)(b => (b ^ 0x01).toByte))
    assert(message.contains("nesouhlasí CRC32"), message)
  }

  test("nesouhlasné CRC celého souboru v zakončení") {
    val message = corrupted(modified(packed.length - 1)(b => (b ^ 0xff).toByte))
    assert(message.contains("CRC32 celého souboru"), message)
  }

  test("neznámý typ bloku") {
    assertEquals(corrupted(modified(10)(_ => 7)), "neznámý typ bloku 0x07")
  }

  test("nadbytečná data za koncem") {
    assert(corrupted(packed :+ 0.toByte).contains("za koncem dat"))
  }

  property("libovolné poškození bajtu: buď čitelná chyba, nebo stejná data – nikdy pád") {
    forAll(Gen.choose(0, packed.length - 1), Gen.choose(1, 255)) { (index, mask) =>
      val damaged = modified(index)(b => (b ^ mask).toByte)
      try Compressor.decompress(damaged).sameElements(text)
      catch case _: CorruptedDataException => true
    }
  }

  property("náhodný vstup se nikdy nerozbalí s výjimkou jinou než CorruptedDataException") {
    forAll(Gen.containerOf[Array, Byte](Gen.choose(Byte.MinValue, Byte.MaxValue))) { junk =>
      val data = Compressor.Magic ++ Array[Byte](1, 0, 0, 0, 16, 0) ++ junk
      try
        Compressor.decompress(data)
        true
      catch case _: CorruptedDataException => true
    }
  }
