package compressor

/** CRC-32 (IEEE 802.3, polynom 0xEDB88320), stejná hodnota jako `java.util.zip.CRC32`. */
final class Crc32:
  private var crc: Int = 0xffffffff

  def update(data: Array[Byte], offset: Int, length: Int): Unit =
    var c = crc
    var i = offset
    val end = offset + length
    while i < end do
      c = Crc32.Table((c ^ data(i)) & 0xff) ^ (c >>> 8)
      i += 1
    crc = c

  def update(data: Array[Byte]): Unit = update(data, 0, data.length)

  def value: Int = ~crc

object Crc32:
  private val Table: Array[Int] = Array.tabulate(256) { n =>
    var c = n
    var k = 0
    while k < 8 do
      c = if (c & 1) != 0 then 0xedb88320 ^ (c >>> 1) else c >>> 1
      k += 1
    c
  }

  def of(data: Array[Byte], offset: Int = 0, length: Int = -1): Int =
    val crc = Crc32()
    crc.update(data, offset, if length < 0 then data.length - offset else length)
    crc.value

  def hex(value: Int): String = f"0x$value%08x"
