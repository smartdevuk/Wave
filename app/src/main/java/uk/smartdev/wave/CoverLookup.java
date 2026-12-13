package uk.smartdev.wave;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.json.*;

/** Optional fallback for visible covers. Direct chart thumbnails never wait on a metadata search. */
final class CoverLookup {
    private static final long DAY=86400000L;
    private static final int MAX_IMAGE=2*1024*1024;
    private static final String AGENT="SoYes/3.1.0 ( https://github.com/smartdevuk/Wave )";
    private static long nextSearch;
    private static final Map<String,Long> retryAfter=new HashMap<>();
    private CoverLookup(){}

    private static File cacheFile(Context context,String key){
        File folder=new File(context.getCacheDir(),"album-covers");
        return new File(folder,UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString());
    }
    private static Bitmap cached(File file){
        long age=System.currentTimeMillis()-file.lastModified();
        if(file.isFile() && age>=0 && age<30*DAY && file.length()>0 && file.length()<=MAX_IMAGE){
            try{return decode(Files.readAllBytes(file.toPath()));}
            catch(IOException ignored){}
        }
        return null;
    }

    /** Only the chart worker calls this. URLs are fixed in the APK and validated
     * by PopularAlbums. No search parameters, paths from the library or redirects. */
    static Bitmap thumbnail(Context context,PopularAlbums.Cover cover,BooleanSupplier wanted){
        if(!wanted.getAsBoolean())return null;
        String url=cover.thumbnail;
        File file=cacheFile(context,url);
        Bitmap hit=cached(file);
        if(hit!=null)return hit;
        long now=android.os.SystemClock.elapsedRealtime();
        Long retry=retryAfter.get(url);
        if(retry!=null && retry>now)return null;
        try{
            byte[] bytes=get(new URL(url),Source.CHART,wanted);
            if(!wanted.getAsBoolean())return null;
            Bitmap art=decode(bytes);
            if(art!=null){
                save(file,bytes);
                retryAfter.remove(url);
                return art;
            }
        }catch(IOException ignored){}
        if(wanted.getAsBoolean())retryAfter.put(url,now+60000);
        return null;
    }

    static Bitmap find(Context context,String artist,String album,BooleanSupplier wanted){
        if(!wanted.getAsBoolean() || !valid(artist) || !valid(album))return null;
        artist=artist.trim();album=album.trim();
        if("Various Artists".equalsIgnoreCase(artist) || "Various".equalsIgnoreCase(artist) ||
                "Untitled".equalsIgnoreCase(album))return null;
        String key=(artist+"\n"+album).toLowerCase(Locale.ROOT);
        File file=cacheFile(context,key);
        long age=System.currentTimeMillis()-file.lastModified();
        if(file.isFile() && file.length()==0 && age>=0 && age<DAY)return null;
        Bitmap prior=cached(file);
        if(prior!=null)return prior;
        try{
            // Space MusicBrainz requests at least a second apart. A throttled
            // service can also put all lookups on a longer cooldown.
            long wait=nextSearch-System.nanoTime()/1000000L;
            if(wait>1100 || !wanted.getAsBoolean())return null;
            if(wait>0)Thread.sleep(wait);
            if(!wanted.getAsBoolean())return null;
            nextSearch=System.nanoTime()/1000000L+1050;
            String query="releasegroup:\""+album.replace("\"","\\\"")+"\" AND artist:\""+artist.replace("\"","\\\"")+"\"";
            URL search=new URL("https://musicbrainz.org/ws/2/release-group/?fmt=json&limit=5&query="+URLEncoder.encode(query,"UTF-8"));
            byte[] data=get(search,Source.SEARCH,wanted);
            String id=match(new JSONObject(new String(data,StandardCharsets.UTF_8)),artist,album);
            byte[] image=id==null?new byte[0]:get(new URL("https://coverartarchive.org/release-group/"+id+"/front-500"),Source.ARCHIVE,wanted);
            if(!wanted.getAsBoolean())return null;
            Bitmap result=decode(image);
            // Cache a definite miss or a validated thumbnail, never a timeout or an error page.
            if(result!=null || image.length==0)save(file,image);
            return result;
        }catch(InterruptedException stopped){Thread.currentThread().interrupt();}
        catch(IOException | JSONException ignored){}
        return null;
    }

