package uk.smartdev.wave;

import android.graphics.*;
import android.content.Context;
import android.view.View;

/** Rounded, individually illustrated mix shortcuts. */
final class MixIcon extends View {
    private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path=new Path();
    private final String name;
    private final int accent;
    private final LinearGradient gradient;
    MixIcon(Context c,String name) {
        super(c);
        this.name=name;
        int first,last;
        switch(name) {
            case "Christmas":first=0xff105847;last=0xff133238;accent=0xffb1ffe1;break;
            case "Summer":first=0xff923b30;last=0xff502338;accent=0xffffd995;break;
            case "Rock":first=0xff79354a;last=0xff3a2039;accent=0xffffafc4;break;
            case "Pop":first=0xff334c86;last=0xff252b5a;accent=0xffa4ddff;break;
            case "Classical":first=0xff704523;last=0xff3c2832;accent=0xffffdaa0;break;
            case "UK indie":first=0xff274956;last=0xff232d45;accent=0xff88e9ee;break;
            case "All songs":first=0xff452e73;last=0xff262140;accent=0xffc4bdff;break;
            default:first=0xff633b94;last=0xff332253;accent=0xffe5c6ff;
        }
        gradient=new LinearGradient(0,0,60,65,first,last,Shader.TileMode.CLAMP);
        ink.setStrokeCap(Paint.Cap.ROUND);ink.setStrokeJoin(Paint.Join.ROUND);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    private void line(Canvas c,float...points){
        path.reset();path.moveTo(points[0],points[1]);
        for(int i=2;i<points.length;i+=2)path.lineTo(points[i],points[i+1]);
        c.drawPath(path,ink);
    }
    private void star(Canvas c,float x,float y,float r){
        path.reset();path.moveTo(x,y-r);
        path.quadTo(x,y,x+r,y);path.quadTo(x,y,x,y+r);
        path.quadTo(x,y,x-r,y);path.quadTo(x,y,x,y-r);path.close();
        c.drawPath(path,ink);
    }
    @Override protected void onDraw(Canvas c) {
        c.scale(getWidth()/64f,getHeight()/64f);
        ink.setStyle(Paint.Style.FILL);ink.setShader(gradient);
        c.drawRoundRect(0,0,64,64,18,18,ink);
        ink.setShader(null);ink.setStyle(Paint.Style.STROKE);ink.setStrokeWidth(1);
        ink.setColor((accent & 0xffffff)|0x42000000);
        c.drawRoundRect(.5f,.5f,63.5f,63.5f,18,18,ink);
        ink.setColor(accent);ink.setStrokeWidth(2.6f);
        switch(name) {
            case "Christmas":
                line(c,31,14,20,29,26,29,15,43,47,43,36,29,42,29,31,14);
                line(c,31,43,31,49);
                ink.setStyle(Paint.Style.FILL);star(c,46,17,5);star(c,17,21,3);break;
            case "Summer":
                c.drawArc(20,23,44,47,180,180,false,ink);
                for(int i=-2;i<=2;i++){c.save();c.rotate(31*i,32,35);line(c,32,14,32,18);c.restore();}
                line(c,14,35,50,35);line(c,18,41,46,41);line(c,24,47,40,47);break;
            case "Rock":
                ink.setStyle(Paint.Style.FILL_AND_STROKE);
                line(c,34,13,19,35,30,34,26,50,45,27,33,28,37,13,34,13);break;
            case "Pop":
                ink.setStyle(Paint.Style.FILL_AND_STROKE);
                star(c,28,34,14);star(c,43,19,6);star(c,46,40,4);break;
            case "Classical":
                line(c,26,40,26,21,45,16,45,35);line(c,26,26,45,21);
                ink.setStyle(Paint.Style.FILL_AND_STROKE);
                c.drawOval(15,37,26,45,ink);c.drawOval(34,32,45,40,ink);break;
            case "UK indie":
                c.drawRoundRect(13,19,51,44,5,5,ink);
                c.save();c.clipRect(14,20,50,43);ink.setStrokeWidth(1.9f);
                line(c,12,18,52,45);line(c,12,45,52,18);
                ink.setColor(0xff263b4d);ink.setStrokeWidth(8);line(c,32,20,32,43);line(c,14,31.5f,50,31.5f);
                ink.setColor(accent);ink.setStrokeWidth(3.7f);line(c,32,20,32,43);line(c,14,31.5f,50,31.5f);c.restore();break;
            case "All songs":
                for(int i=0;i<7;i++){int y=new int[]{4,9,6,15,12,5,7}[i];line(c,14+i*6,32-y,14+i*6,32+y);}
                break;
            default:
                c.drawCircle(31,31,16,ink);c.drawCircle(31,31,4,ink);
                c.drawArc(20,20,42,42,195,64,false,ink); c.drawArc(20,20,42,42,15,64,false,ink);break;
        }
    }
}
