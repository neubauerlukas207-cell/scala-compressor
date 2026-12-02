# scala-compressor

[![CI](https://github.com/neubauerlukas207-cell/scala-compressor/actions/workflows/ci.yml/badge.svg)](https://github.com/neubauerlukas207-cell/scala-compressor/actions/workflows/ci.yml)

Bezztrátový kompresor ve Scale 3 napsaný od nuly: **LZ77 s hash řetězci** najde opakování, **kanonické Huffmanovo kódování** zkrátí časté symboly a vše se ukládá do vlastního formátu `.scmp` s hlavičkou a **CRC32** pro každý blok. Data se zpracovávají **po blocích**, takže paměť nezávisí na velikosti souboru.

```
$ scmp compress alice.txt
alice.txt -> alice.txt.scmp: 151095 B -> 53521 B (35.4 %), 1 blok, 0.12 s

$ scmp decompress alice.txt.scmp alice-zpet.txt && cmp alice.txt alice-zpet.txt

$ printf 'cokoli' > rozbity.scmp; scmp decompress rozbity.scmp x.txt
scmp: chyba: nejde o soubor SCMP (chybná hlavička)
```

## Benchmark

`scmp bench samples/alice.txt sources.scala` na GitHub Actions runneru (výstup každého běhu CI je v souhrnu jobu). Srovnání je s `java.util.zip.Deflater` – tedy se zlib v C – na stejné úrovni 6:

| Soubor | Velikost | scmp | zip | komprese scmp | komprese zip | dekomprese scmp | dekomprese zip |
|---|---:|---:|---:|---:|---:|---:|---:|
| alice.txt (Alenka v říši divů) | 147 KiB | 35.4 % | 35.4 % | 12 MB/s | 19 MB/s | 79 MB/s | 279 MB/s |
| sources.scala (zdrojáky projektu) | 38 KiB | 31.8 % | 31.5 % | 13 MB/s | 35 MB/s | 90 MB/s | 298 MB/s |
| log.txt (generovaný log serveru) | 2048 KiB | 16.1 % | 16.8 % | 15 MB/s | 44 MB/s | 122 MB/s | 500 MB/s |
| random.bin (náhodná data) | 1024 KiB | 100.0 % | 100.0 % | 21 MB/s | 40 MB/s | 199 MB/s | 2087 MB/s |

Poměr komprese je stejný jako u zlib (na logu o kousek lepší díky bloku 1 MiB), protože jde o stejnou kombinaci LZ77 + Huffman. Rychlostí čistá Scala na JVM na nativní zlib nestačí: komprese je 1,5–3× pomalejší, dekomprese 3–4× (zlib dekóduje víc bitů najednou a nekontroluje každý odkaz). Náhodná data se po pokusu o kompresi uloží beze změny, proto 100 %.

## Jak to funguje

```
 vstup ─► bloky po 1 MiB ─► LZ77 ─► tokeny ─► četnosti ─► Huffman ─► bitový proud ─► soubor .scmp
                             │       literál / (délka, vzdálenost)     (2 kanonické tabulky)
                             ▼
                    hash řetězce přes okno 32 KiB
```

**LZ77** (`Lz77.scala`) – pro každou pozici se spočítá hash následujících tří bajtů. `head(h)` drží poslední pozici s tímto hashem a `prev(p)` předchozí, takže vzniká řetězec kandidátů od nejbližšího. Hledání končí na hranici okna 32 KiB, po dostatečně dlouhé shodě nebo po limitu kandidátů. Úroveň komprese 1–9 určuje délku prohledávaného řetězce a zapíná **línou shodu**: shoda se nevypíše hned, nejdřív se zkusí, jestli o bajt dál nezačíná delší (`abc_bcdefgh_abcdefgh` → literál `a` + odkaz na `bcdefgh` místo `abc` + `defgh`).

**Symboly** (`Symbols.scala`) – abecedy jsou převzaté z DEFLATE: 0–255 literály, 256 konec bloku, 257–285 délky shod 3–258 a 30 symbolů pro vzdálenosti 1–32768. Velké hodnoty sdílí symbol a liší se doplňkovými bity.

**Huffman** (`Huffman.scala`) – délky kódů z četností přes prioritní frontu. Kód smí mít nejvýš 15 bitů; když strom vyjde hlubší (např. četnosti podle Fibonacciho posloupnosti dají hloubku 29), četnosti se zmenší na polovinu a strom se postaví znovu. Ukládají se jen **délky** kódů – samotné kódy jsou kanonické, takže je dekodér dopočítá stejně jako kodér (RFC 1951). Dekodér čte přes vyhledávací tabulku: podle dalších až 15 bitů vrátí rovnou symbol i délku kódu.

**Formát souboru** (`Compressor.scala`, čísla big-endian):

```
hlavička   "SCMP"  verze:u8  příznaky:u8  velikost bloku:u32
blok       typ:u8 (1 = uložený, 2 = komprimovaný)  délka dat:u32  délka obsahu:u32  CRC32 dat:u32  obsah
…
konec      typ:u8 = 0  celková délka:u64  CRC32 všech dat:u32

obsah komprimovaného bloku:
  286 × 4 bity délky kódů literálů/délek, 30 × 4 bity délky kódů vzdáleností,
  pak symboly (LSB first) zakončené symbolem 256
```

Blok, kterému komprese nepomohla (náhodná nebo už komprimovaná data), se uloží beze změny – soubor se tak zvětší nejvýš o 13 B na blok. Dekomprese ověřuje každý blok proti CRC32 a na konci celkovou délku i CRC. Poškozená data skončí čitelnou chybou (`blok č. 3 je poškozený: nesouhlasí CRC32 …`), nikdy pádem nebo čtením mimo pole, a CLI v tom případě nezanechá napůl zapsaný výstup (zapisuje do dočasného souboru).

| Soubor | Co dělá |
|---|---|
| `Lz77.scala` | hash řetězce, hladové a líné hledání shod, úrovně 1–9 |
| `Huffman.scala` | délky kódů s limitem 15 bitů, kanonické kódy, tabulkový dekodér |
| `BlockCodec.scala` | kódování a dekódování jednoho bloku |
| `BitIO.scala` | zápis a čtení po bitech |
| `Crc32.scala` | CRC-32 s tabulkou (stejný výsledek jako `java.util.zip.CRC32`) |
| `Compressor.scala` | formát souboru, streamování po blocích, kontroly při dekompresi |
| `cli/Main.scala`, `bench/Benchmark.scala` | příkazová řádka a měření |

## Spuštění

Potřeba je JDK 21 a [sbt](https://www.scala-sbt.org/).

```bash
sbt test                                  # testy
sbt assembly                              # target/scala-3.10.1/scmp.jar
java -jar target/scala-3.10.1/scmp.jar compress -l 9 -b 4M velky.log      # → velky.log.scmp
java -jar target/scala-3.10.1/scmp.jar decompress velky.log.scmp kopie.log
tar c adresar | java -jar target/scala-3.10.1/scmp.jar compress - > adresar.tar.scmp   # roura
java -jar target/scala-3.10.1/scmp.jar bench samples/alice.txt            # tabulka jako výše
sbt scalafmtCheckAll                      # kontrola formátování
```

Návratové kódy: 0 v pořádku, 1 poškozená data nebo chyba souboru, 2 špatné použití.

Jako knihovna:

```scala
val packed: Array[Byte] = Compressor.compress(data)
val back: Array[Byte] = Compressor.decompress(packed)

// po blocích, bez načtení celého souboru do paměti
Compressor.compress(Files.newInputStream(in), Files.newOutputStream(out), level = 9, blockSize = 4 << 20)
```

## Testy

**47 testů** (munit + ScalaCheck; každý property test proběhne na 100 náhodných vstupech), běží v CI při každém pushi:

- **Property testy** – roundtrip náhodných i textových dat s náhodnou velikostí bloku (1 B – 5 kB, tedy i tisíce bloků) a úrovní; LZ77 tokeny vždy rekonstruují vstup a každý odkaz míří do okna; Huffmanovy délky splňují limit a Kraftovu rovnost, kódování a dekódování náhodných posloupností; vlastní CRC32 se shoduje s `java.util.zip.CRC32`.
- **Okrajové případy** – prázdný vstup (jen hlavička a zakončení, 23 B), jeden bajt (uložený blok), 1 MiB stejného bajtu (< 0,5 %), náhodná data (přesně režie hlaviček), vstup čtený po 7 bajtech, Fibonacciho četnosti.
- **Poškozená data** – chybná hlavička, verze, typ bloku, každé možné zkrácení souboru, změněné CRC bloku i celku, nadbytečná data za koncem. Property test: změna libovolného bajtu vede buď na `CorruptedDataException`, nebo na stejná data – nikdy jiná výjimka.
- **CLI** – výchozí jména souborů, `-f`, roura přes stdin/stdout, poškozený archiv bez zbytků na disku, návratové kódy.
- **Smoke test v CI** – roundtrip přes CLI ověřený `cmp` (text, 2 MB náhodných dat v rouře, prázdný soubor) a poškozený soubor s kódem 1.

Že testy něco hlídají, jsem ověřil pěti zanesenými chybami (posunutá báze délek, chybějící kontrola vzdálenosti při dekódování, chybný výpočet kanonických kódů, okno o 1000 B větší, CRC bez závěrečné negace) – pokaždé testy selhaly.

## Omezení

- Bloky jsou nezávislé: shoda nesahá do předchozího bloku, takže prvních pár KiB každého bloku se komprimuje hůř. Na oplátku jde blok rozbalit i ověřit samostatně.
- Tabulky délek kódů se ukládají naivně po 4 bitech (158 B na blok); DEFLATE je ještě komprimuje dalším Huffmanem.
- Komprese i dekomprese běží v jednom vlákně.

Další kroky: okno přes hranici bloků, komprese tabulek délek (RLE + Huffman), paralelní komprese nezávislých bloků a optimální parsování (dynamické programování místo líné shody).

## Licence

MIT – viz [LICENSE](LICENSE). `samples/alice.txt` je *Alenka v říši divů* (Lewis Carroll) ve volném díle.
