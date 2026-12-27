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
            photo();video();autoPhoto();pairedBadge();texturedCorner();objectEdge();tiled();autoVideo();status("PASS");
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
    private static final VideoExport.Listener autoListener = new VideoExport.Listener(){
        public boolean cancelled(){return false;}
        public void progress(int percent){}
    };
    void autoPhoto()throws Exception{
        int bg=0xff2086ae;
        Bitmap bitmap=Bitmap.createBitmap(640,360,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(bitmap);
        canvas.drawColor(bg);
        Paint label=new Paint(Paint.ANTI_ALIAS_FLAG);
        label.setColor(0xff6bce98);
        canvas.drawRect(220,140,420,220,label);
        check(AutoClean.photo(bitmap,new Edit())==0,"unmarked photo");
        label.setTextSize(26);
        label.setColor(0xd9ffffff);
        canvas.drawText("Photo Pro",28,48,label);
        File src=new File(base,"auto-input.png"),out=new File(base,"auto.png");
        try(FileOutputStream os=new FileOutputStream(src)){
            check(bitmap.compress(Bitmap.CompressFormat.PNG,100,os),"test image");
        }
        bitmap.recycle();
        Uri uri=Uri.fromFile(src);
        Edit plan=AutoClean.analyze(a,uri,false,autoListener);
        check(!plan.masks.isEmpty(),"no text detected");
        Photo.export(a,uri,plan,out,true);
        Bitmap after=BitmapFactory.decodeFile(out.getAbsolutePath());
        int peak=0;
        for(int y=15;y<56;y++)for(int x=16;x<176;x++)peak=Math.max(peak,Color.red(after.getPixel(x,y)));
        check(peak<70 && after.getPixel(320,180)==0xff6bce98,"automatic image fill");
        after.recycle();
        status("Automatic photo detection, fill and unmarked control passed");
    }
    // The account prefix and the nickname sit on differently coloured surfaces.
    // The rounded badge is well separated vertically and must not be lost.
    void pairedBadge()throws Exception{
        Bitmap pic=Bitmap.createBitmap(900,1200,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(pic);
        int dark=0xff784533,gray=0xffad9d99;
        c.drawColor(dark);
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(gray);
        c.drawRect(746,0,900,1200,p);
        p.setColor(0xfffcfcfc);
        c.drawRoundRect(790,1073,870,1117,11,11,p);
        int[] control=new int[900*1200];
        pic.getPixels(control,0,900,0,0,900,1200);
        check(CornerStamp.find(control,900,1200)==null,"blank badge mistaken for logo");
        p.setColor(0xff666666);
        p.setTextSize(26);p.setFakeBoldText(true);
        c.drawText("ID",797,1105,p);
        c.drawText("99",828,1105,p);
        pic.getPixels(control,0,900,0,0,900,1200);
        check(CornerStamp.find(control,900,1200)==null,"missing account line");
        p.setColor(0xfff9f9f9);p.setTextSize(25);
        c.drawText("User ID:",655,1153,p);
        c.drawText("Test 998",764,1153,p);
        Edit plan=new Edit();
        plan.automatic=true;
        check(AutoClean.photo(pic,plan)>0&&plan.hasRepairs()&&plan.corner!=null,"missed grouped badge");
        check(plan.corner.project(plan.corner.line,900,1200)[0]<670,"missed account prefix");
        File src=new File(base,"pair.png"),out=new File(base,"pair-result.png");
        try(FileOutputStream sink=new FileOutputStream(src)){
            check(pic.compress(Bitmap.CompressFormat.PNG,100,sink),"badge fixture");
        }
        pic.recycle();
        Photo.export(a,Uri.fromFile(src),plan.copy(),out,true);
        Bitmap result=BitmapFactory.decodeFile(out.getPath());
        check(result.getWidth()==900&&result.getHeight()==1200,"changed dimensions");
        for(int y=1070;y<1163;y++)for(int x=649;x<880;x++)
            check(Color.red(result.getPixel(x,y))<210,"bright pixels remain after export");
        check(result.getPixel(600,1120)==dark && result.getPixel(831,1125)==gray,"unrelated pixels changed");
        result.recycle();
        status("Paired badge and account row passed");
    }
    // No source photo is needed. Check a sloping panel, a band of texture
    // and a smooth strip behind bright lettering, all in one local patch.
    void texturedCorner(){
        int w=350,h=182;
        int[] px=new int[w*h],badge={224,47,304,89},line={95,103,305,128};
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            int v=y<52-(x-224)/35?186:129;
            if(y>=90&&x>=112&&x<183)v=38+((x*37+y*51+x*y)%104);
            px[y*w+x]=0xff000000|v*0x010101;
        }
        for(int y=47;y<89;y++)for(int x=224;x<304;x++)px[y*w+x]=0xfffafafa;
        for(int y=103;y<128;y++)for(int x=95;x<305;x++){
            if((x-95)%15<3||(y-103)%12<2)px[y*w+x]=0xfffafafa;
        }
        BadgeRepair.apply(px,w,h,badge,line);
        for(int x=224;x<304;x++){
            check(Color.red(px[47*w+x])-Color.red(px[55*w+x])>=46,"panel edge missing");
        }
        int gradient=0;
        for(int y=103;y<128;y++)for(int x=95;x<305;x++){
            int v=Color.red(px[y*w+x]);
            check(v<180,"account remnant");
            if(x>=120&&x<175)gradient+=Math.abs(v-Color.red(px[(y+1)*w+x]));
        }
        check(gradient>55*25*9,"vertical smearing in texture");
        check(px[10*w+230]==0xffbababa&&px[100*w+40]==0xff818181,"outside changed");
        status("Slanted edge and texture repair passed");
    }
    // Generated panel, sloping lip and a curved dark cable under narrow
    // white strokes. Check that the band between glyphs is not stretched.
    void objectEdge(){
        int w=444,h=254;
        int[] badge={291,90,382,140},line={142,156,380,184},px=new int[w*h];
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            int v=y<126+(x-291)*.051?152+(x*33+y*13)%10:y<170?30:186;
            if(x>383&&y>138)v=172;
            int mid=240+(y-155)*(y-155)/90;
            if(y>=148&&Math.abs(x-mid)<10)v=19;
            px[y*w+x]=0xff000000|v*0x010101;
        }
        for(int y=90;y<140;y++)for(int x=291;x<382;x++)px[y*w+x]=0xfffcfcfc;
        for(int y=156;y<184;y++)for(int x=142;x<380;x++)
            if((x-142)%16<3||((y==160||y==161||y==177||y==178)&&(x-142)%16<11))
                px[y*w+x]=0xfffbfbfb;
        check(RimFill.apply(px,w,h,badge,147),"one-sided edge not recognized");
        check(WeaveFill.apply(px,w,h,line),"mixed background not recognized");
        for(int x=291;x<378;x++)
            check(Color.red(px[120*w+x])-Color.red(px[135*w+x])>90,"object lip missing");
        for(int y=156;y<184;y++){
            for(int x=142;x<380;x++)check(Color.red(px[y*w+x])<220,"glyphs remain");
            int mid=240+(y-155)*(y-155)/90;
            check(Color.red(px[y*w+mid])<65,"cable broken");
        }
        check(px[189*w+183]==0xffbababa,"clean surface changed");
        status("Object edge, mixed background and cable continuity passed");
    }
    void tiled()throws Exception{
        Bitmap input=Bitmap.createBitmap(720,400,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(input);
        c.drawColor(0xff26749a);
        Paint label=new Paint(Paint.ANTI_ALIAS_FLAG);
        label.setTextSize(21);
        label.setFakeBoldText(true);
        label.setColor(0x59ffffff);
        for(int row=0;row<5;row++)for(int col=0;col<4;col++){
            c.save();
            c.translate(12+col*176+(row%2)*88,58+row*80);
            c.rotate(-24);
            c.drawText("SAMPLE",0,0,label);
            c.restore();
        }
        Edit job=new Edit();
        check(AutoClean.photo(input,job)>0&&job.pattern!=null,"no repeated mark");
        int[] raw=new int[720*400],out=new int[raw.length];
        input.getPixels(raw,0,720,0,0,720,400);
        input.recycle();
        job.pattern.restore(raw,out,720,400,0,400);
        long before=0,after=0;
        for(int p=0;p<raw.length;p++){
            before+=Math.abs((raw[p]>>16&255)-38);
            after+=Math.abs((out[p]>>16&255)-38);
        }
        check(before>10000&&after<before*.3f,"repeated semi-transparent ink remained");
        status("Tiled translucent repair passed");
    }
    void autoVideo()throws Exception{
        Uri input=Uri.fromFile(new File(base,"source.mp4"));
        Edit plan=AutoClean.analyze(a,input,true,autoListener);
        check(plan.masks.size()>=2,"missing moving or static watermark");
        File out=new File(base,"auto.mp4");
        VideoExport.run(a,input,out,plan,autoListener);
        MediaMetadataRetriever checkFrame=new MediaMetadataRetriever();
        try{
            checkFrame.setDataSource(out.getAbsolutePath());
            check("yes".equals(checkFrame.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)),"audio missing");
            for(int i=0;i<24;i++){
                Bitmap frame=checkFrame.getFrameAtTime(Math.round(i*1000000.0/12),MediaMetadataRetriever.OPTION_CLOSEST);
                check(frame!=null,"cannot read frame "+i);
                int peak=0;
                for(int y=14;y<45;y++)for(int x=13+i*64/12;x<75+i*64/12;x++)
                    peak=Math.max(peak,Color.red(frame.getPixel(x,y)));
                for(int y=140;y<166;y++)for(int x=235;x<300;x++)
                    peak=Math.max(peak,Color.red(frame.getPixel(x,y)));
                check(peak<100,"residual in frame "+i);
                check(Color.green(frame.getPixel(160,93))>174,"changed center");
                frame.recycle();
            }
        }finally{checkFrame.release();}
        status("Automatic moving and static repair, 24 frames and audio passed");
    }
}
