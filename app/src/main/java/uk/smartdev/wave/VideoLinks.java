package uk.smartdev.wave;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.Locale;

/** Produce only fixed YouTube destinations. Never pass raw text as an Intent. */
final class VideoLinks {
    static final String HOME="https://www.youtube.com/";
    static final String WATCH=HOME+"watch?v=";
    static final String ADIOS="uk.smartdev.port22.video";
    static String address(String input){
        String q=input.trim();
        if(q.length()>300||q.indexOf('\n')>=0||q.indexOf('\r')>=0||q.indexOf('\0')>=0)return null;
        if(q.isEmpty())return HOME;
        String lower=q.toLowerCase(Locale.ROOT);
        for(String host:new String[]{"youtube.com/","www.youtube.com/","m.youtube.com/","music.youtube.com/","youtu.be/"})
            if(lower.startsWith(host)){q="https://"+q;break;}
        try{
            if(!q.contains("://")&&!q.startsWith("//"))return HOME+"results?search_query="+URLEncoder.encode(q,"UTF-8");
            URI u=new URI(q);
            if(!("http".equalsIgnoreCase(u.getScheme())||"https".equalsIgnoreCase(u.getScheme()))||
                    u.getHost()==null||u.getUserInfo()!=null||u.getPort()!=-1)return null;
            String host=u.getHost().toLowerCase(Locale.ROOT),path=u.getPath(),id=null;
            if(host.equals("youtu.be")&&path.startsWith("/"))id=path.substring(1);
            else if(host.equals("www.youtube.com")||host.equals("youtube.com")||host.equals("music.youtube.com")||host.equals("m.youtube.com")){
                if("/watch".equals(path)&&u.getRawQuery()!=null){
                    for(String pair:u.getRawQuery().split("&"))if(pair.startsWith("v=")){
                        id=URLDecoder.decode(pair.substring(2),"UTF-8");break;
                    }
                }else for(String prefix:new String[]{"/shorts/","/live/","/embed/"})
                    if(path.startsWith(prefix)){id=path.substring(prefix.length());break;}
            }
            return id!=null&&id.matches("[A-Za-z0-9_-]{11}")?WATCH+id:null;
        }catch(Exception bad){return null;}
    }
}
