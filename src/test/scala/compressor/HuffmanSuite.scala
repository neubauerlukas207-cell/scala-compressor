package compressor

import org.scalacheck.Prop.forAll
import org.scalacheck.{Gen, Prop}

class HuffmanSuite extends munit.ScalaCheckSuite:
  /** Četnosti 0–1000 pro 2–300 symbolů, alespoň dva nenulové. */
  private val frequencies: Gen[Array[Int]] =
    for
      n <- Gen.choose(2, 300)
      freqs <- Gen.listOfN(n, Gen.frequency(1 -> Gen.const(0), 3 -> Gen.choose(1, 1000)))
      if freqs.count(_ > 0) >= 2
    yield freqs.toArray

  private def kraftSum(lengths: Array[Int]): Double =
    lengths.filter(_ > 0).map(l => math.pow(2, -l)).sum

  test("optimální délky pro malý příklad") {
    assertEquals(Huffman.codeLengths(Array(1, 1, 2, 4)).toSeq, Seq(3, 3, 2, 1))
  }

  test("nepoužité symboly nemají kód, jediný symbol dostane délku 1") {
    assertEquals(Huffman.codeLengths(Array(0, 0, 0)).toSeq, Seq(0, 0, 0))
    assertEquals(Huffman.codeLengths(Array(0, 5, 0)).toSeq, Seq(0, 1, 0))
  }

  test("Fibonacciho četnosti by daly strom hloubky 29 – délky se omezí na 15") {
    val fib = Iterator.iterate((1, 1))((a, b) => (b, a + b)).map(_._1).take(30).toArray
    val unlimited = Huffman.codeLengths(fib, maxBits = 64)
    assertEquals(unlimited.max, 29)
    val limited = Huffman.codeLengths(fib)
    assert(limited.max <= 15, limited.mkString(","))
    assertEqualsDouble(kraftSum(limited), 1.0, 1e-12)
  }

  test("kanonické kódy z RFC 1951") {
    // Příklad z RFC 1951, kap. 3.2.2: délky (3, 3, 3, 3, 3, 2, 4, 4).
    val codes = Huffman.canonicalCodes(Array(3, 3, 3, 3, 3, 2, 4, 4))
    assertEquals(codes.toSeq, Seq(2, 3, 4, 5, 6, 0, 14, 15))
  }

  property("délky tvoří úplný prefixový kód a nepřekročí limit") {
    forAll(frequencies) { freqs =>
      val lengths = Huffman.codeLengths(freqs)
      (Prop(lengths.max <= Huffman.MaxBits) :| "limit délky") &&
      (Prop(
        freqs.indices.forall(i => (freqs(i) > 0) == (lengths(i) > 0))
      ) :| "kód mají právě použité symboly") &&
      (Prop(math.abs(kraftSum(lengths) - 1.0) < 1e-12) :| "Kraftova rovnost")
    }
  }

  property("bez omezení délky: častější symbol nemá delší kód") {
    forAll(frequencies) { freqs =>
      val lengths = Huffman.codeLengths(freqs, maxBits = 64)
      val used = freqs.indices.filter(freqs(_) > 0)
      used.forall(i => used.forall(j => freqs(i) <= freqs(j) || lengths(i) <= lengths(j)))
    }
  }

  property("kódování a dekódování náhodné posloupnosti symbolů") {
    forAll(frequencies, Gen.listOf(Gen.choose(0, 1000))) { (freqs, picks) =>
      val used = freqs.indices.filter(freqs(_) > 0)
      val symbols = picks.map(p => used(p % used.size))
      val lengths = Huffman.codeLengths(freqs)
      val writer = BitWriter()
      val encoder = HuffmanEncoder(lengths)
      symbols.foreach(encoder.write(writer, _))
      val bytes = writer.toByteArray
      val reader = BitReader(bytes, 0, bytes.length)
      val decoder = HuffmanDecoder(lengths)
      symbols.map(_ => decoder.decode(reader)) == symbols
    }
  }

  test("dekodér odmítne přeplněný kód") {
    val e = intercept[CorruptedDataException](HuffmanDecoder(Array(1, 1, 1)))
    assert(e.getMessage.contains("přeplněný"))
  }

  test("neúplný kód: neplatná posloupnost bitů je chyba, ne pád") {
    // Jediný symbol s kódem délky 1 ("0"); bit 1 nemá význam.
    val decoder = HuffmanDecoder(Array(1, 0))
    val reader = BitReader(Array(0xff.toByte), 0, 1)
    intercept[CorruptedDataException](decoder.decode(reader))
  }

  test("čtení za koncem dat") {
    val reader = BitReader(Array(0x0f.toByte), 0, 1)
    assertEquals(reader.readBits(4), 0xf)
    assertEquals(reader.readBits(4), 0)
    intercept[CorruptedDataException](reader.readBits(1))
  }
