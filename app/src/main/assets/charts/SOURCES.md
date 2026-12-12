# UK hits reference

SoYes uses this offline data file to find music already in a Sonos library. The index contains 9,189 title and artist matches. Its earliest recorded UK top-ten entry is 1952-11-14 and its latest is 2026-12-03. The 2026 collection is partial. Entries describe chart appearances. Original releases may be earlier. Tracks that never reached the top ten will be missing.

## Ranking

SoYes assigns each track 10 points for each place above 11th at its peak, plus 6 points for each week in the UK top ten, up to 20 weeks. For example, a track reaching second place and spending five weeks in the top ten scores 120. This is a SoYes ranking, independent of sales totals or current streaming counts.

## Changes and format

The reference combines factual fields from annual tables. SoYes normalises whitespace, removes footnotes, splits separately credited double A-side titles and groups repeated entries using the title and lead artist. It keeps the earliest recorded top-ten entry and the highest score among records with that date. Covers by different artists can appear separately. Reissues, name changes and variations in credits can affect matches.

The four columns in `hits.tsv` are chart entry date (YYYY-MM-DD), track title, artist credit and SoYes score. The file uses UTF-8 with tabs and no header. To refresh the source cache from the current editions of the pages below, run `python3 build_hits.py --refresh` from an empty working directory containing the script. It requires Python 3, lxml, curl and an English date locale. Run `python3 build_hits.py` to rebuild from an existing cache. Revisions to source data can change the results.

## Attribution and licence

The UK top-ten reference is adapted from Wikipedia contributors, “List of UK top-ten singles in …” on English Wikipedia, under [Creative Commons Attribution-ShareAlike 4.0 International](https://creativecommons.org/licenses/by-sa/4.0/). The modified data in hits.tsv is made available under that same licence. The annual pages below link to their contributors through the page histories. This attribution covers the reference data separately from the SoYes application. The source data and derived scores are supplied without warranty.

## Annual sources

* [1952](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1952) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1367410337)
* [1953](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1953) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1382890572)
* [1954](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1954) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1332423925)
* [1955](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1955) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1350656301)
* [1956](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1956) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1360640507)
* [1957](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1957) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1386460745)
* [1958](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1958) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1372004398)
* [1959](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1959) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1341317805)
* [1960](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1960) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1383439786)
* [1961](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1961) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1383486953)
* [1962](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1962) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1371427131)
* [1963](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1963) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1388558762)
* [1964](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1964) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1388558993)
* [1965](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1965) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1357036920)
* [1966](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1966) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1370147214)
* [1967](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1967) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1375863300)
* [1968](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1968) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1390639216)
* [1969](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1969) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1390639518)
* [1970](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1970) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1348529531)
* [1971](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1971) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1367939510)
* [1972](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1972) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1349040524)
* [1973](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1973) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1349148219)
* [1974](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1974) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1343106101)
* [1975](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1975) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1371428949)
* [1976](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1976) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1375358512)
* [1977](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1977) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1349908674)
* [1978](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1978) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1350150812)
* [1979](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1979) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1365147220)
* [1980](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1980) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1350451249)
* [1981](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1981) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1352918485)
* [1982](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1982) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1327065227)
* [1983](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1983) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1355574272)
* [1984](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1984) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1389051855)
* [1985](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1985) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1334347356)
* [1986](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1986) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1372604260)
* [1987](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1987) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1365827086)
* [1988](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1988) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1343351179)
* [1989](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1989) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1353218674)
* [1990](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1990) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1365322603)
* [1991](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1991) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1353995787)
* [1992](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1992) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1377894765)
* [1993](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1993) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1371359032)
* [1994](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1994) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1355915283)
* [1995](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1995) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1378419007)
* [1996](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1996) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1390002400)
* [1997](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1997) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1382882077)
* [1998](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1998) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1390007547)
* [1999](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_1999) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1383687085)
* [2000](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2000) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1388616075)
* [2001](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2001) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1367000700)
* [2002](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2002) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1388596882)
* [2003](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2003) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1384569465)
* [2004](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2004) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1388616087)
* [2005](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2005) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1372542314)
* [2006](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2006) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1387918492)
* [2007](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2007) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1370354577)
* [2008](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2008) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1370376161)
* [2009](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2009) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1348290588)
* [2010](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2010) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1311470087)
* [2011](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2011) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1381981824)
* [2012](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2012) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1355591872)
* [2013](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2013) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1391036834)
* [2014](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2014) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1345075204)
* [2015](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2015) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1360690084)
* [2016](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2016) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1356457644)
* [2017](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2017) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1337473464)
* [2018](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2018) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1311697587)
* [2019](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2019) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1378622253)
* [2020](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2020) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1383421700)
* [2021](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2021) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1367005817)
* [2022](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2022) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1372994776)
* [2023](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2023) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1360288385)
* [2024](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2024) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1364682570)
* [2025](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2025) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1389628644)
* [2026](https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_2026) · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/1390962195)
