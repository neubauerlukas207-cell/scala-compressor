package compressor

import java.io.{
  BufferedOutputStream,
  ByteArrayInputStream,
  ByteArrayOutputStream,
  DataInputStream,
  DataOutputStream,
  EOFException,
  InputStream,
  OutputStream
}
import java.nio.charset.StandardCharsets

/** Data nejsou platný soubor SCMP nebo jsou poškozená. Zpráva je určená uživateli. */
final class CorruptedDataException(message: String) extends Exception(message)

/** Souhrn jednoho běhu komprese nebo dekomprese. */
final case class Stats(inputBytes: Long, outputBytes: Long, blocks: Int)

/** Formát souboru (všechna čísla big-endian):
  * {{{
  *   hlavička   "SCMP"  verze:u8  příznaky:u8  velikost bloku:u32
  *   blok       typ:u8 (1 = uložený, 2 = komprimovaný)  délka dat:u32  délka obsahu:u32  CRC32 dat:u32  obsah
  *   …
  *   konec      typ:u8 = 0  celková délka:u64  CRC32 všech dat:u32
  * }}}
  * Blok, kterému komprese nepomohla (např. náhodná data), se uloží beze změny.
  */
object Compressor:
  val Magic: Array[Byte] = "SCMP".getBytes(StandardCharsets.US_ASCII)
  val Version = 1
  val DefaultBlockSize: Int = 1 << 20
  val MaxBlockSize: Int = 64 << 20

  private val TagEnd = 0
  private val TagStored = 1
  private val TagHuffman = 2

  /** Zkomprimuje celý vstup do výstupu po blocích; výstupní proud nezavírá. */
  def compress(
      input: InputStream,
      output: OutputStream,
      level: Int = Level.Default,
      blockSize: Int = DefaultBlockSize
  ): Stats =
    require(blockSize >= 1 && blockSize <= MaxBlockSize, "velikost bloku musí být 1 B – 64 MiB")
    val counting = CountingOutputStream(output)
    val out = DataOutputStream(BufferedOutputStream(counting, 1 << 16))
    out.write(Magic)
    out.writeByte(Version)
    out.writeByte(0)
    out.writeInt(blockSize)

    val encoder = BlockEncoder(blockSize, Level(level))
    val buffer = new Array[Byte](blockSize)
    val total = Crc32()
    var totalLength = 0L
    var blocks = 0
    var n = readBlock(input, buffer)
    while n > 0 do
      total.update(buffer, 0, n)
      totalLength += n
      blocks += 1
      val crc = Crc32.of(buffer, 0, n)
      val payload = encoder.encode(buffer, n)
      if payload.length < n then
        writeBlockHeader(out, TagHuffman, n, payload.length, crc)
        out.write(payload)
      else
        writeBlockHeader(out, TagStored, n, n, crc)
        out.write(buffer, 0, n)
      n = readBlock(input, buffer)

    out.writeByte(TagEnd)
    out.writeLong(totalLength)
    out.writeInt(total.value)
    out.flush()
    Stats(totalLength, counting.count, blocks)

  /** Rozbalí vstup do výstupu blok po bloku. Každý blok se před zápisem ověří proti CRC32, na konci
    * se zkontroluje celková délka a CRC. Chyby hlásí [[CorruptedDataException]].
    */
  def decompress(input: InputStream, output: OutputStream): Stats =
    val in = DataInputStream(input)
    var consumed = 0L
    try
      val magic = new Array[Byte](Magic.length)
      in.readFully(magic)
      if !java.util.Arrays.equals(magic, Magic) then
        throw CorruptedDataException("nejde o soubor SCMP (chybná hlavička)")
      val version = in.readUnsignedByte()
      if version != Version then
        throw CorruptedDataException(s"nepodporovaná verze formátu $version")
      in.readUnsignedByte() // příznaky – zatím nepoužité
      val blockSize = in.readInt()
      if blockSize <= 0 || blockSize > MaxBlockSize then
        throw CorruptedDataException(s"neplatná velikost bloku v hlavičce: $blockSize")
      consumed += Magic.length + 6

      val total = Crc32()
      var totalLength = 0L
      var blocks = 0
      var written = 0L
      var finished = false
      while !finished do
        val tag = in.readUnsignedByte()
        consumed += 1
        if tag == TagEnd then
          val storedLength = in.readLong()
          val storedCrc = in.readInt()
          consumed += 12
          if storedLength != totalLength then
            throw CorruptedDataException(
              s"nesouhlasí celková délka (uloženo $storedLength B, rozbaleno $totalLength B)"
            )
          if storedCrc != total.value then
            throw CorruptedDataException(
              s"nesouhlasí CRC32 celého souboru (uloženo ${Crc32.hex(storedCrc)}, spočteno ${Crc32.hex(total.value)})"
            )
          if in.read() != -1 then
            throw CorruptedDataException("za koncem dat následují další bajty")
          finished = true
        else if tag == TagStored || tag == TagHuffman then
          blocks += 1
          val rawLength = in.readInt()
          val payloadLength = in.readInt()
          val storedCrc = in.readInt()
          consumed += 12
          if rawLength <= 0 || rawLength > blockSize then
            throw CorruptedDataException(s"blok č. $blocks má neplatnou délku $rawLength")
          if payloadLength <= 0 || payloadLength > rawLength then
            throw CorruptedDataException(
              s"blok č. $blocks má neplatnou délku obsahu $payloadLength"
            )
          if tag == TagStored && payloadLength != rawLength then
            throw CorruptedDataException(s"uložený blok č. $blocks má nesouhlasné délky")
          val payload = new Array[Byte](payloadLength)
          in.readFully(payload)
          consumed += payloadLength
          val data =
            if tag == TagStored then payload
            else
              try BlockDecoder.decode(payload, rawLength)
              catch
                case e: CorruptedDataException =>
                  throw CorruptedDataException(s"blok č. $blocks je poškozený: ${e.getMessage}")
          val crc = Crc32.of(data)
          if crc != storedCrc then
            throw CorruptedDataException(
              s"blok č. $blocks je poškozený: nesouhlasí CRC32 (uloženo ${Crc32.hex(storedCrc)}, spočteno ${Crc32.hex(crc)})"
            )
          output.write(data)
          written += data.length
          total.update(data)
          totalLength += rawLength
        else throw CorruptedDataException(f"neznámý typ bloku 0x$tag%02x")
      output.flush()
      Stats(consumed, written, blocks)
    catch
      case _: EOFException =>
        throw CorruptedDataException("soubor je zkrácený – data končí dřív, než by měla")

  def compress(data: Array[Byte], level: Int, blockSize: Int): Array[Byte] =
    val out = ByteArrayOutputStream()
    compress(ByteArrayInputStream(data), out, level, blockSize)
    out.toByteArray

  def compress(data: Array[Byte]): Array[Byte] = compress(data, Level.Default, DefaultBlockSize)

  def decompress(data: Array[Byte]): Array[Byte] =
    val out = ByteArrayOutputStream()
    decompress(ByteArrayInputStream(data), out)
    out.toByteArray

  private def writeBlockHeader(
      out: DataOutputStream,
      tag: Int,
      rawLength: Int,
      payloadLength: Int,
      crc: Int
  ): Unit =
    out.writeByte(tag)
    out.writeInt(rawLength)
    out.writeInt(payloadLength)
    out.writeInt(crc)

  /** Naplní buffer, dokud nedojde vstup; vrací počet přečtených bajtů. */
  private def readBlock(in: InputStream, buffer: Array[Byte]): Int =
    var n = 0
    var eof = false
    while n < buffer.length && !eof do
      val r = in.read(buffer, n, buffer.length - n)
      if r < 0 then eof = true else n += r
    n

private final class CountingOutputStream(underlying: OutputStream) extends OutputStream:
  var count = 0L

  override def write(b: Int): Unit =
    underlying.write(b)
    count += 1

  override def write(b: Array[Byte], off: Int, len: Int): Unit =
    underlying.write(b, off, len)
    count += len

  override def flush(): Unit = underlying.flush()
