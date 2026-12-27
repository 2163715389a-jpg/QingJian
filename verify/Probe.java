package cn.qingjian.studio;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import java.io.*;

public class Probe extends Instrumentation {
    private Context a;
    private File base;
    private StringBuilder log = new StringBuilder();
    @Override public void onCreate(Bundle b){super.onCreate(b); start();}
    void status(String message){
        log.append(message).append("\n");
        android.util.Log.i("QJProbe",message);
        Bundle b=new Bundle();b.putString("stream",message+"\n");sendStatus(1,b);
    }
    static void check(boolean ok, String why){if(!ok)throw new AssertionError(why);}
    @Override public void onStart(){
        a=getTargetContext();base=a.getExternalFilesDir(null);
        Bundle ret=new Bundle();int rc=-1;
        try{
            check(base!=null,"Storage unavailable");
            status("API "+Build.VERSION.SDK_INT+" output "+base);
            photo();video();status("PASS");
        }catch(Throwable e){status(android.util.Log.getStackTraceString(e));rc=0;}
        ret.putString("stream",log.toString());finish(rc,ret);
    }
    void photo()throws Exception{
        File src=new File(base,"source.png"),out=new File(base,"clean.png");
        Bitmap pic=Bitmap.createBitmap(640,320,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(pic);int bg=0xff2486ae;
        c.drawColor(bg);Paint p=new Paint();p.setColor(Color.WHITE);
        c.drawRect(20,20,110,45,p);c.drawRect(530,290,640,320,p);
        c.drawRect(360,110,432,182,p);
        p.setColor(0xff60c2b3);c.drawRect(242,101,339,188,p);
        try(FileOutputStream f=new FileOutputStream(src)){check(pic.compress(Bitmap.CompressFormat.PNG,100,f),"fixture");}
        Edit e=new Edit();e.width=640;e.height=320;
        Edit.Mask m=new Edit.Mask();m.repair=1;m.rect.set(.02f,.04f,.20f,.17f);e.masks.add(m);
        Edit.Mask edge=m.copy();edge.rect.set(.81f,.86f,1,1);e.masks.add(edge);
        Edit.Mask clone=m.copy();clone.rect.set(.55f,.33f,.69f,.58f);clone.repair=2;
        clone.offsetX=-.17f;e.masks.add(clone);
        Edit.Mask black=new Edit.Mask();black.solid=true;black.rect.set(.11f,.08f,.13f,.13f);e.masks.add(0,black);
        check(RepairCheck.check(e,0,Long.MAX_VALUE)==null,"clean rectangle not accepted");
        Edit unsafe=e.copy();unsafe.masks.get(3).offsetX=0;
        check(RepairCheck.check(unsafe,0,Long.MAX_VALUE)!=null,"identical donor accepted");
        Photo.export(a,Uri.fromFile(src),e.copy(),out,true);
        Bitmap result=BitmapFactory.decodeFile(out.getPath());
        check(result!=null&&result.getWidth()==640&&result.getHeight()==320,"invalid PNG size");
        check(result.getPixel(31,30)==bg && result.getPixel(639,319)==bg,"natural or corner fill");
        check(result.getPixel(395,150)==0xff60c2b3,"clone mismatch");
        check(result.getPixel(73,32)==0xff101115,"lost privacy layer");
        check(result.getPixel(224,294)==pic.getPixel(224,294),"outside region changed");
        e.crop.set(.1f,.1f,.85f,.9f);
        File jpg=new File(base,"crop.jpg");Photo.export(a,Uri.fromFile(src),e,jpg,false);
        Bitmap cropped=BitmapFactory.decodeFile(jpg.getPath());
        check(cropped!=null && cropped.getWidth()==480 && cropped.getHeight()==256,"JPG crop");
        status("PNG interior+corner fill, clone, black redaction, original, JPG crop passed");
    }
    void video()throws Exception{
        File src=new File(base,"source.mp4"),out=new File(base,"clean.mp4");
        try(InputStream in=getContext().getAssets().open("test.mp4");FileOutputStream f=new FileOutputStream(src)){
            byte[] buf=new byte[32768];int n;while((n=in.read(buf))>0)f.write(buf,0,n);
        }
        Edit e=new Edit();e.width=320;e.height=180;e.endMs=2000;e.compact=true;
        Edit.Mask m=new Edit.Mask();m.repair=1;m.rect.set(12f/320,12f/180,74f/320,48f/180);
        m.keys.put(0L,new RectF(m.rect));
        RectF end=new RectF(m.rect);end.offset(.4f,0);m.keys.put(2000L,end);
        check(Math.abs(m.at(1000).left-76f/320)<.0001,"wrong interpolation");
        e.masks.add(m);
        Edit.Mask clone=new Edit.Mask();clone.repair=2;clone.rect.set(.723f,.76f,.94f,.94f);clone.offsetY=-.25f;
        clone.startMs=500;clone.endMs=1500;e.masks.add(clone);
        Uri u=Uri.fromFile(src);
        Photo.exportFrame(a,u,e,new File(base,"frame.png"),1000);
        Bitmap still=BitmapFactory.decodeFile(new File(base,"frame.png").getPath());
        check(still!=null && still.getWidth()==320 && still.getHeight()==180,"invalid still");
        check(Color.red(still.getPixel(94,25))<85,"still moving fill");
        status("Extracted PNG frame with timed layers");
        VideoExport.run(a,u,out,e,new VideoExport.Listener(){
            public boolean cancelled(){return false;}
            public void progress(int n){if(n==100)status("MP4 encoded");}
        });
        MediaExtractor ex=new MediaExtractor();ex.setDataSource(out.getPath());
        boolean avc=false,aac=false;
        for(int j=0;j<ex.getTrackCount();j++){
            String type=ex.getTrackFormat(j).getString(MediaFormat.KEY_MIME);
            avc|="video/avc".equals(type);aac|="audio/mp4a-latm".equals(type);
        }
        ex.release();check(avc&&aac,"missing AVC or AAC");status("AVC and AAC passed");
    }
}
