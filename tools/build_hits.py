#!/usr/bin/env python3
"""Prepare a local, title-matched UK hit index. Requires Python 3, lxml and curl.
Run in an empty directory with this script or reuse the cached annual pages.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime,date
from pathlib import Path
import locale, re, subprocess, time, unicodedata
from collections import Counter
from lxml import html

locale.setlocale(locale.LC_TIME,'C')
CACHE=Path('cache')
BASE='https://en.wikipedia.org/wiki/List_of_UK_top-ten_singles_in_'
FIRST=1952
LAST=2026
AS_OF=date(2026,12,12)
def download(year):
    target=CACHE/f'{year}.html'
    if target.exists(): return
    part=target.with_suffix('.part')
    time.sleep(.8)
    try:
        subprocess.run(['curl','--max-time','22','-fsSL','--compressed',
                        '-A','SoYes-Music-Index/1.0 (local Android music discovery, annual metadata)',
                        BASE+str(year),'-o',str(part)],check=True)
        if part.stat().st_size < 15000: raise ValueError("Incomplete page")
        part.replace(target)
        print(year,target.stat().st_size,flush=True)
    except Exception as exc:
        print(year,"skipped",str(exc),flush=True)
        part.unlink(missing_ok=True)
def fetch_all():
    CACHE.mkdir(exist_ok=True)
    order=[1981,1990,2025,2026,1998,1975,1965,1952]
    with ThreadPoolExecutor(2) as pool:
        list(pool.map(download,order+[y for y in list(range(1980,LAST+1))+list(range(1979,FIRST-1,-1)) if y not in order]))

# Respect rowspans in the source for both shared dates and shared artists.
def table_rows(table):
    carries={}
    for tr in table.xpath('.//tr'):
        cells=tr.xpath('./td|./th')
        if len(cells)<2 or not tr.xpath('./td'):
            carries={}
            continue
        row={k:v for k,(n,v) in carries.items()}
        carries={k:(n-1,v) for k,(n,v) in carries.items() if n>1}
        j=0
        for cell in cells:
            while j in row: j+=1
            value=' '.join(cell.text_content().replace('\u200b','').split())
            for _ in range(int(cell.get('colspan','1'))):
                row[j]=value
                count=int(cell.get('rowspan','1'))
                if count>1: carries[j]=(count-1,value)
                j+=1
        yield [row.get(i,'') for i in range(max(row)+1)]

def tidy(name):
    name=re.sub(r'\[([A-Z]|[A-Z]{2,5}|[0-9]+)\]', '', name)
    name=re.sub(r'\(#\s*[0-9]+\)', '', name)
    return ' '.join(name.replace('‡','').replace('♦','').replace('†','').split()).strip()

def songs(title):
    # A double A-side is two separate titles in most music libraries.
    title=tidy(title).replace('Say Goodbye/"Love', 'Say Goodbye"/"Love')
    return [t.strip().strip('"“”') for t in re.split(r'["”]\s*[/⁄]\s*["“]',title) if t.strip()]

def yearly(year):
    target=CACHE/f'{year}.html'
    doc=html.fromstring(target.read_text(encoding='utf-8'))
    rev=doc.xpath('//a[contains(@href,"oldid")]/@href')
    if rev:
        rev=re.findall(r'oldid=(\d+)',rev[0])
    for element in doc.xpath('//style|//sup|//script|//span[@style="display:none"]'):
        element.drop_tree()
    tables=[t for t in doc.xpath('//table[contains(@class,"wikitable")]')
            if 'entered' in t.xpath('.//tr')[0].text_content().lower() and
               'peak' in t.xpath('.//tr')[0].text_content().lower() and
               'single' in t.xpath('.//tr')[0].text_content().lower()]
    if len(tables)!=1:
        raise ValueError(f'Unexpected source format in {year}')
    records=[]
    for row in table_rows(tables[0]):
        try:
            entry,weeks,title,artist,peak,_,_=row
            entered=datetime.strptime(entry.strip(),'%d %B %Y').date()
            weeks=int(re.match(r'\d+',weeks)[0])
            peak=int(re.match(r'\d+',peak)[0])
            assert 1<=peak<=10 and 1<=weeks<=140
            assert artist and title
        except (AttributeError,TypeError,ValueError,AssertionError):
            raise ValueError(f'Unexpected fields in {year}: {row}')
        if entered>AS_OF:continue
        for song in songs(title):
            score=10*(11-peak)+6*min(weeks,20)
            records.append((entered.isoformat(), song, tidy(artist), score))
    return records,rev[0] if rev else ''

def normal(value):
    return ''.join(c for c in unicodedata.normalize('NFKD',value.casefold()) if c.isalnum())

def identity(title,artist):
    # Ignore differences in feature credits and punctuation across chart years.
    lead=re.split(r'\s+(?:featuring|feat[.]?)\s+',artist.casefold(),maxsplit=1)[0]
    lead=re.sub(r'^the ', '', lead).replace(' and ',' & ')
    return normal(title),normal(lead)

def document(revisions,items):
    first,last=min(row[0] for row in items.values()),max(row[0] for row in items.values())
    notes=f"""# UK hits reference

