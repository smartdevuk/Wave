package uk.smartdev.wave;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import java.util.*;

/** A signed-out catalogue and VOD source. All requests run off the UI thread.
 * The unofficial YouTube endpoint can change independently of the player. */
final class YouTube {
    static final int MAX_DELAY=7000;
    static String setting(String id){return "webPictureDelay:"+id;}
    static int clamp(int n){return Math.min(MAX_DELAY,SyncClock.clamp(n));}

    private static final String ENDPOINT="https://www.youtube.com/youtubei/v1/";
    private static final String WEB="2.20260903.01.00";
    static final String UA="com.google.visionos.youtube/1.02 (RealityDevice17,1; U; CPU visionOS 26_5 like Mac OS X; GB)";
    private static final SecureRandom random=new SecureRandom();
    private static final Playback playback=new Playback(YouTube::api,TrackSource::request,SystemClock::elapsedRealtime);
    private static final String SIGN_IN="YouTube needs a sign-in for this video or connection. SoYes plays public videos signed out.";
    private static final String STREAM_ERROR="YouTube declined this stream. Your room hasn’t changed. Try again later or choose another video.";
    static final String UNSUPPORTED="This video has no supported public MP4 stream. Try a different video.";
    static class Problem extends IOException {
        Problem(String message){super(message);}
    }
    // Only a refused media range on an otherwise playable result can
    // trigger a fresh lookup. Metadata refusals and rate limits are final.
    static final class StreamRefused extends Problem {
        StreamRefused(){super(STREAM_ERROR);}
    }
    static boolean canRetry(Exception problem){
        return !(problem instanceof Problem)||problem instanceof StreamRefused;
    }
    static String explain(Exception e){
        return e instanceof Problem?e.getMessage():"YouTube didn’t respond. Check your connection and try again.";
    }
    static final class Hit {
        final String id,title,author,duration;
        Hit(String id,String title,String author,String duration){
            this.id=id;this.title=title;this.author=author;this.duration=duration;
        }
    }
    static final class Movie {
        final Track video,audio;
        final String title,author,quality;
        final int offset;
        Movie(Track video,Track audio,String title,String author,String quality,int seconds){
            this.video=video;this.audio=audio;this.title=title;this.author=author;this.quality=quality;
            offset=seconds>0&&seconds<video.duration/1000?seconds*1000:0;
        }
    }
    static final class Track {
        final String url,type;
        final long size;
        final int duration;
        // A late read from an old video must not invalidate a newer session.
        private Guest guest;
        void refused(){if(guest!=null)guest.refused=true;}
        Track(String url,String type,long size,int duration){this.url=url;this.type=type;this.size=size;this.duration=duration;}
    }

