package uk.smartdev.wave;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.Locale;

/** Canonical links for the in-app viewer. Shared text never starts a room. */
final class VideoLinks {
    static final String HOME="https://m.youtube.com/";
    static final String WATCH=HOME+"watch?v=";
    static String shared(String text){
        if(text==null||text.length()>2048)return null;
        for(String word:text.trim().split("\\s+")){
            if(!word.startsWith("https://")&&!word.startsWith("http://"))continue;
            String url=address(word);
            if(url!=null&&url.startsWith(WATCH))return url;
        }
        return null;
    }
    static String origin(String value){
        if(value==null)return null;
        try{
            URI u=new URI(value);
            if(!"https".equalsIgnoreCase(u.getScheme())||u.getRawUserInfo()!=null||u.getPort()!=-1)return null;
            String host=u.getHost();
            if("m.youtube.com".equals(host)||"www.youtube.com".equals(host)||"youtube.com".equals(host))return "https://"+host;
        }catch(Exception bad){}
        return null;
    }
    // Consent pages can display their choices. They never receive a media port.
    static boolean canOpen(String value){
        if(origin(value)!=null)return true;
        try{
            URI u=new URI(value);
            return "https".equals(u.getScheme())&&u.getRawUserInfo()==null&&u.getPort()==-1&&
                ("consent.youtube.com".equals(u.getHost())||"consent.google.com".equals(u.getHost()));
        }catch(Exception bad){return false;}
    }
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
