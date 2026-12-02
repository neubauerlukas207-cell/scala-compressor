package compressor

import org.scalacheck.Prop.forAll
import org.scalacheck.Gen

import java.nio.charset.StandardCharsets
import scala.collection.mutable.ArrayBuffer

class Lz77Suite extends munit.ScalaCheckSuite:
  private sealed trait Token
  private final case class Lit(byte: Int) extends Token
  private final case class Ref(length: Int, distance: Int) extends Token

  private def tokens(data: Array[Byte], level: Int): Vector[Token] =
    val out = ArrayBuffer.empty[Token]
    Lz77(data.length, Level(level)).tokenize(
      data,
      data.length,
      new TokenSink:
        def literal(byte: Int): Unit = out += Lit(byte)
        def matched(length: Int, distance: Int): Unit = out += Ref(length, distance)
    )
    out.toVector

  /** Rozbalí tokeny a zároveň zkontroluje, že každý odkaz je platný. */
  private def expand(ts: Seq[Token]): Array[Byte] =
    val out = ArrayBuffer.empty[Byte]
    for t <- ts do
      t match
        case Lit(b)                => out += b.toByte
        case Ref(length, distance) =>
          assert(length >= Symbols.MinMatch && length <= Symbols.MaxMatch, s"length $length")
          assert(
            distance >= 1 && distance <= Symbols.WindowSize && distance <= out.size,
            s"distance $distance"
          )
          for _ <- 0 until length do out += out(out.size - distance)
    out.toArray

  /** Data s opakováním: slova z malé zásoby, občas náhodný bajt. */
  private val repetitive: Gen[Array[Byte]] =
    val word = Gen.oneOf("komprese", "data", "blok", "Huffman", " ", "\n", "LZ77", "okno")
    val piece = Gen.frequency(
      8 -> word.map(_.getBytes(StandardCharsets.UTF_8)),
      1 -> Gen.choose(0, 255).map(b => Array(b.toByte))
    )
    Gen.listOf(piece).map(_.flatMap(_.toSeq).toArray)

  private val anyData: Gen[Array[Byte]] =
    Gen.oneOf(repetitive, Gen.containerOf[Array, Byte](Gen.choose(Byte.MinValue, Byte.MaxValue)))

  property("tokeny přesně rekonstruují vstup (všechny úrovně)") {
    forAll(anyData, Gen.choose(1, 9)) { (data, level) =>
      expand(tokens(data, level)).sameElements(data)
    }
  }

  test("abcabcabcabc: tři literály a jeden překrývající se odkaz") {
    val data = "abcabcabcabc".getBytes(StandardCharsets.US_ASCII)
    assertEquals(tokens(data, 1), Vector(Lit('a'), Lit('b'), Lit('c'), Ref(9, 3)))
  }

  test("dlouhý běh jednoho bajtu se zakóduje odkazy o vzdálenosti 1 a délce 258") {
    val data = Array.fill(1 + 258 * 4)('x'.toByte)
    assertEquals(tokens(data, 6), Vector(Lit('x')) ++ Vector.fill(4)(Ref(258, 1)))
  }

  test("shoda delší než okno se nenajde") {
    val rnd = new scala.util.Random(1)
    val block = new Array[Byte](1000)
    rnd.nextBytes(block)
    val filler = new Array[Byte](Symbols.WindowSize)
    rnd.nextBytes(filler)
    val data = block ++ filler ++ block
    val ts = tokens(data, 9)
    assert(ts.collect { case r: Ref => r }.forall(_.distance <= Symbols.WindowSize))
    assert(expand(ts).sameElements(data))
  }

  test("líná shoda vybere delší odkaz o bajt dál") {
    // Na pozici 12 začíná shoda "abc" (3), ale o bajt dál "bcdefgh" (7).
    val data = "abc_bcdefgh_abcdefgh".getBytes(StandardCharsets.US_ASCII)
    assertEquals(tokens(data, 1).takeRight(2), Vector(Ref(3, 12), Ref(5, 9)))
    assertEquals(tokens(data, 9).takeRight(2), Vector(Lit('a'), Ref(7, 9)))
  }
