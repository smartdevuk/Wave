package uk.smartdev.wave;

import java.net.URI;
import java.net.URLDecoder;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parse the video identity locally. Input URLs are never fetched. */
final class VideoLinks {
    static final String WATCH="https://youtu.be/";
    static final Pattern ID=Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Pattern TIME=Pattern.compile("(?:(\\d{1,3})h)?(?:(\\d{1,5})m)?(?:(\\d{1,6})s?)?");
    final String id,query;
    final int seconds;

    VideoLinks(String id,String query,int seconds){this.id=id;this.query=query;this.seconds=seconds;}
    String link(){return WATCH+id+(seconds==0?"":"?t="+seconds);}
    static String shared(String text){
        if(text==null||text.length()>2048)return null;
        for(String word:text.trim().split("\\s+")){
            VideoLinks v=parse(word);
            if(v!=null&&v.id!=null)return v.link();
        }
        return null;
    }
    static boolean isLink(String s){
        String input=s.trim().toLowerCase(Locale.ROOT);
        for(String prefix:new String[]{"https://","http://","youtube.com/","www.youtube.com/","m.youtube.com/","music.youtube.com/","youtu.be/","www.youtube-nocookie.com/"})
            if(input.startsWith(prefix))return true;
        return false;
    }
    private static String param(URI uri,String name)throws Exception{
        if(uri.getRawQuery()==null)return "";
        for(String s:uri.getRawQuery().split("&"))
            if(s.startsWith(name+"="))return URLDecoder.decode(s.substring(name.length()+1),"UTF-8");
        return "";
    }
    static VideoLinks parse(String raw){
        if(raw==null)return null;
        String q=raw.trim();
        if(q.isEmpty()||q.length()>2048||q.indexOf('\n')>=0||q.indexOf('\r')>=0||q.indexOf('\0')>=0||q.indexOf('\\')>=0)return null;
        if(!isLink(q)){
            if(q.startsWith("//")||q.contains("://")||q.matches("(?i)^(?:www\\.|javascript:|data:|file:|intent:).*")||q.codePointCount(0,q.length())>300)return null;
            return new VideoLinks(null,q,0);
        }
        try{
            URI u=new URI(q.contains("://")?q:"https://"+q);
            if(u.getRawUserInfo()!=null||u.getPort()!=-1||u.getHost()==null||
                    !u.getHost().equalsIgnoreCase(u.getRawAuthority())||
                    !("https".equalsIgnoreCase(u.getScheme())||"http".equalsIgnoreCase(u.getScheme())))return null;
            String host=u.getHost().toLowerCase(Locale.ROOT),path=u.getPath(),id=null;
            if(path.endsWith("/"))path=path.substring(0,path.length()-1);
            if(host.equals("youtu.be")&&path.startsWith("/"))id=path.substring(1);
            else if(host.equals("www.youtube.com")||host.equals("youtube.com")||host.equals("music.youtube.com")||host.equals("m.youtube.com")||host.equals("www.youtube-nocookie.com")){
                if("/watch".equals(path))id=param(u,"v");
                else for(String prefix:new String[]{"/shorts/","/live/","/embed/"})
                    if(path.startsWith(prefix)){id=path.substring(prefix.length());break;}
            }
            if(id==null||!ID.matcher(id).matches())return null;
            String value=param(u,"t");
            if(value.isEmpty())value=param(u,"start");
            if(value.isEmpty()&&u.getFragment()!=null)value=u.getFragment().replaceFirst("^t=","");
            int seconds=0;
            Matcher t=TIME.matcher(value);
            if(t.matches()){
                for(int i=1;i<=3;i++)seconds=seconds*60+(t.group(i)==null?0:Integer.parseInt(t.group(i)));
            }
            return new VideoLinks(id,null,seconds);
        }catch(Exception bad){return null;}
    }
}
