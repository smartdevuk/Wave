package uk.smartdev.wave;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/** Maps Plex's literal Part.file paths to the same SMB files the Sonos rooms can read.
 * No Plex origin, token, network request or guessed path belongs in the queue. */
final class PlexPaths {
    private static final String SCHEME="x-file-cifs://";
    private static final String HEX="0123456789ABCDEF";
    private static final int LIMIT=8192;
    private static final Pattern IP=Pattern.compile("[0-9.]+");
    private static final Pattern HOST=Pattern.compile("[A-Za-z0-9_](?:[A-Za-z0-9_.-]*[A-Za-z0-9_])?");

    private static final class Root {
        final String prefix,share;
        final boolean windows;
        Root(String source,String target)throws IOException{
            String path=path(source,true);
            if(path==null)throw new IOException("Plex returned an invalid music folder.");
            windows=windows(path);
            prefix=path.endsWith("/")?path:path+"/";
            // A skipped, more specific folder must never fall through to its parent.
            if(target==null || target.trim().isEmpty()){share="";return;}
            String unc=validate(target).replace('\\','/');
            int slash=unc.indexOf('/',2);
            share=SCHEME+unc.substring(2,slash)+escape(unc.substring(slash))+"/";
        }
    }

    private final List<Root> roots=new ArrayList<>();
    PlexPaths(Map<String,String> mappings)throws IOException{
        for(Map.Entry<String,String> mapping:mappings.entrySet()){
            Root root=new Root(mapping.getKey(),mapping.getValue());
            for(Root prior:roots)
                if(root.windows?root.prefix.equalsIgnoreCase(prior.prefix):root.prefix.equals(prior.prefix))
                    throw new IOException("The same Plex folder appears twice.");
            roots.add(root);
        }
        roots.sort((a,b)->Integer.compare(b.prefix.length(),a.prefix.length()));
    }

    /** Never interpret Plex filenames as URLs. A literal %20 in a filename is %2520 on the wire. */
    String uri(String file){
        String path=path(file,false);
        if(path==null)return "";
        boolean windows=windows(path);
        for(Root root:roots){
            if(root.windows!=windows)continue;
            int n=root.prefix.length();
            if(n==path.length()+1 && path.regionMatches(root.windows,0,root.prefix,0,n-1))return "";
            if(!path.regionMatches(root.windows,0,root.prefix,0,n))continue;
            if(root.share.isEmpty() || path.length()<=n)return "";
            String uri=root.share+escape(path.substring(n));
            return uri.length()<=LIMIT?uri:"";
        }
        return "";
    }

    /** User-entered share, normalised for the settings form. A path below a share is valid. */
    static String validate(String share)throws IOException{
        String unc=share==null || share.chars().anyMatch(Character::isISOControl)?null:path(share.trim(),true);
        if(unc==null || !unc.startsWith("//") || unc.indexOf('?')>=0)
            throw new IOException("Use a Sonos network folder, for example \\\\NAS\\Music.");
        return unc.replace('/','\\');
    }

    static String share(String root){
        try{return validate(root);}catch(IOException invalid){return "";}
    }

    /** Match the end of a mount point against actual speaker folders, dropping the track name.
     * A tie between different shares is ambiguous, so leave the field for the listener. */
    static String suggest(String root,Collection<String> examples){
        String direct=share(root);
        if(!direct.isEmpty() || examples==null)return direct;
        String local=path(root,true);
        if(local==null || local.endsWith("/"))return "";
        String[] folders=local.split("/");
        int best=0;
        String result="";
        for(String uri:examples){
            if(uri==null || uri.length()>LIMIT || !uri.regionMatches(true,0,SCHEME,0,SCHEME.length())
                    || uri.indexOf('?')>=0 || uri.indexOf('#')>=0)continue;
            String[] parts=uri.substring(SCHEME.length()).split("/",-1);
            if(parts.length<3 || parts.length>128)continue;
            boolean valid=true;
            for(int i=0;i<parts.length;i++){
                try{parts[i]=URLDecoder.decode(parts[i].replace("+","%2B"),"UTF-8");}
                catch(IllegalArgumentException | UnsupportedEncodingException invalid){valid=false;break;}
                if(parts[i].indexOf('/')>=0 || parts[i].indexOf('\\')>=0 || !segment(parts[i])){
                    valid=false;break;
                }
            }
            if(!valid)continue;
            StringBuilder unc=new StringBuilder("//").append(parts[0]);
            for(int i=1;i<parts.length-1;i++){
                unc.append('/').append(parts[i]);
                int n=0;
                while(n<i && n<folders.length && parts[i-n].equalsIgnoreCase(folders[folders.length-n-1]))n++;
                if(n==0 || n<best)continue;
                String candidate=share(unc.toString());
                if(candidate.isEmpty())continue;
                if(n>best){best=n;result=candidate;}
                else if(!candidate.equalsIgnoreCase(result))result="";
            }
        }
        return result;
    }

    private static boolean windows(String s){return s.startsWith("//") || !s.startsWith("/");}
    private static boolean segment(String s){
        String name=s.trim();
        return !name.isEmpty() && !".".equals(name) && !"..".equals(name) && name.indexOf('\ufffd')<0;
    }

    private static String path(String raw,boolean folder){
        if(raw==null || raw.isEmpty() || raw.length()>LIMIT)return null;
        if(raw.startsWith("\\") && !raw.startsWith("\\\\"))return null;
        if(raw.indexOf('\\')>=0 && raw.startsWith("/") && !raw.startsWith("//"))return null;
        String s=raw.replace('\\','/');
        boolean unc=s.startsWith("//");
        int start;
        if(unc)start=2;
        else if(s.startsWith("/"))start=1;
        else if(s.length()>=3 && s.startsWith(":/",1) &&
                "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ".indexOf(s.charAt(0))>=0)start=3;
        else return null;
        if(folder && s.length()>start && s.endsWith("/"))s=s.substring(0,s.length()-1);
        if(s.length()==start)return folder && !unc?s:null;
        int components=0,at=start;
        for(int i=start;i<=s.length();i++){
            if(i<s.length() && s.charAt(i)!='/'){
                char c=s.charAt(i);
                if(Character.isISOControl(c) || Character.isLowSurrogate(c))return null;
                if(Character.isHighSurrogate(c) && (++i>=s.length() || !Character.isLowSurrogate(s.charAt(i))))return null;
                continue;
            }
            String part=s.substring(at,i);
            if(!segment(part))return null;
            if(unc && components==0){
                if(IP.matcher(part).matches()){
                    if(!Sonos.privateIp(part))return null;
                }else if(part.length()>253 || part.contains("..") ||
                        !HOST.matcher(part).matches())return null;
            }
            components++;
            at=i+1;
        }
        return unc && components<2?null:s;
    }

    private static String escape(String path){
        StringBuilder out=new StringBuilder(path.length());
        for(byte b:path.getBytes(StandardCharsets.UTF_8)){
            int c=b&255;
            if(c>='A' && c<='Z' || c>='a' && c<='z' || c>='0' && c<='9' ||
                    c=='/' || c=='-' || c=='.' || c=='_' || c=='~')out.append((char)c);
            else out.append('%').append(HEX.charAt(c>>>4)).append(HEX.charAt(c&15));
        }
        return out.toString();
    }
}
