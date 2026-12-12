package uk.smartdev.wave;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class WaveFolderTest {
    private static final String PREFIX="x-file-cifs://media/music/";

    public static class Provider extends ContentProvider {
        final List<Uri> calls=new ArrayList<>();
        boolean revoked,ambiguous;
        public boolean onCreate(){return true;}
        public String getType(Uri uri){return null;}
        public Uri insert(Uri uri,ContentValues values){throw new AssertionError();}
        public int delete(Uri uri,String w,String[] args){throw new AssertionError();}
        public int update(Uri uri,ContentValues values,String w,String[] args){throw new AssertionError();}
        public Cursor query(Uri uri,String[] columns,String where,String[] args,String order){
            calls.add(uri);
            if(revoked)throw new SecurityException();
            String parent=DocumentsContract.getDocumentId(uri);
            MatrixCursor result=new MatrixCursor(columns);
            if(parent.equals("primary:Music/Artist/Track.mp3"))
                result.addRow(new Object[]{parent,"Track.mp3","audio/mpeg"});
            if(parent.equals("root") || parent.equals("primary:Music")){
                result.addRow(new Object[]{"skip","Elsewhere",Document.MIME_TYPE_DIR});
                result.addRow(new Object[]{"album","Cafe\u0301 + Folk",Document.MIME_TYPE_DIR});
            }
            if(parent.equals("album")){
                result.addRow(new Object[]{"song","It's+A.flac","audio/flac"});
                if(ambiguous)result.addRow(new Object[]{"other","It's+a.FLAC","audio/flac"});
            }
            return result;
        }
    }

    @Test public void validateAndDecodePath(){
        assertArrayEquals(new String[]{"Café + Folk","It's+A.flac"},
                WaveFolder.path(PREFIX+"Caf%C3%A9%20+%20Folk/It%27s%2BA.flac"));
        assertArrayEquals(new String[]{"%20 #1.mp3"},WaveFolder.path(PREFIX+"%2520 %231.mp3"));
        for(String bad:Arrays.asList("../x","./x","%2e%2E/x","%2fetc/x","a%5Cb","x%00y",
                "a//b","x/","x?foo","a#x","broken%2","%FF"))assertNull(bad,WaveFolder.path(PREFIX+bad));
        assertNull(WaveFolder.path("x-file-cifs://user%40media/music/a.mp3"));
        assertNull(WaveFolder.path("https://example.org/music/song.mp3"));
    }
    @Test public void followOnlyMatchingChildren(){
        Context c=RuntimeEnvironment.getApplication();
        Provider p=Robolectric.setupContentProvider(Provider.class,"test.wave.folder");
        Uri tree=DocumentsContract.buildTreeDocumentUri("test.wave.folder","root");
        String track=PREFIX+"Café%20+%20Folk/IT%27S+A.FLAC";
        Uri song=DocumentsContract.buildDocumentUriUsingTree(tree,"song");
        assertEquals(song,WaveFolder.find(c,tree,track,()->true));
        assertEquals(2,p.calls.size());
        p.ambiguous=true;
        assertNull(WaveFolder.find(c,tree,track,()->true));
        assertEquals(song,WaveFolder.find(c,tree,PREFIX+"Café + Folk/It's+A.flac",()->true));
        p.calls.clear();
        assertNull(WaveFolder.find(c,tree,track,()->p.calls.isEmpty()));
        assertEquals(1,p.calls.size());
        p.revoked=true;
        assertNull(WaveFolder.find(c,tree,track,()->true));
    }
    @Test public void confirmExternalStorageFastPathAndFallback(){
        Context c=RuntimeEnvironment.getApplication();
        String host="com.android.externalstorage.documents";
        Provider p=Robolectric.setupContentProvider(Provider.class,host);
        Uri tree=DocumentsContract.buildTreeDocumentUri(host,"primary:Music");
        Uri expected=DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Music/Artist/Track.mp3");
        assertEquals(expected,WaveFolder.find(c,tree,PREFIX+"Artist/Track.mp3",()->true));
        assertEquals(Collections.singletonList(expected),p.calls);
        assertEquals(DocumentsContract.buildDocumentUriUsingTree(tree,"song"),
                WaveFolder.find(c,tree,PREFIX+"Café + Folk/It's+A.flac",()->true));
        assertEquals(4,p.calls.size());
    }
}
