package compressor

/** Kanonické Huffmanovo kódování s omezenou délkou kódu. */
object Huffman:
  val MaxBits = 15

  /** Spočítá délky kódů z četností symbolů; nepoužitý symbol má délku 0. Když strom vyjde hlubší
    * než `maxBits`, četnosti se zmenší na polovinu a strom se postaví znovu – tím se vyrovná a po
    * pár kolech se do limitu vejde.
    */
  def codeLengths(freqs: Array[Int], maxBits: Int = MaxBits): Array[Int] =
    val lengths = new Array[Int](freqs.length)
    val used = freqs.indices.filter(freqs(_) > 0)
    if used.size == 1 then lengths(used.head) = 1
    else if used.size > 1 then
      var current = freqs
      buildLengths(current, lengths)
      while lengths.max > maxBits do
        current = current.map(f => if f == 0 then 0 else (f + 1) / 2)
        buildLengths(current, lengths)
    lengths

  /** Klasická konstrukce stromu přes prioritní frontu; uzly jsou indexy do polí. */
  private def buildLengths(freqs: Array[Int], out: Array[Int]): Unit =
    val n = freqs.length
    val parent = new Array[Int](2 * n)
    // Váha v horních 32 bitech, index uzlu v dolních – shoda vah se rozhodne indexem.
    val queue = java.util.PriorityQueue[java.lang.Long]()
    for i <- 0 until n if freqs(i) > 0 do queue.add((freqs(i).toLong << 32) | i)
    var next = n
    while queue.size > 1 do
      val a: Long = queue.poll()
      val b: Long = queue.poll()
      parent((a & 0xffffffffL).toInt) = next
      parent((b & 0xffffffffL).toInt) = next
      queue.add((((a >>> 32) + (b >>> 32)) << 32) | next)
      next += 1
    val root = next - 1
    // Rodič má vždy vyšší index než dítě, takže hloubky stačí počítat sestupně.
    val depth = new Array[Int](2 * n)
    var k = root - 1
    while k >= 0 do
      if k >= n || freqs(k) > 0 then depth(k) = depth(parent(k)) + 1
      k -= 1
    for i <- 0 until n do out(i) = if freqs(i) > 0 then depth(i) else 0

  /** Kanonické kódy (MSB first) z délek, jako v RFC 1951. */
  def canonicalCodes(lengths: Array[Int]): Array[Int] =
    val blCount = new Array[Int](MaxBits + 1)
    lengths.foreach(l => if l > 0 then blCount(l) += 1)
    val nextCode = new Array[Int](MaxBits + 1)
    var code = 0
    for bits <- 1 to MaxBits do
      code = (code + blCount(bits - 1)) << 1
      nextCode(bits) = code
    lengths.map { l =>
      if l == 0 then 0
      else
        val c = nextCode(l)
        nextCode(l) += 1
        c
    }

  def reverseBits(code: Int, length: Int): Int =
    Integer.reverse(code) >>> (32 - length)

  /** Ověří, že délky popisují platný prefixový kód (Kraftova nerovnost). */
  def validate(lengths: Array[Int]): Unit =
    var kraft = 0L
    for l <- lengths do
      if l < 0 || l > MaxBits then throw CorruptedDataException(s"neplatná délka kódu $l")
      if l > 0 then kraft += 1L << (MaxBits - l)
    if kraft > (1L << MaxBits) then throw CorruptedDataException("přeplněný Huffmanův kód")

/** Kodér: pro každý symbol obrácený kód (pro zápis LSB first) a jeho délka. */
final class HuffmanEncoder(val lengths: Array[Int]):
  private val codes: Array[Int] =
    Huffman
      .canonicalCodes(lengths)
      .zip(lengths)
      .map((c, l) => if l == 0 then 0 else Huffman.reverseBits(c, l))

  def write(out: BitWriter, symbol: Int): Unit =
    val length = lengths(symbol)
    if length == 0 then throw IllegalArgumentException(s"symbol $symbol has no code")
    out.writeBits(codes(symbol), length)

/** Dekodér přes vyhledávací tabulku: podle následujících `tableBits` bitů rovnou vrátí symbol i
  * délku jeho kódu. Položka 0 znamená neplatný kód (neúplná tabulka po poškození).
  */
final class HuffmanDecoder(lengths: Array[Int]):
  Huffman.validate(lengths)

  private val tableBits = math.max(1, lengths.foldLeft(0)(math.max))
  private val table = new Array[Int](1 << tableBits)

  locally {
    val codes = Huffman.canonicalCodes(lengths)
    for symbol <- lengths.indices if lengths(symbol) > 0 do
      val length = lengths(symbol)
      var i = Huffman.reverseBits(codes(symbol), length)
      while i < table.length do
        table(i) = (symbol << 4) | length
        i += 1 << length
  }

  def decode(in: BitReader): Int =
    val entry = table(in.peekBits(tableBits))
    if entry == 0 then throw CorruptedDataException("neplatný Huffmanův kód")
    in.skipBits(entry & 0xf)
    entry >>> 4
