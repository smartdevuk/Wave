package uk.smartdev.wave;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.text.Normalizer;
import java.util.function.BooleanSupplier;

/** Read-only lookup inside the folder the listener chose to mirror a Sonos share. */
final class WaveFolder {
    private static final String[] COLUMNS={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE};

    /** Decode each component just once. Only the part beneath //server/share is portable. */
    static String[] path(String uri){
        if(uri==null || uri.length()>8192 || !uri.regionMatches(true,0,"x-file-cifs://",0,14) ||
                uri.indexOf('?')>=0 || uri.indexOf('#')>=0)return null;
        String[] parts=uri.substring(14).split("/",-1);
        if(parts.length<3 || parts.length>66)return null;
        String[] relative=new String[parts.length-2];
        try{
            for(int i=0;i<parts.length;i++){
                String part=URLDecoder.decode(parts[i].replace("+","%2B"),"UTF-8");
                if(part.isEmpty() || ".".equals(part) || "..".equals(part) || part.indexOf('/')>=0 ||
                        part.indexOf('\\')>=0 || part.indexOf('\ufffd')>=0 || (i==0 && part.indexOf('@')>=0) ||
                        part.chars().anyMatch(Character::isISOControl))return null;
                if(i>=2)relative[i-2]=Normalizer.normalize(part,Normalizer.Form.NFC);
            }
            return relative;
        }catch(IllegalArgumentException|UnsupportedEncodingException malformed){return null;}
    }

    static Uri find(Context c,Uri tree,String trackUri,BooleanSupplier wanted){
        String[] names=path(trackUri);
        if(names==null || tree==null || !"content".equals(tree.getScheme()) ||
                !DocumentsContract.isTreeUri(tree) || !wanted.getAsBoolean())return null;
        try{
            String id=DocumentsContract.getTreeDocumentId(tree);
            // The Android external storage provider uses volume:relative/path IDs.
            // Confirm the exact ID and name with the provider before accepting this shortcut.
            if("com.android.externalstorage.documents".equals(tree.getAuthority()) && id.indexOf(':')>0){
                String candidate=id+(id.endsWith(":")?"":"/")+String.join("/",names);
                Uri file=DocumentsContract.buildDocumentUriUsingTree(tree,candidate);
                try(Cursor row=c.getContentResolver().query(file,COLUMNS,null,null,null)){
                    if(row!=null && row.moveToFirst() && candidate.equals(row.getString(0)) &&
                            names[names.length-1].equals(row.getString(1)) &&
                            !Document.MIME_TYPE_DIR.equals(row.getString(2)) && wanted.getAsBoolean())return file;
                }catch(RuntimeException unavailable){ /* Try opaque child IDs below. */ }
            }
            for(int i=0;i<names.length;i++){
                if(!wanted.getAsBoolean())return null;
                Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id);
                try(Cursor rows=c.getContentResolver().query(children,COLUMNS,null,null,null)){
                    if(rows==null)return null;
                    int key=rows.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID);
                    int label=rows.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME);
                    int type=rows.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE);
                    String exact=null,folded=null;
                    boolean ambiguous=false;
                    while(rows.moveToNext()){
                        if(!wanted.getAsBoolean())return null;
                        if(rows.isNull(key) || rows.isNull(label) ||
                                Document.MIME_TYPE_DIR.equals(rows.getString(type))!=(i<names.length-1))continue;
                        String name=Normalizer.normalize(rows.getString(label),Normalizer.Form.NFC);
                        if(names[i].equals(name)){
                            if(exact!=null)return null;
                            exact=rows.getString(key);
                        }else if(names[i].equalsIgnoreCase(name)){
                            if(folded!=null)ambiguous=true;
                            folded=rows.getString(key);
                        }
                    }
                    id=exact!=null?exact:ambiguous?null:folded;
                    if(id==null || id.isEmpty())return null;
                }
            }
            return wanted.getAsBoolean()?DocumentsContract.buildDocumentUriUsingTree(tree,id):null;
        }catch(RuntimeException unavailable){return null;} // Grant revoked, provider gone or malformed response.
    }
}
