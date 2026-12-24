# ReadLex – webes változat

E-könyv-olvasó nyelvtanulóknak, böngészőben: **iPhone-on, Androidon és számítógépen**. A
[ReadLex](https://github.com/meszarosatilla-hue/readlex) androidos alkalmazás (Mészáros Attila) webes változata,
ugyanazokkal a képernyőkkel és mozdulatokkal.

- **Könyvek:** EPUB, MOBI/AZW3/PRC (másolásvédelem nélkül), FB2, DOCX, DOC, ODT, RTF, HTML, TXT, Markdown, PDF – a
  szkennelt PDF szövegét is felismeri.
- **Szótár:** dupla koppintás egy szóra. A szótárakat egyszer kell letölteni, utána internet nélkül is működnek.
  StarDict szótár is betölthető.
- **Mondat:** három koppintás – fordítás és szavankénti jelentés, a telefonon.
- **Kiemelés, jegyzet:** hosszan nyomva, majd húzva.
- **Felolvasás** a telefon hangjaival, a hallott mondat jelölésével.
- **Tanulás** szókártyákkal, olvasási sorozattal, eredményekkel.

A könyvek, szavak és jegyzetek **csak a készüléken** vannak, semmi nem kerül fel az internetre.

## Használat iPhone-on

1. Nyisd meg az oldalt **Safariban**.
2. **Megosztás** gomb › **Főképernyőhöz adás**. Innentől teljes képernyős appként nyílik, internet nélkül is.
3. A **Szótárak** képernyőn töltsd le a szótáradat, majd **Könyv hozzáadása** (a Fájlok appból).

Fontos: a főképernyőre tett app és a Safari külön polcot tart, ezért előbb tedd ki, és utána tölts be könyveket.

## Közzététel

Minden `main` ágra küldött változást a GitHub Actions lefordít és ellenőriz (`.github/workflows/pages.yml`).
A közzétételhez a repónak nyilvánosnak kell lennie (vagy fizetős csomag kell), és egyszer be kell állítani:
**Settings › Pages › Source: GitHub Actions**, majd **Actions › ReadLex web › Run workflow**.

## Fordítás saját gépen

Node 22, Java 17, Maven:

```sh
npm ci
npm run core    # a könyvolvasók: Java → JavaScript (TeaVM)
npm run packs   # szótárak letöltése (kb. 200 MB)
npm run dev     # vagy: npm run build && npm run preview
npm test
```

## Felépítés

| Mappa | Mi van benne |
| --- | --- |
| `core/` | az eredeti app Java könyvolvasói, a TeaVM fordítja JavaScriptre |
| `src/lib/` | szótár, polc, szavak, ismétlés, felolvasás, fordítás, szövegfelismerés |
| `src/ui/` | képernyők (Preact) |
| `test/` | az eredeti ellenőrzései, és próba iPhone-szerű böngészőben |

## Ami az androidos appból nincs meg

Neurális hangok (helyette a telefon hangjai), felolvasás zárolt képernyőnél és Android Auto, lapozás a hangerőgombbal,
esti emlékeztető, kereshető PDF készítése, a telefon színeinek átvétele, a kijelző tényleges fényereje.

## Források

Az alkalmazás és a könyvolvasók: Mészáros Attila. Szótárak:
[readlex-dictionaries](https://github.com/meszarosatilla-hue/readlex-dictionaries) (Wiktionary, Open English WordNet,
FreeDict, a saját licencükkel). Fordítás: Bergamot és a Mozilla nyelvi modelljei. Szövegfelismerés: Tesseract. PDF:
pdf.js. Ikonok: Material Icons.