SoYes uses this offline data file to find music already in a Sonos library. The index contains {len(items):,} title and artist matches. Its earliest recorded UK top-ten entry is {first} and its latest is {last}. The 2026 collection is partial. Entries describe chart appearances. Original releases may be earlier. Tracks that never reached the top ten will be missing.

## Ranking

SoYes assigns each track 10 points for each place above 11th at its peak, plus 6 points for each week in the UK top ten, up to 20 weeks. For example, a track reaching second place and spending five weeks in the top ten scores 120. This is a SoYes ranking, independent of sales totals or current streaming counts.

## Changes and format

The reference combines factual fields from annual tables. SoYes normalises whitespace, removes footnotes, splits separately credited double A-side titles and groups repeated entries using the title and lead artist. It keeps the earliest recorded top-ten entry and the highest score among records with that date. Covers by different artists can appear separately. Reissues, name changes and variations in credits can affect matches.

The four columns in `hits.tsv` are chart entry date (YYYY-MM-DD), track title, artist credit and SoYes score. The file uses UTF-8 with tabs and no header. To refresh the source cache from the current editions of the pages below, run `python3 build_hits.py --refresh` from an empty working directory containing the script. It requires Python 3, lxml, curl and an English date locale. Run `python3 build_hits.py` to rebuild from an existing cache. Revisions to source data can change the results.

## Attribution and licence

The UK top-ten reference is adapted from Wikipedia contributors, “List of UK top-ten singles in …” on English Wikipedia, under [Creative Commons Attribution-ShareAlike 4.0 International](https://creativecommons.org/licenses/by-sa/4.0/). The modified data in hits.tsv is made available under that same licence. The annual pages below link to their contributors through the page histories. This attribution covers the reference data separately from the SoYes application. The source data and derived scores are supplied without warranty.

## Annual sources

"""
    for year,rev in revisions.items():
        url=BASE+str(year)
        notes+=f'* [{year}]({url})'
        if rev: notes+=f' · [source revision](https://en.wikipedia.org/wiki/Special:PermanentLink/{rev})'
        notes+='\n'
    Path('SOURCES.md').write_text(notes,encoding='utf-8')

def verify(items):
    totals=Counter(int(item[0][:4]) for item in items.values())
    for year in range(FIRST,LAST+1):
        if totals[year] < 12: raise ValueError(f'Incomplete chart coverage in {year}')
    for entry,title,artist,score in items.values():
        if not entry or not title or not artist or not 16<=score<=220:
            raise ValueError((entry,title,artist,score))
        if any(ch in title+artist for ch in '\t\n\r{}†‡♦'):
            raise ValueError((entry,title,artist,score))
    # Separate covers, A-sides, an annual re-entry and representative decade hits.
    for title,artist,year in [
            ('Hey Jude','The Beatles',1968),
            ('Bohemian Rhapsody','Queen',1975),
            ('Relax','Frankie Goes to Hollywood',1984),
            ('Last Christmas','Wham!',1984),
            ('Love Is All Around','The Troggs',1967),
            ('Love Is All Around','Wet Wet Wet',1994),
            ('Wonderwall','Oasis',1995),
            ('Tragedy','Steps',1998),
            ('Heartbeat','Steps',1998),
            ('Crazy in Love','Beyoncé',2003),
            ('Rolling in the Deep','Adele',2011),
            ('Flowers','Miley Cyrus',2023)]:
        if items[identity(title,artist)][0][:4]!=str(year):
            raise ValueError(f'Check entry year for {artist} / {title}')

def build(partial=False):
    items, revisions={},{}
    for year in range(FIRST,LAST+1):
        if not (CACHE/f'{year}.html').exists() and partial:continue
        records,rev=yearly(year)
        revisions[year]=rev
        print(year,len(records),rev)
        for row in records:
            key=identity(row[1],row[2])
            previous=items.get(key)
            if (previous is None or row[0]<previous[0] or
                    (row[0]==previous[0] and row[3]>previous[3])):
                items[key]=row
    if not partial: verify(items)
    out=''.join('\t'.join(map(str,row))+'\n' for row in sorted(items.values()))
    path=Path('sample.tsv' if partial else 'hits.tsv')
    path.write_text(out,encoding='utf-8')
    if not partial: document(revisions,items)
    print('Wrote',len(items),'records')
    return revisions

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--refresh',action='store_true',help='Download missing annual source tables')
    parser.add_argument('--sample',action='store_true',help='Parse the available cached pages only')
    args=parser.parse_args()
    if args.refresh:fetch_all()
    build(args.sample)
