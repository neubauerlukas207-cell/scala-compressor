package compressor

/**
 * Abecedy symbolů převzaté z DEFLATE (RFC 1951): 0–255 literály, 256 konec bloku, 257–285
 * délky shod; zvlášť 30 symbolů pro vzdálenosti. Velké délky a vzdálenosti mají společný
 * symbol a rozliší se doplňkovými bity.
 */
object Symbols:
  val MinMatch = 3
  val MaxMatch = 258
  val WindowSize = 32768

  val EndOfBlock = 256
  val NumLitLen = 286
  val NumDist = 30

  val LengthBase: Array[Int] = Array(3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35,
    43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258)
  val LengthExtra: Array[Int] =
    Array(0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0)
  val DistBase: Array[Int] = Array(1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257,
    385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577)
  val DistExtra: Array[Int] = Array(0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9,
    10, 10, 11, 11, 12, 12, 13, 13)

  private val lengthCode: Array[Int] =
    val table = new Array[Int](MaxMatch + 1)
    // Pozdější kód přepíše dřívější – délka 258 tak dostane vlastní symbol 285.
    for code <- LengthBase.indices do
      val last = math.min(MaxMatch, LengthBase(code) + (1 << LengthExtra(code)) - 1)
      for len <- LengthBase(code) to last do table(len) = code
    table

  private val distCode: Array[Int] =
    val table = new Array[Int](WindowSize + 1)
    for code <- DistBase.indices do
      val last = math.min(WindowSize, DistBase(code) + (1 << DistExtra(code)) - 1)
      for d <- DistBase(code) to last do table(d) = code
    table

  /** Index do [[LengthBase]] pro délku shody 3–258 (symbol je o 257 větší). */
  def lengthIndex(length: Int): Int = lengthCode(length)

  /** Symbol vzdálenosti 0–29 pro vzdálenost 1–32768. */
  def distIndex(distance: Int): Int = distCode(distance)
