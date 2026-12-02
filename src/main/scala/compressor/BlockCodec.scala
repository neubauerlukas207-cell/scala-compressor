package compressor

import Symbols.*

/** Kóduje jeden blok: LZ77 tokeny → dvě kanonické Huffmanovy tabulky (literály/délky a vzdálenosti)
  * → bitový proud.
  *
  * Formát dat bloku:
  * {{{
  *   286 × 4 bity   délky kódů literálů/délek
  *    30 × 4 bity   délky kódů vzdáleností
  *   symboly …      literál | (délka + doplňkové bity, vzdálenost + doplňkové bity)
  *   EOB            symbol 256
  * }}}
  */
final class BlockEncoder(capacity: Int, level: Level):
  private val lz = Lz77(capacity, level)
  // Token: literál 0–255, nebo shoda jako 256 + délka; vzdálenost zvlášť.
  private val tokens = new Array[Int](math.max(1, capacity))
  private val distances = new Array[Int](math.max(1, capacity))
  private var count = 0
  private val litLenFreq = new Array[Int](NumLitLen)
  private val distFreq = new Array[Int](NumDist)

  private object Collector extends TokenSink:
    def literal(byte: Int): Unit =
      tokens(count) = byte
      litLenFreq(byte) += 1
      count += 1

    def matched(length: Int, distance: Int): Unit =
      tokens(count) = 256 + length
      distances(count) = distance
      litLenFreq(257 + lengthIndex(length)) += 1
      distFreq(distIndex(distance)) += 1
      count += 1

  /** Zakóduje prvních `len` bajtů z `data` a vrátí data bloku. */
  def encode(data: Array[Byte], len: Int): Array[Byte] =
    count = 0
    java.util.Arrays.fill(litLenFreq, 0)
    java.util.Arrays.fill(distFreq, 0)
    lz.tokenize(data, len, Collector)
    litLenFreq(EndOfBlock) = 1

    val litLen = HuffmanEncoder(Huffman.codeLengths(litLenFreq))
    val dist = HuffmanEncoder(Huffman.codeLengths(distFreq))
    val out = BitWriter(len / 2 + 256)
    litLen.lengths.foreach(out.writeBits(_, 4))
    dist.lengths.foreach(out.writeBits(_, 4))

    var i = 0
    while i < count do
      val token = tokens(i)
      if token < 256 then litLen.write(out, token)
      else
        val length = token - 256
        val li = lengthIndex(length)
        litLen.write(out, 257 + li)
        out.writeBits(length - LengthBase(li), LengthExtra(li))
        val distance = distances(i)
        val di = distIndex(distance)
        dist.write(out, di)
        out.writeBits(distance - DistBase(di), DistExtra(di))
      i += 1
    litLen.write(out, EndOfBlock)
    out.toByteArray

object BlockDecoder:
  /** Dekóduje data bloku, který má mít po rozbalení přesně `rawLength` bajtů. */
  def decode(payload: Array[Byte], rawLength: Int): Array[Byte] =
    val in = BitReader(payload, 0, payload.length)
    val litLenLengths = Array.fill(NumLitLen)(in.readBits(4))
    val distLengths = Array.fill(NumDist)(in.readBits(4))
    if litLenLengths(EndOfBlock) == 0 then throw CorruptedDataException("chybí kód konce bloku")
    val litLen = HuffmanDecoder(litLenLengths)
    val dist = HuffmanDecoder(distLengths)

    val out = new Array[Byte](rawLength)
    var o = 0
    var done = false
    while !done do
      val symbol = litLen.decode(in)
      if symbol < 256 then
        if o >= rawLength then throw CorruptedDataException("blok je delší, než udává hlavička")
        out(o) = symbol.toByte
        o += 1
      else if symbol == EndOfBlock then done = true
      else
        val li = symbol - 257
        val length = LengthBase(li) + in.readBits(LengthExtra(li))
        val di = dist.decode(in)
        val distance = DistBase(di) + in.readBits(DistExtra(di))
        if distance > o then throw CorruptedDataException("odkaz míří před začátek bloku")
        if o + length > rawLength then
          throw CorruptedDataException("blok je delší, než udává hlavička")
        // Kopie po bajtech: zdroj a cíl se smějí překrývat (vzdálenost 1 = opakování bajtu).
        var k = 0
        while k < length do
          out(o) = out(o - distance)
          o += 1
          k += 1
    if o != rawLength then
      throw CorruptedDataException(s"blok má $o bajtů místo očekávaných $rawLength")
    out
