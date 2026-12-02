package compressor

import Symbols.{MaxMatch, MinMatch, WindowSize}

/** Příjemce tokenů z LZ77: buď literál, nebo odkaz zpět (délka, vzdálenost). */
trait TokenSink:
  def literal(byte: Int): Unit
  def matched(length: Int, distance: Int): Unit

/** Parametry úrovně komprese: kolik kandidátů v hash řetězci projít, při jaké délce shody přestat
  * hledat a jestli používat línou shodu (zkusit, jestli o bajt dál nezačíná delší).
  */
final case class Level(maxChain: Int, niceLength: Int, lazyMatching: Boolean)

object Level:
  val Default = 6

  def apply(level: Int): Level = level match
    case 1     => Level(4, 16, lazyMatching = false)
    case 2     => Level(8, 32, lazyMatching = false)
    case 3     => Level(16, 64, lazyMatching = false)
    case 4     => Level(16, 32, lazyMatching = true)
    case 5     => Level(32, 64, lazyMatching = true)
    case 6     => Level(128, 128, lazyMatching = true)
    case 7     => Level(256, 258, lazyMatching = true)
    case 8     => Level(1024, 258, lazyMatching = true)
    case 9     => Level(4096, 258, lazyMatching = true)
    case other => throw IllegalArgumentException(s"úroveň komprese musí být 1–9, ne $other")

/** Hledání opakování pomocí hash řetězců: `head(h)` je poslední pozice, kde začínaly tři bajty s
  * hashem `h`, `prev(p)` předchozí pozice se stejným hashem. Hledání shody prochází řetězec od
  * nejbližších pozic, dokud nepřekročí okno 32 KiB nebo limit úrovně.
  *
  * Instance se dá použít opakovaně pro bloky až do velikosti `capacity`.
  */
final class Lz77(capacity: Int, level: Level):
  private val HashBits = 15
  private val head = new Array[Int](1 << HashBits)
  private val prev = new Array[Int](math.max(1, capacity))

  private var data: Array[Byte] = Array.emptyByteArray
  private var length = 0
  private var matchLength = 0
  private var matchDistance = 0

  def tokenize(input: Array[Byte], len: Int, sink: TokenSink): Unit =
    require(len <= capacity, s"block of $len bytes exceeds capacity $capacity")
    data = input
    length = len
    java.util.Arrays.fill(head, -1)
    if level.lazyMatching then lazyParse(sink) else greedyParse(sink)

  private def hash(p: Int): Int =
    val v = ((data(p) & 0xff) << 16) | ((data(p + 1) & 0xff) << 8) | (data(p + 2) & 0xff)
    (v * 0x9e3779b1) >>> (32 - HashBits)

  private def insert(p: Int): Unit =
    if p + MinMatch <= length then
      val h = hash(p)
      prev(p) = head(h)
      head(h) = p

  /** Najde nejdelší shodu pro pozici `p` delší než `atLeast`; výsledek nechá v `matchLength` a
    * `matchDistance` (bez lepší shody zůstane `matchLength == atLeast`).
    */
  private def longestMatch(p: Int, atLeast: Int): Unit =
    matchLength = atLeast
    matchDistance = 0
    val maxLength = math.min(MaxMatch, length - p)
    if maxLength <= atLeast then return
    var candidate = head(hash(p))
    var chain = level.maxChain
    while candidate >= 0 && p - candidate <= WindowSize && chain > 0 do
      // Rychlé odmítnutí: kandidát musí sedět aspoň na pozici, kde by prodloužil shodu.
      if data(candidate + matchLength) == data(p + matchLength) then
        var l = 0
        while l < maxLength && data(candidate + l) == data(p + l) do l += 1
        if l > matchLength then
          matchLength = l
          matchDistance = p - candidate
          if l >= level.niceLength || l == maxLength then chain = 0
      candidate = prev(candidate)
      chain -= 1

  private def greedyParse(sink: TokenSink): Unit =
    var p = 0
    while p < length do
      if p + MinMatch <= length then
        longestMatch(p, MinMatch - 1)
        insert(p)
      else matchLength = 0
      if matchLength >= MinMatch then
        sink.matched(matchLength, matchDistance)
        val end = p + matchLength
        p += 1
        while p < end do
          insert(p)
          p += 1
      else
        sink.literal(data(p) & 0xff)
        p += 1

  /** Líná shoda jako v zlib: shodu na pozici `p` nevypíšeme hned, ale nejdřív zkusíme `p + 1`. Když
    * tam začíná delší, vypíše se jen literál a pokračuje se s tou delší.
    */
  private def lazyParse(sink: TokenSink): Unit =
    var p = 0
    var prevLength = 0
    var prevDistance = 0
    var pending = false // na pozici p - 1 čeká literál nebo začátek shody prevLength
    while p < length do
      var curLength = 0
      var curDistance = 0
      if p + MinMatch <= length then
        if prevLength < level.niceLength then
          longestMatch(p, math.max(prevLength, MinMatch - 1))
          curLength = matchLength
          curDistance = matchDistance
        insert(p)
      if pending && prevLength >= MinMatch && curLength <= prevLength then
        sink.matched(prevLength, prevDistance)
        val end = p - 1 + prevLength
        p += 1
        while p < end do
          insert(p)
          p += 1
        pending = false
        prevLength = 0
      else
        if pending then sink.literal(data(p - 1) & 0xff)
        pending = true
        prevLength = if curLength >= MinMatch then curLength else 0
        prevDistance = curDistance
        p += 1
    if pending then sink.literal(data(p - 1) & 0xff)
