package compressor

/** Zapisuje bity od nejnižšího (LSB first), stejně jako DEFLATE. */
final class BitWriter(initialCapacity: Int = 1 << 16):
  private var buf = new Array[Byte](math.max(16, initialCapacity))
  private var size = 0
  private var bitBuf = 0L
  private var bitCount = 0

  /** Zapíše spodních `n` bitů hodnoty (`n` nejvýš 32). */
  def writeBits(value: Int, n: Int): Unit =
    bitBuf |= (value.toLong & ((1L << n) - 1)) << bitCount
    bitCount += n
    while bitCount >= 8 do
      if size == buf.length then buf = java.util.Arrays.copyOf(buf, buf.length * 2)
      buf(size) = bitBuf.toByte
      size += 1
      bitBuf >>>= 8
      bitCount -= 8

  /** Počet bajtů, které by zabral dosavadní výstup. */
  def byteLength: Int = size + (bitCount + 7) / 8

  /** Doplní poslední bajt nulami a vrátí výsledek. */
  def toByteArray: Array[Byte] =
    if bitCount > 0 then writeBits(0, 8 - bitCount)
    java.util.Arrays.copyOf(buf, size)

/**
 * Čte bity zapsané [[BitWriter]]em z úseku pole. Za koncem dat vrací `peekBits` nuly, ale
 * `skipBits` za konec skončí chybou – poškozený blok tak nikdy nečte mimo pole.
 */
final class BitReader(data: Array[Byte], start: Int, end: Int):
  private var pos = start
  private var bitBuf = 0L
  private var bitCount = 0

  private def refill(): Unit =
    while bitCount <= 56 && pos < end do
      bitBuf |= (data(pos) & 0xffL) << bitCount
      pos += 1
      bitCount += 8

  def peekBits(n: Int): Int =
    if bitCount < n then refill()
    (bitBuf & ((1L << n) - 1)).toInt

  def skipBits(n: Int): Unit =
    if bitCount < n then refill()
    if bitCount < n then throw CorruptedDataException("data bloku nečekaně končí")
    bitBuf >>>= n
    bitCount -= n

  def readBits(n: Int): Int =
    val value = peekBits(n)
    skipBits(n)
    value
