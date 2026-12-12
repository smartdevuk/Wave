package uk.smartdev.wave;
import android.app.Activity;
import android.widget.*;
import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.view.*;
import android.os.Looper;
import java.util.*;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.android.controller.ActivityController;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=35,qualifiers="w400dp-h900dp-xxhdpi")
public class ArtworkTest {
    static void draw(View decor){
        decor.measure(View.MeasureSpec.makeMeasureSpec(1200,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(2700,View.MeasureSpec.EXACTLY));
        decor.layout(0,0,1200,2700);
        decor.getViewTreeObserver().dispatchOnPreDraw();
    }
    static final String ROOT="http://192.168.0.9:1400/getaa?img=";
    static String uri(String id) { return ROOT+id; }
    @Test public void covers() throws Exception {
        Bitmap b=Bitmap.createBitmap(2200,2200,Bitmap.Config.ARGB_8888);
        b.eraseColor(Color.MAGENTA);
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG,85,out);
        byte[] image=out.toByteArray();
        b.recycle();
        List<String> urls=new CopyOnWriteArrayList<>();
        URL.setURLStreamHandlerFactory(protocol->!"http".equals(protocol)?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL url,Proxy p) { return openConnection(url); }
            @Override protected URLConnection openConnection(URL url) {
                String id=url.toString().replace(ROOT,""); urls.add(id);
                return new HttpURLConnection(url) {
                    public void connect(){}
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public int getResponseCode(){return id.equals("bad")?404:200;}
                    public long getContentLengthLong(){return image.length;}
                    public InputStream getInputStream(){return new ByteArrayInputStream(image);}
                };
            }
        });
        try(ActivityController<Activity> controller=Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity=controller.get();
            ScrollView sc=new ScrollView(activity);
            LinearLayout list=new LinearLayout(activity);
            list.setOrientation(LinearLayout.VERTICAL);
            sc.addView(list);
            ImageView[] row=new ImageView[30];
            for(int i=0;i<row.length;i++){
                row[i]=new ImageView(activity);
                list.addView(row[i],154,200);
                Artwork.load(row[i],uri(i==0 || i==1?"bad":i==2?"show":"ep"+i),uri("show"),50);
            }
            assertTrue(urls.isEmpty());
            FrameLayout holder=new FrameLayout(activity);
            holder.addView(sc,500,600);
            activity.setContentView(holder);
            View decor=activity.getWindow().getDecorView();
            draw(decor);
            for(int i=0;i<120 && row[0].getDrawable()==null;i++) {
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                Thread.sleep(15);
                draw(decor);
            }
            System.out.println("Urls "+urls+" visible="+row[0].getGlobalVisibleRect(new Rect())+" window="+row[0].getWindowVisibility());
            assertTrue(urls.contains("show") && urls.contains("bad"));
            assertEquals(2,urls.size());
            assertNotNull(row[0].getDrawable());
            Bitmap first=((BitmapDrawable)row[0].getDrawable()).getBitmap();
            assertSame(first,((BitmapDrawable)row[1].getDrawable()).getBitmap());
            assertSame(first,((BitmapDrawable)row[2].getDrawable()).getBitmap());
            assertTrue(first.getWidth()+"px",first.getWidth()>=150 && first.getWidth()<300);
            assertNull(row[3].getDrawable());
            sc.scrollTo(0,2000);
            draw(decor);
            Artwork.load(row[10],"");
            for(int i=0;i<120 && row[12].getDrawable()==null;i++) {
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                Thread.sleep(15);
                draw(decor);
            }
            System.out.println("After scrolling "+urls);
            assertNull(row[10].getDrawable());
            assertNotNull(row[11].getDrawable());
            assertNotNull(row[12].getDrawable());
            assertTrue(urls.size()<=5);
            assertFalse(urls.contains("ep13"));
            Artwork.load(row[11],null,uri("show"),50);
            assertSame(first,((BitmapDrawable)row[11].getDrawable()).getBitmap());
        }
    }
}