    private static String nonce(int count){
        byte[] bytes=new byte[count];random.nextBytes(bytes);
        return Base64.encodeToString(bytes,Base64.NO_PADDING|Base64.NO_WRAP|Base64.URL_SAFE);
    }
    private static byte[] read(HttpURLConnection conn,int limit)throws IOException{
        int status=conn.getResponseCode();
        if(status==429)throw new Problem("YouTube has paused requests from this connection. Try again later.");
        if(status==403)throw new Problem(SIGN_IN);
        if(status!=200||conn.getContentLengthLong()>limit)throw new IOException();
        try(InputStream in=conn.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[16384];
            int n;
            while((n=in.read(buf))!=-1){
                if(Thread.currentThread().isInterrupted()||out.size()+n>limit)throw new IOException();
                out.write(buf,0,n);
            }
            return out.toByteArray();
        }
    }
    private static HttpURLConnection connect(String address)throws IOException{
        HttpURLConnection c=(HttpURLConnection)new URL(address).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);c.setConnectTimeout(6500);c.setReadTimeout(8500);
        c.setRequestProperty("User-Agent","SoYes/3.5");
        return c;
    }
    private static JSONObject api(String method,JSONObject params,String session)throws IOException,JSONException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        boolean play="player".equals(method);
        JSONObject client=new JSONObject().put("hl","en").put("gl","GB");
        if(play){
            client.put("clientName","VISIONOS").put("clientVersion","1.02")
                .put("platform","MOBILE").put("clientScreen","WATCH").put("utcOffsetMinutes",0)
                .put("deviceMake","Apple").put("deviceModel","RealityDevice17,1")
                .put("osName","visionOS").put("osVersion","26.5.23O471");
        }else client.put("clientName","WEB").put("clientVersion",WEB);
        if(!session.isEmpty())client.put("visitorData",session);
        params.put("context",new JSONObject().put("client",client));
        HttpURLConnection c=connect(ENDPOINT+method+"?prettyPrint=false");
        try{
            c.setRequestMethod("POST");c.setDoOutput(true);
            c.setRequestProperty("Content-Type","application/json");
            if(play){
                c.setRequestProperty("User-Agent",UA);
                c.setRequestProperty("X-YouTube-Client-Name","101");
                c.setRequestProperty("X-YouTube-Client-Version","1.02");
            }
            if(!session.isEmpty())c.setRequestProperty("X-Goog-Visitor-Id",session);
            byte[] body=params.toString().getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(body.length);
            try(OutputStream out=c.getOutputStream()){out.write(body);}
            return new JSONObject(new String(read(c,6<<20),StandardCharsets.UTF_8));
        }finally{c.disconnect();}
    }
    static Bitmap cover(String id)throws IOException{
        if(!VideoLinks.ID.matcher(id).matches())throw new IOException();
        HttpURLConnection c=connect("https://i.ytimg.com/vi/"+id+"/mqdefault.jpg");
        try {
            byte[] data=read(c,384*1024);
            BitmapFactory.Options bounds=new BitmapFactory.Options();
            bounds.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(data,0,data.length,bounds);
            if(bounds.outWidth<=0||bounds.outWidth>640||bounds.outHeight<=0||bounds.outHeight>480)return null;
            return BitmapFactory.decodeByteArray(data,0,data.length);
        }finally{c.disconnect();}
    }
    private static String name(String s){
        s=s.trim().replaceAll("\\s+"," ");
        return s.length()>180?s.substring(0,180)+"…":s;
    }
    private static String text(JSONObject obj,String key){
        JSONObject o=obj.optJSONObject(key);
        if(o==null)return "";
        if(o.has("simpleText"))return name(o.optString("simpleText",""));
        JSONArray runs=o.optJSONArray("runs");
        if(runs==null)return "";
        StringBuilder b=new StringBuilder();
        for(int i=0;i<runs.length()&&b.length()<190;i++){
            JSONObject r=runs.optJSONObject(i);
            if(r!=null)b.append(r.optString("text",""));
        }
        return name(b.toString());
    }
    static List<Hit> search(String q)throws Exception{
        // A working catalogue response says nothing about media access.
        JSONObject data=api("search",new JSONObject().put("query",q).put("params","EgIQAQ%3D%3D"),"");
        if(!data.has("contents"))throw new IOException();
        return hits(data);
    }
    static List<Hit> hits(JSONObject data){
        Map<String,Hit> items=new LinkedHashMap<>();
        collect(data,items,0);
        return new ArrayList<>(items.values());
    }
    private static final String[] SHELVES={"contents","twoColumnSearchResultsRenderer","primaryContents",
            "sectionListRenderer","itemSectionRenderer","richItemRenderer","content"};
    private static void collect(Object node,Map<String,Hit> items,int depth){
        if(depth>16||items.size()>=20)return;
        if(node instanceof JSONArray){
            JSONArray rows=(JSONArray)node;
            for(int i=0;i<rows.length()&&items.size()<20;i++)collect(rows.opt(i),items,depth+1);
        }else if(node instanceof JSONObject){
            JSONObject obj=(JSONObject)node;
            JSONObject video=obj.optJSONObject("videoRenderer");
            if(video==null){
                for(String key:SHELVES)if(obj.has(key))collect(obj.opt(key),items,depth+1);
                return;
            }
            String id=video.optString("videoId","");
            if(items.containsKey(id)||!VideoLinks.ID.matcher(id).matches())return;
            String title=text(video,"title"),by=text(video,"ownerText"),duration=text(video,"lengthText");
            if(by.isEmpty())by=text(video,"longBylineText");
            if(!title.isEmpty()&&!duration.isEmpty()&&duration.length()<18)
                items.put(id,new Hit(id,title,by,duration));
        }
    }
    interface Endpoint {
        JSONObject post(String method,JSONObject params,String visitor)throws IOException,JSONException;
    }

    private static final class Guest {
        final String id;
        final long until;
        volatile boolean refused;
        Guest(String id,long until){this.id=id;this.until=until;}
    }

    /** Reuse a playback session only after both streams prove seekable.
     * Search, covers and the foreground player never wait for this lock. */
    static final class Playback {
        static final long LIFETIME=4*60*60*1000L;
        private final ReentrantLock opening=new ReentrantLock();
        private final Endpoint endpoint;
        private final TrackSource.Fetch fetch;
        private final LongSupplier now;
        private Guest verified;
        Playback(Endpoint endpoint,TrackSource.Fetch fetch,LongSupplier now){
            this.endpoint=endpoint;this.fetch=fetch;this.now=now;
        }
        private static void checkCancelled()throws InterruptedIOException{
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        }
        private Guest begin()throws IOException,JSONException{
            checkCancelled();
            JSONObject data=endpoint.post("visitor_id",new JSONObject(),"");
            JSONObject ctx=data.optJSONObject("responseContext");
            Object raw=ctx==null?null:ctx.opt("visitorData");
            if(!(raw instanceof String))throw new IOException();
            String id=(String)raw;
            if(id.isEmpty()||id.length()>4096)throw new IOException();
            for(int i=0;i<id.length();i++){
                if(id.charAt(i)<33||id.charAt(i)>126)throw new IOException();
            }
            // The visitor response escapes Base64 padding. The player expects
            // the raw value in both places. Form decoding would corrupt '+'.
            id=id.replace("%3D","=").replace("%3d","=");
            return new Guest(id,now.getAsLong()+LIFETIME);
        }
        Movie open(VideoLinks link,int preferredHeight,Runnable reconnecting)throws Exception{
            opening.lockInterruptibly();
            try{
                Guest session=verified;
                if(session==null||session.refused||now.getAsLong()>=session.until){
                    verified=null;
                    session=begin();
                }
                for(int attempt=0;;attempt++){
                    checkCancelled();
                    JSONObject data=endpoint.post("player",new JSONObject().put("videoId",link.id)
                            .put("contentPlaybackNonce",nonce(12)).put("t",nonce(9)),session.id);
                    Movie m=select(data,link,preferredHeight);
                    m.video.guest=m.audio.guest=session;
                    checkCancelled();
                    try{
                        TrackSource.probe(m.video,m.audio,fetch);
                    }catch(StreamRefused refused){
                        // Both URLs belong to this response. Discard the pair,
                        // even if only one failed, and never retry indefinitely.
                        session.refused=true;
                        verified=null;
                        if(attempt!=0)throw refused;
                        checkCancelled();
                        reconnecting.run();
                        Guest fresh=begin();
                        if(fresh.id.equals(session.id))throw refused;
                        session=fresh;
                        continue;
                    }
                    checkCancelled();
                    verified=session;
                    return m;
                }
            }finally{opening.unlock();}
        }
    }
    static Movie open(VideoLinks link,int preferredHeight,Runnable reconnecting)throws Exception{
        return playback.open(link,preferredHeight,reconnecting);
    }
    static boolean trusted(String address){
        try{
            URI u=new URI(address);
            String host=u.getHost();
            return "https".equalsIgnoreCase(u.getScheme())&&u.getRawUserInfo()==null&&u.getPort()==-1&&
                    host!=null&&host.equalsIgnoreCase(u.getRawAuthority())&&host.toLowerCase(Locale.ROOT).endsWith(".googlevideo.com")&&
                    "/videoplayback".equals(u.getRawPath())&&u.getFragment()==null;
        }catch(Exception e){return false;}
    }
    private static Track track(JSONObject f,String type){
        String address=f.optString("url","");
        long size=f.optLong("contentLength",0),ms=f.optLong("approxDurationMs",0);
        if(!trusted(address)||size<=0||size>(64L<<30)||ms<=0||ms>86400000||f.has("drmFamilies"))return null;
        return new Track(address,type,size,(int)ms);
    }
    static Movie select(JSONObject data,VideoLinks link,int limit)throws Exception{
        String status=data.getJSONObject("playabilityStatus").optString("status","");
        if(status.equals("LOGIN_REQUIRED"))throw new Problem(SIGN_IN);
        if(!status.equals("OK"))throw new Problem("YouTube cannot play this video here. Try another public video.");
        JSONObject details=data.getJSONObject("videoDetails");
        if(details.optBoolean("isLive"))throw new Problem("Live broadcasts don’t have a fixed timeline. Choose a recorded video.");
        if(!link.id.equals(details.optString("videoId","")))throw new Problem(UNSUPPORTED);
        JSONObject streams=data.optJSONObject("streamingData");
        if(streams==null)throw new Problem(UNSUPPORTED);
        JSONArray all=streams.optJSONArray("adaptiveFormats");
        Track picture=null,sound=null;
        int best=0,audioScore=0;
        String quality="";
        for(int i=0;all!=null&&i<all.length();i++){
            JSONObject f=all.getJSONObject(i);
            String type=f.optString("mimeType","");
            if(type.startsWith("video/mp4;")&&type.contains("avc1.")){
                int w=f.optInt("width",0),h=f.optInt("height",0);
                if(w<1||h<1||Math.max(w,h)>1920||Math.min(w,h)>1080)continue;
                int shortSide=Math.min(w,h);
                int score=shortSide<=limit?2000+shortSide:2000-shortSide;
                Track t=track(f,"video/mp4");
                if(score>best&&t!=null){
                    picture=t;best=score;quality=f.optString("qualityLabel",shortSide+"p");
                }
            }else if(type.startsWith("audio/mp4;")&&type.contains("mp4a.40.")&&f.optInt("audioChannels",2)<=2){
                JSONObject info=f.optJSONObject("audioTrack");
                int score=1+Math.min(1000000,f.optInt("bitrate",0));
                if(info==null||info.optString("id","").isEmpty())score+=2000000;
                if(info!=null&&info.optBoolean("audioIsDefault"))score+=4000000;
                if(!f.optBoolean("isDrc"))score+=1000000;
                Track t=track(f,"audio/mp4");
                if(t!=null&&score>audioScore){sound=t;audioScore=score;}
            }
        }
        if(sound==null||picture==null||Math.abs(picture.duration-sound.duration)>=2000){
            all=streams.optJSONArray("formats");
            sound=picture=null;
            for(int i=0;all!=null&&i<all.length();i++){
                JSONObject f=all.getJSONObject(i);
                String mime=f.optString("mimeType","");
                if(!mime.startsWith("video/mp4;")||!mime.contains("avc1.")||!mime.contains("mp4a.40."))continue;
                sound=picture=track(f,"video/mp4");
                if(sound!=null){quality=f.optString("qualityLabel","");break;}
            }
        }
        if(picture==null||sound==null)throw new Problem(UNSUPPORTED);
        return new Movie(picture,sound,name(details.optString("title","YouTube")),
                name(details.optString("author","")),quality,link.seconds);
    }
}
