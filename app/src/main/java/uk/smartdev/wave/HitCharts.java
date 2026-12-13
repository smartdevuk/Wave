package uk.smartdev.wave;

import android.content.Context;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import org.json.*;
import uk.smartdev.wave.ChartMatch.Song;

/** The only external request is for the same public UK list for every listener. */
final class HitCharts {
    static final String[] PERIODS={"1990s","1980s","2000s","2010s","2020s","1970s","1960s","1950s",
            "All eras","UK now","New · 1 yr","New · 5 yrs"};
    static final int LIVE=9;
    static final String FEED="https://rss.marketingtools.apple.com/api/v2/gb/music/most-played/100/songs.json";
    static final class Ranking {
        final List<Song> songs;
        final String note;
        Ranking(List<Song> list,String note){songs=list;this.note=note;}
    }
    private static final class Hit {
        final int score;
        final Song song;
        Hit(String artist,String title,int value){song=new Song(title,artist);score=value;}
    }
    static Ranking read(Context context,int period) throws IOException {
        return read(context,period,false);
    }
    static Ranking read(Context context,int period,boolean refresh) throws IOException {
        if(period<0 || period>=PERIODS.length)throw new IOException("Choose a chart.");
        if(period>=LIVE) return current(context,period,refresh);
        String prefix=period==8?"":PERIODS[period].substring(0,3);
        try(InputStream stream=context.getAssets().open("charts/hits.tsv")){
            return archive(stream,prefix);
        }
    }
    static Ranking archive(InputStream stream,String prefix) throws IOException {
        ArrayList<Hit> hits=new ArrayList<>();
        try(BufferedReader reader=new BufferedReader(new InputStreamReader(stream,StandardCharsets.UTF_8))) {
            String row;
            while((row=reader.readLine())!=null){
                if(!row.startsWith(prefix))continue;
                String[] f=row.split("\t");
                if(f.length!=4 || f[1].isEmpty() || f[2].isEmpty())continue;
                try {hits.add(new Hit(f[2],f[1],Integer.parseInt(f[3])));}
                catch(NumberFormatException ignored){}
            }
        }
        hits.sort((a,b)->Integer.compare(b.score,a.score));
        List<Song> sorted=new ArrayList<>(hits.size());
        for(Hit hit:hits) sorted.add(hit.song);
        if(sorted.isEmpty())throw new IOException("No chart entries were found for this period.");
        return new Ranking(sorted,"UK Top 10 by peak and weeks on chart · SoYes ranking");
    }
    /** Share one validated response between the three current UK chart filters. */
    private static Ranking current(Context c,int period,boolean refresh)throws IOException {
        File file=new File(c.getCacheDir(),"gb-top-songs.json");
        long age=System.currentTimeMillis()-file.lastModified();
        LocalDate today=LocalDate.now();
        Ranking saved=null;
        if(age>=0 && age<7L*86400000 && file.length()>0 && file.length()<=1500000){
            try{
                saved=live(new String(java.nio.file.Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8),period,today);
            }catch(IOException ignored){}
        }
        if(!refresh && saved!=null && age<4*3600000L)return saved;
        try{
            String body=fetch();
            Ranking result=live(body,period,today);
            if(!Thread.currentThread().isInterrupted()){
                android.util.AtomicFile cache=new android.util.AtomicFile(file);
                FileOutputStream output=null;
                try{output=cache.startWrite();output.write(body.getBytes(StandardCharsets.UTF_8));cache.finishWrite(output);}
                catch(IOException e){if(output!=null)cache.failWrite(output);}
            }
            return result;
        }catch(IOException failure){
            if(saved==null || Thread.currentThread().isInterrupted())throw failure;
            return new Ranking(saved.songs,saved.note+" · Saved chart from "+
                    java.time.Instant.ofEpochMilli(file.lastModified()).atZone(java.time.ZoneId.systemDefault()).toLocalDate());
        }
    }
    private static String fetch() throws IOException {
        HttpURLConnection c=(HttpURLConnection)new URL(FEED).openConnection();
        c.setConnectTimeout(6500);c.setReadTimeout(9500);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Accept","application/json");
        c.setRequestProperty("User-Agent","SoYes/3.2.0 Android");
        try {
            if(c.getResponseCode()!=200)throw new IOException("The UK chart is unavailable. Try a decade or try later.");
            try(InputStream input=c.getInputStream(); ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] chunk=new byte[8192];int n;
                while((n=input.read(chunk))!=-1){
                    if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                    if(out.size()+n>1500000)throw new IOException("Unexpected UK chart response.");
                    out.write(chunk,0,n);
                }
                return out.toString("UTF-8");
            }
        } finally {c.disconnect();}
    }
    static Ranking live(String text,int period,LocalDate today) throws IOException {
        int years=period==LIVE?0:period==LIVE+1?1:5;
        List<Song> rows=new ArrayList<>();
        try{
            JSONArray songs=new JSONObject(text).getJSONObject("feed").getJSONArray("results");
            for(int i=0;i<Math.min(100,songs.length());i++){
                JSONObject item=songs.getJSONObject(i);
                String title=item.optString("name"),artist=item.optString("artistName");
                if(title.isEmpty() || artist.isEmpty())continue;
                if(years>0) {
                    LocalDate date;
                    try { date=LocalDate.parse(item.optString("releaseDate")); }
                    catch(java.time.DateTimeException malformed){continue;}
                    if(date.isBefore(today.minusYears(years)) || date.isAfter(today))continue;
                }
                rows.add(new Song(title,artist));
            }
        } catch(JSONException malformed){throw new IOException("Couldn’t read the current chart.");}
        if(rows.isEmpty())throw new IOException("No songs found in this chart. Try another period.");
        return new Ranking(rows,"Apple Music UK Top 100"+(years==0?" · Current":" · Released in the last "+(years==1?"year":"5 years")));
    }
    private HitCharts(){}
}
