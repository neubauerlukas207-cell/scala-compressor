package compressor

import org.scalacheck.Prop.forAll

import java.nio.charset.StandardCharsets

class Crc32Suite extends munit.ScalaCheckSuite:
  test("standardní kontrolní hodnota pro \"123456789\"") {
    assertEquals(Crc32.of("123456789".getBytes(StandardCharsets.US_ASCII)), 0xcbf43926)
  }

  test("prázdná data mají CRC 0") {
    assertEquals(Crc32.of(Array.emptyByteArray), 0)
  }

  test("úsek pole") {
    val data = "xx123456789yy".getBytes(StandardCharsets.US_ASCII)
    assertEquals(Crc32.of(data, 2, 9), 0xcbf43926)
  }

  property("shoduje se s java.util.zip.CRC32") {
    forAll { (data: Array[Byte]) =>
      val reference = java.util.zip.CRC32()
      reference.update(data)
      Crc32.of(data) == reference.getValue.toInt
    }
  }

  property("postupná aktualizace dá stejný výsledek jako jednorázová") {
    forAll { (a: Array[Byte], b: Array[Byte]) =>
      val crc = Crc32()
      crc.update(a)
      crc.update(b)
      crc.value == Crc32.of(a ++ b)
    }
  }