    private static boolean valid(String value){
        if(value==null || value.length()>180 || value.indexOf('\\')>=0 || value.indexOf('@')>=0 ||
                value.contains("://") || value.indexOf('/')>=0 && !value.trim().equalsIgnoreCase("AC/DC"))return false;
        if(value.chars().anyMatch(Character::isISOControl) || value.codePoints().noneMatch(Character::isLetterOrDigit))return false;
        String s=value.trim().toLowerCase(Locale.ROOT);
        return !s.matches("<?unknown( album| artist)?>?|.*\\.(mp3|m4a|flac|ogg|wav|aiff|wma|aac)");
    }

    private static String match(JSONObject response,String artist,String title)throws JSONException{
        JSONArray groups=response.getJSONArray("release-groups");
        String fallback=null;
        for(int i=0;i<groups.length();i++){
            JSONObject group=groups.getJSONObject(i);
            if(!ChartMatch.exact(title,group.optString("title")))continue;
            String id=group.optString("id");
            if(!id.matches("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}"))continue;
            JSONArray credits=group.getJSONArray("artist-credit");
            StringBuilder by=new StringBuilder();
            for(int j=0;j<credits.length();j++){
                JSONObject part=credits.getJSONObject(j);
                by.append(part.has("name")?part.getString("name"):part.getJSONObject("artist").getString("name"))
                        .append(part.optString("joinphrase"));
            }
            if(!ChartMatch.exact(artist,by.toString()))continue;
            if("Album".equals(group.optString("primary-type")))return id;
            if(fallback==null)fallback=id;
        }
        return fallback;
    }

    private enum Source {SEARCH,ARCHIVE,CHART}
    private static byte[] get(URL url,Source source,BooleanSupplier wanted)throws IOException{
        boolean image=source!=Source.SEARCH;
        int limit=image?MAX_IMAGE:512*1024;
        for(int attempt=0;attempt<5;attempt++){
            // Only cover requests may redirect, and only within the archive.
            String host=url.getHost().toLowerCase(Locale.ROOT);
            if(!"https".equals(url.getProtocol()) || url.getUserInfo()!=null ||
                    url.getPort()!=-1 && url.getPort()!=443 ||
                    source==Source.ARCHIVE && !(host.equals("coverartarchive.org") || host.equals("archive.org") || host.endsWith(".archive.org")) ||
                    !wanted.getAsBoolean())throw new IOException();
            HttpURLConnection h=(HttpURLConnection)url.openConnection(Proxy.NO_PROXY);
            h.setInstanceFollowRedirects(false);h.setUseCaches(false);
            h.setConnectTimeout(4500);h.setReadTimeout(6500);
            h.setRequestProperty("User-Agent",AGENT);
            h.setRequestProperty("Accept",image?"image/*":"application/json");
            try{
                int code=h.getResponseCode();
                if(source==Source.ARCHIVE && code>=300 && code<400 && h.getHeaderField("Location")!=null){
                    url=new URL(url,h.getHeaderField("Location"));continue;
                }
                if(image && code==404)return new byte[0];
                if(source!=Source.CHART && (code==429 || code==503))nextSearch=System.nanoTime()/1000000L+60000;
                if(code!=200 || h.getContentLengthLong()>limit || !wanted.getAsBoolean())throw new IOException();
                try(InputStream in=h.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                    byte[] buffer=new byte[8192];
                    for(int count;(count=in.read(buffer))!=-1;){
                        if(out.size()+count>limit || !wanted.getAsBoolean())throw new IOException();
                        out.write(buffer,0,count);
                    }
                    if(out.size()==0)throw new IOException();
                    return out.toByteArray();
                }
            }finally{h.disconnect();}
        }
        throw new IOException();
    }

    private static Bitmap decode(byte[] data){
        if(data.length==0)return null;
        BitmapFactory.Options opt=new BitmapFactory.Options();
        opt.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(data,0,data.length,opt);
        if(Math.min(opt.outWidth,opt.outHeight)<1 || Math.max(opt.outWidth,opt.outHeight)>512)return null;
        return BitmapFactory.decodeByteArray(data,0,data.length);
    }

    private static synchronized void save(File file,byte[] data){
        File dir=file.getParentFile();
        if(!dir.isDirectory() && !dir.mkdirs())return;
        try{
            Files.write(file.toPath(),data);
            File[] entries=dir.listFiles();
            if(entries==null)return;
            Arrays.sort(entries,Comparator.comparingLong(File::lastModified).reversed());
            long total=0;
            for(int i=0;i<entries.length;i++){
                total+=entries[i].length();
                if(i>=128 || total>24*1024*1024L)entries[i].delete();
            }
        }catch(IOException ignored){file.delete();}
    }
}
