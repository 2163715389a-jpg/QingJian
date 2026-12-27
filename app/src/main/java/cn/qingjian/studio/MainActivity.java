package cn.qingjian.studio;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.view.*;
import android.widget.*;
import android.media.MediaMetadataRetriever;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import static cn.qingjian.studio.Ui.*;

public class MainActivity extends Activity {
    final ExecutorService io=Executors.newFixedThreadPool(2);
    private FrameLayout root;
    private Editor editor;
    private AlertDialog busy;
    private int pendingMode;
    private boolean loading;
    private static final int MEDIA=11,LOGO=12;
    static final int AUTO=10;
    private volatile boolean cancelJob;
    private boolean saving;

    SharedPreferences prefs(){return getSharedPreferences("gallery",MODE_PRIVATE);}
    void ui(Runnable r){ runOnUiThread(()->{if(!isFinishing()&&!isDestroyed())r.run();}); }

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        if(state!=null) pendingMode=state.getInt("mode");
        if(Build.VERSION.SDK_INT>=30)getWindow().setDecorFitsSystemWindows(false);
        root=new FrameLayout(this);root.setBackgroundColor(BG);
        if(Build.VERSION.SDK_INT>=30)root.setOnApplyWindowInsetsListener((v,in)->{
            Insets p=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            v.setPadding(p.left,p.top,p.right,p.bottom);return in;});
        setContentView(root);home();
        if(state==null) {
            Intent intent=getIntent();
            if(Intent.ACTION_SEND.equals(intent.getAction())){
                Uri item=materialUri(intent);
                if(item!=null&&"content".equals(item.getScheme())){
                    boolean video=intent.getType()!=null&&intent.getType().startsWith("video/");
                    load(item,video,video?Editor.TRIM:Editor.MASK);
                }else toast(this,"请从相册选择本地图片或视频");
            }
        }
    }
    @Override protected void onSaveInstanceState(Bundle b){b.putInt("mode",pendingMode);super.onSaveInstanceState(b);}
    void home(){
        if(editor!=null){editor.release();editor=null;}
        
        root.removeAllViews(); root.addView(new Home(this),new FrameLayout.LayoutParams(MATCH,MATCH));
    }
    void leave(){
        if(saving||loading)return;
        if(editor==null){finish();return;}
        if(editor.previewing){editor.togglePreview();return;}
        editor.pause();
        if(!editor.dirty()){home();return;}
        new AlertDialog.Builder(this).setTitle("退出本次编辑？").setMessage("尚未导出的修改会丢失，原文件不受影响。")
            .setNegativeButton("继续编辑",null).setPositiveButton("退出",(d,k)->home()).show();
    }
    @Override public void onBackPressed(){leave();}
    @Override protected void onPause(){if(editor!=null)editor.pause();super.onPause();}
    @Override protected void onDestroy(){
        cancelJob=true;
        if(editor!=null)editor.release();
        hideBusy(); io.shutdownNow(); super.onDestroy();
    }
    void sample(){
        if(loading)return;
        try{
            File sample=new File(getCacheDir(),"coast.png");
            // Only the bundled demo is materialized here. Imported media stays in place.
            if(!sample.exists()||sample.length()<1000){
                try(InputStream in=getAssets().open("coast.png");OutputStream out=new FileOutputStream(sample)){
                    byte[] block=new byte[65536]; int n;
                    while((n=in.read(block))>=0)out.write(block,0,n);
                }
            }
            load(Uri.fromFile(sample),false,Editor.MASK);
        }catch(Exception ex){toast(this,"样图读取失败，请从相册导入");}
    }
    void repairSample(){
        if(loading||saving)return;
        loading=true;waitDialog("正在准备练习图");
        io.execute(()->{
            File sample=new File(getCacheDir(),"coast_practice.png");
            File stage=null;
            try{
                if(!sample.isFile()||sample.length()<1000){
                    BitmapFactory.Options opts=new BitmapFactory.Options();opts.inMutable=true;
                    Bitmap bmp;
                    try(InputStream in=getAssets().open("coast.png")){
                        bmp=BitmapFactory.decodeStream(in,null,opts);
                    }
                    stage=File.createTempFile("practice_",".png",getCacheDir());
                    try(OutputStream out=new BufferedOutputStream(new FileOutputStream(stage))){
                        // Burn real pixels into a local copy. The editor only sees this flattened PNG.
                        Canvas c=new Canvas(bmp);Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
                        p.setTextSize(bmp.getWidth()*.036f);p.setFakeBoldText(true);
                        p.setColor(0xe6ffffff);p.setShadowLayer(3,1,2,0x990b2936);
                        c.drawText("轻剪 · 样图",bmp.getWidth()*.045f,bmp.getHeight()*.153f,p);
                        if(!bmp.compress(Bitmap.CompressFormat.PNG,100,out))throw new IOException();
                    }finally{bmp.recycle();}
                    if(!stage.renameTo(sample))throw new IOException();
                }
                ui(()->{loading=false;hideBusy();automatic(Uri.fromFile(sample),false,"image/png");});
            }catch(Exception|OutOfMemoryError ex){
                if(stage!=null)stage.delete();ui(()->{loading=false;hideBusy();toast(this,"练习图打开失败，请从相册选择素材");});
            }
        });
    }
    // Gallery apps vary in how they return a single selection. Never import
    // file:// from another app, even when delivered via a nested ClipData.
    private static Uri materialUri(Intent data){
        if(data==null)return null;
        try{
            Uri direct=data.getData();
            if(direct!=null && "content".equals(direct.getScheme()))return direct;
            ClipData clip=data.getClipData();
            if(clip!=null)for(int i=0;i<clip.getItemCount();i++){
                Uri item=clip.getItemAt(i).getUri();
                if(item!=null && "content".equals(item.getScheme()))return item;
            }
            Object value=data.getParcelableExtra(Intent.EXTRA_STREAM);
            if(value instanceof Uri && "content".equals(((Uri)value).getScheme()))return (Uri)value;
        }catch(RuntimeException ignored){}
        return null;
    }
    void pick(String type,int mode){pendingMode=mode;choose(type,MEDIA);}
    boolean pickFiles(String type,int mode){
        pendingMode=mode;
        documents(type,MEDIA);
        return true;
    }
    void logo(){if(editor!=null)editor.pause();choose("image/*",LOGO);}
    private void choose(String type,int code){
        if(Build.VERSION.SDK_INT>=33){
            Intent p=new Intent(MediaStore.ACTION_PICK_IMAGES);
            p.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if(!type.equals("*/*"))p.setType(type);
            try{startActivityForResult(p,code);return;}catch(Exception ignored){}
        }
        documents(type,code);
    }
    private void documents(String type,int code){
        Intent p=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(type).addCategory(Intent.CATEGORY_OPENABLE);
        p.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(type.equals("*/*"))p.putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"image/*","video/*"});
        try{startActivityForResult(p,code);}catch(Exception e){
            try{p.setAction(Intent.ACTION_GET_CONTENT);startActivityForResult(p,code);}
            catch(Exception ex){toast(this,"无法打开文件选择器，请从相册分享给轻剪");}
        }
    }
    @Override protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(result!=RESULT_OK||(code!=MEDIA && code!=LOGO))return;
        Uri u=materialUri(data);
        if(u==null){
            toast(this,code==MEDIA?"没有收到可用的素材，请长按原来的按钮从系统文件选择":"没有收到图片，请重新选择");
            return;
        }
        if(code==LOGO){
            if(editor==null){toast(this,"编辑会话已关闭，请重新导入素材");return;}
            final Editor target=editor;
            waitDialog("正在读取水印");
            io.execute(()->{try{
                Bitmap bitmap=Photo.load(this,u,1024);
                ui(()->{hideBusy();if(editor==target)editor.setLogo(bitmap);});
            }catch(Exception|OutOfMemoryError err){ui(()->{hideBusy();toast(this,"图片无法读取，请换一张水印图片");});}});
        }else if(code==MEDIA){
            String type=null;
            try{type=getContentResolver().getType(u);}catch(Exception ignored){}
            if((type==null||!type.contains("/")||type.startsWith("application/")||type.startsWith("*")) && data.getType()!=null)
                type=data.getType();
            boolean v=pendingMode==Editor.TRIM||(type!=null&&type.startsWith("video/"));
            if(pendingMode==AUTO)automatic(u,v,type);
            else load(u,v,pendingMode);
        }
    }
    static int meta(MediaMetadataRetriever r,int key){
        String s=r.extractMetadata(key);
        try{return Integer.parseInt(s);}catch(Exception ex){return 0;}
    }
    static Bitmap frame(MediaMetadataRetriever r,long ms,int w,int h,int edge){
        float f=Math.min(1,edge/(float)Math.max(w,h));
        int x=Math.max(1,Math.round(w*f)),y=Math.max(1,Math.round(h*f));
        return r.getScaledFrameAtTime(ms*1000,(ms>0&&ms<25000)?MediaMetadataRetriever.OPTION_CLOSEST:MediaMetadataRetriever.OPTION_CLOSEST_SYNC,Math.max(x,y),Math.max(x,y));
    }
    void load(Uri u,boolean vid,int mode){
        if(loading||saving)return;
        loading=true;
        waitDialog("正在打开"+(vid?"视频":"图片"));
        io.execute(()->{
            try{
                Edit e=new Edit();
                final Bitmap b;
                if(vid){
                    MediaMetadataRetriever r=new MediaMetadataRetriever();
                    try{
                        r.setDataSource(this,u);
                        int w=meta(r,MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH),h=meta(r,MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                        int rotation=meta(r,MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                        e.width=rotation%180==0?w:h; e.height=rotation%180==0?h:w;
                        e.endMs=meta(r,MediaMetadataRetriever.METADATA_KEY_DURATION);
                        if(e.width<=0||e.height<=0||e.endMs<=0)throw new IOException("视频信息不完整");
                        b=frame(r,0,w,h,1200);
                    }finally{r.release();}
                }else{
                    int[] dims=Photo.dimensions(this,u);e.width=dims[0];e.height=dims[1];
                    b=Photo.load(this,u,2100);
                }
                ui(()->{
                    loading=false;hideBusy();
                    if(editor!=null)editor.release();
                    editor=new Editor(this,u,vid,b,e,mode);
                    root.removeAllViews();root.addView(editor,new FrameLayout.LayoutParams(MATCH,MATCH));
                });
            }catch(Exception|OutOfMemoryError ex){
                android.util.Log.w("QingJian","Open failed",ex);
                ui(()->{loading=false;hideBusy();error("无法打开素材","请确认文件已经下载到本机。可尝试普通的 JPG、PNG 图片或 MP4 视频。");});
            }
        });
    }
    void waitDialog(String title){
        hideBusy();LinearLayout r=row(this);pad(r,24,22,24,22);
        add(r,new ProgressBar(this),26,26);spacer(r,15);add(r,txt(this,title,15,INK,false),0,WRAP,1);
        busy=new AlertDialog.Builder(this).setView(r).setCancelable(false).show();
    }
    void hideBusy(){if(busy!=null){busy.dismiss();busy=null;}}
    void error(String title,String text){
        new AlertDialog.Builder(this).setTitle(title).setMessage(text).setPositiveButton("知道了",null).show();
    }
    void prepareExport(Editor ed){
        ed.pause();
        if(!validRepair(ed,false))return;
        if(ed.video){
            String info=precise(ed.e.startMs)+" – "+precise(ed.e.endMs)+"\nMP4  ·  H.264  ·  最高 30 帧\n"+(ed.e.mute?"已静音":"如有原声，保留 AAC 音轨");
            if(!ed.e.masks.isEmpty())info+="\n\n请预览整个片段，确认选框位置和时段。";
            LinearLayout body=col(this);pad(body,23,14,22,0);
            add(body,txt(this,info,14,SUB,false),MATCH,WRAP);
            CheckBox compact=add(body,new CheckBox(this),MATCH,50);compact.setText("节省空间，最高 720p");
            compact.setChecked(prefs().getBoolean("compact",false));
            add(body,txt(this,"默认最高 1080p，小尺寸视频保留原分辨率。",12,SUB,false),MATCH,WRAP);
            new AlertDialog.Builder(this).setTitle("导出视频").setView(body)
                .setNegativeButton("返回检查",null).setPositiveButton("保存到相册",(d,k)->{
                    prefs().edit().putBoolean("compact",compact.isChecked()).apply();
                    save(ed,false,false,compact.isChecked());
                }).show();
        }else{
            new AlertDialog.Builder(this).setTitle("将图片保存到相册").setItems(new String[]{"JPG  ·  高清，白色底图","PNG  ·  保留透明背景"},(d,i)->save(ed,i==1,false,false))
                .setNegativeButton("取消",null).show();
        }
    }
    private boolean validRepair(Editor ed,boolean frame){
        String message=RepairCheck.check(ed.e,frame?ed.position:ed.e.startMs,frame?ed.position+1:ed.e.endMs);
        if(message==null)return true;
        error("请调整去水印区域",message);return false;
    }
    void saveFrame(Editor ed){
        ed.pause();
        if(!validRepair(ed,true))return;
        new AlertDialog.Builder(this).setTitle("保存当前帧")
            .setMessage("将最接近 "+precise(ed.position)+" 的画面保存为 PNG，包含当前编辑效果。视频可继续编辑。")
            .setNegativeButton("取消",null).setPositiveButton("保存到相册",(d,k)->save(ed,true,true,false)).show();
    }
    private void save(Editor ed,boolean png,boolean frame,boolean compact){
        if(saving)return; saving=true; cancelJob=false;
        final boolean video=ed.video&&!frame; final Edit copy=ed.e.copy();
        final long snapshotMs=ed.position;copy.compact=compact;
        final String ext=video?".mp4":png?".png":".jpg";
        ed.suspendPlayer();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout body=col(this);pad(body,24,20,24,10);
        TextView title=add(body,txt(this,"正在导出"+(video?"视频":"图片"),19,INK,true),MATCH,40);
        ProgressBar bar=add(body,new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal),MATCH,28);
        bar.setMax(100);bar.setIndeterminate(!video);
        add(body,txt(this,"请保持轻剪在前台，原文件会保留。",13,SUB,false),MATCH,WRAP);
        busy=new AlertDialog.Builder(this).setCancelable(false).setView(body).setNegativeButton("取消导出",null).show();
        busy.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->{cancelJob=true;v.setEnabled(false);title.setText("正在取消…");});
        io.execute(()->{
            File f=null;
            try{
                f=File.createTempFile("output",ext,getCacheDir());
                if(video)VideoExport.run(this,ed.uri,f,copy,new VideoExport.Listener(){
                    public boolean cancelled(){return cancelJob;}
                    public void progress(int p){ui(()->{if(!cancelJob){bar.setProgress(p);title.setText(p>=100?"正在保存到相册":"正在导出视频  "+p+"%");}});}
                });else if(frame)Photo.exportFrame(this,ed.uri,copy,f,snapshotMs);
                else Photo.export(this,ed.uri,copy,f,png);
                if(cancelJob)throw new CancellationException();
                String filename="QJ_"+new java.text.SimpleDateFormat("yyyyMMdd_HHmmss_SSS",Locale.US).format(new Date())+ext;
                Uri saved=publish(f,filename,video,png);
                remember(saved,video);
                ui(()->{
                    done(ed);
                    if(frame){
                        new AlertDialog.Builder(this).setTitle("已保存当前帧").setMessage("Pictures/轻剪/"+filename)
                            .setPositiveButton("继续编辑",null).setNeutralButton("查看图片",(d,k)->open(saved,false,false)).show();
                        return;
                    }
                    ed.saved();
                    new AlertDialog.Builder(this).setTitle("已保存到相册").setMessage((video?"Movies":"Pictures")+"/轻剪/"+filename)
                        .setPositiveButton("完成",(d,k)->home()).setNeutralButton("查看",(d,k)->open(saved,video,false))
                        .setNegativeButton("继续编辑",null).show();
                });
            }catch(Exception|OutOfMemoryError ex){
                android.util.Log.w("QingJian","Export failed",ex);
                boolean cancel=cancelJob||ex instanceof CancellationException;
                String msg=ex.getMessage();
                ui(()->{done(ed);if(cancel)toast(this,"导出已取消");
                    else error("未能导出",msg!=null&&msg.matches("(?s).*[一-鿿].*")?msg:"请检查手机剩余空间"+(video?"，或改用普通 SDR 视频、关闭原声后再试。":"，再试一次。"));});
            }finally{if(f!=null)f.delete();}
        });
    }
    private void remember(Uri saved,boolean video){
        String items=saved+"|"+(video?"v":"i")+"\n"+prefs().getString("items","");
        String[] all=items.split("\n");
        StringBuilder list=new StringBuilder();
        for(int j=0;j<Math.min(12,all.length);j++)list.append(all[j]).append('\n');
        prefs().edit().putString("items",list.toString()).apply();
    }
    private void done(Editor ed){
        saving=false;hideBusy();getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if(ed!=null&&editor==ed&&ed.video)ed.resumePlayer();
    }
    private Uri publish(File f,String name,boolean video,boolean png)throws IOException{
        if(f.length()==0)throw new IOException("导出的文件为空，请重新选择素材");
        ContentResolver cr=getContentResolver();
        ContentValues info=new ContentValues();
        info.put(MediaStore.MediaColumns.DISPLAY_NAME,name);
        info.put(MediaStore.MediaColumns.MIME_TYPE,video?"video/mp4":png?"image/png":"image/jpeg");
        info.put(MediaStore.MediaColumns.RELATIVE_PATH,(video?"Movies":"Pictures")+"/轻剪");
        info.put(MediaStore.MediaColumns.IS_PENDING,1);
        Uri u=cr.insert(video?MediaStore.Video.Media.EXTERNAL_CONTENT_URI:MediaStore.Images.Media.EXTERNAL_CONTENT_URI,info);
        if(u==null)throw new IOException("无法创建相册文件");
        boolean published=false;
        try{
            try(InputStream in=new FileInputStream(f);OutputStream out=cr.openOutputStream(u,"w")){
                if(out==null)throw new IOException("无法写入相册");
                byte[] buf=new byte[262144];int n;
                while((n=in.read(buf))!=-1){if(cancelJob)throw new CancellationException();out.write(buf,0,n);}
            }
            if(cancelJob)throw new CancellationException();
            info.clear();info.put(MediaStore.MediaColumns.IS_PENDING,0);
            if(cr.update(u,info,null,null)<1)throw new IOException("相册刷新失败，请再试一次");
            published=true;return u;
        }finally{if(!published)try{cr.delete(u,null,null);}catch(Exception ignored){}}
    }
    // The picker result is the only input to this path. A manual Editor is
    // created only if the user later elects to adjust the original.
    void automatic(Uri source,boolean isVideo,String mime){
        if(saving||loading)return;
        saving=true;
        cancelJob=false;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout body=col(this);pad(body,22,20,22,8);
        LinearLayout head=add(body,row(this),MATCH,36);
        add(head,icon(this,R.drawable.i_magic,PRIMARY,26,null),28,32);
        spacer(head,10);
        TextView title=add(head,line(this,"正在识别水印",18,INK,true),0,36,1);
        TextView percent=add(head,line(this,"0%",14,PRIMARY,true),WRAP,36);
        ProgressBar bar=add(body,new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal),MATCH,30);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(PRIMARY));bar.setMax(100);
        TextView hint=add(body,txt(this,"完成后自动保存到相册。请保持轻剪在前台。",14,SUB,false),MATCH,WRAP);
        busy=new AlertDialog.Builder(this).setView(body).setCancelable(false).setNegativeButton("取消处理",null).show();
        busy.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->{
            cancelJob=true;v.setEnabled(false);title.setText("正在取消…");hint.setText("原文件会保留");
        });
        io.execute(()->{
            File temp=null;
            try{
                boolean movie=isVideo;
                if(!isVideo&&(mime==null||!mime.startsWith("image/"))){
                    // Some document providers omit MIME information.
                    MediaMetadataRetriever meta=new MediaMetadataRetriever();
                    try {
                        meta.setDataSource(this,source);
                        movie="yes".equals(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                                && meta(meta,MediaMetadataRetriever.METADATA_KEY_DURATION)>0;
                    }catch(RuntimeException ignored){}finally{meta.release();}
                }
                final boolean video=movie;
                final boolean png=!video&&!"image/jpeg".equalsIgnoreCase(mime);
                final String suffix=video?".mp4":png?".png":".jpg";
                final int scanEnd=video?40:45;
                class Stage implements VideoExport.Listener {
                    final int base,range;
                    int last=-1;
                    Stage(int from,int to){base=from;range=to-from;}
                    public boolean cancelled(){return cancelJob;}
                    public void progress(int p){
                        int now=base+range*p/100;
                        if(now<=last)return;
                        last=now;
                        ui(()->{if(!cancelJob){bar.setProgress(now);percent.setText(now+"%");}});
                    }
                }
                Stage scan=new Stage(0,scanEnd);
                if(video)ui(()->{if(!cancelJob)title.setText("正在定位视频水印");});
                Edit job=AutoClean.analyze(this,source,video,scan);
                AutoClean.check(scan);
                if(!job.hasRepairs()){
                    ui(()->{
                        done(null);
                        if(cancelJob){toast(this,"已取消处理");return;}
                        new AlertDialog.Builder(this).setTitle("未识别到明确水印")
                                .setMessage("原文件未改动，也没有另存副本。过淡、排列不规则或与背景混在一起的水印可能识别不到。")
                                .setPositiveButton("完成",null)
                                .setNeutralButton("手动去印",(d,k)->load(source,video,Editor.CLEAN)).show();
                    });
                    return;
                }
                ui(()->{
                    if(!cancelJob){
                        title.setText(job.corner!=null?"正在修复角标和账号文字":job.pattern!=null?"正在修复平铺水印":video?"正在修复视频":"正在修复图片");
                        hint.setText(video?"自动跟随水印位置。请保持轻剪在前台。":"正在用周围的画面填补水印，原图会保留。");
                    }
                });
                temp=File.createTempFile("qj_clean_",suffix,getCacheDir());
                Stage restoring=new Stage(scanEnd,96);
                restoring.progress(0);
                if(video)VideoExport.run(this,source,temp,job,restoring);
                else Photo.export(this,source,job,temp,png);
                AutoClean.check(scan);
                String filename="QJ_Clean_"+new java.text.SimpleDateFormat("yyyyMMdd_HHmmss_SSS",Locale.US).format(new Date())+suffix;
                ui(()->{if(!cancelJob)title.setText("正在保存到相册");});
                restoring.progress(100);
                Uri output=publish(temp,filename,video,png);
                remember(output,video);
                ui(()->{
                    done(null);
                    home();
                    showAutomaticResult(source,output,video);
                });
            }catch(Exception|OutOfMemoryError ex){
                android.util.Log.w("QingJian","Automatic repair failed",ex);
                boolean stopped=cancelJob||ex instanceof CancellationException;
                String message=ex.getMessage();
                ui(()->{
                    done(null);
                    if(stopped){toast(this,"已取消处理，原文件已保留");return;}
                    String reason=message!=null&&message.matches("(?s).*[一-鿿].*") ? message
                            : "请确认素材已下载到本机，并检查剩余空间。建议使用普通图片或 SDR 视频。";
                    new AlertDialog.Builder(this).setTitle("未能完成自动处理").setMessage(reason)
                        .setPositiveButton("知道了",null)
                        .setNeutralButton("手动编辑",(d,k)->load(source,isVideo,Editor.CLEAN)).show();
                });
            }finally{
                if(temp!=null)temp.delete();
            }
        });
    }

    private void showAutomaticResult(Uri original,Uri saved,boolean video){
        LinearLayout body=col(this);pad(body,21,18,21,4);
        add(body,txt(this,"已保存到相册",20,INK,true),MATCH,34);
        add(body,txt(this,(video?"Movies":"Pictures")+"/轻剪  ·  原件已保留",13,SUB,false),MATCH,24);
        spacer(body,10);
        ImageView image=add(body,new ImageView(this),MATCH,168);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setBackground(bg(image,LIGHT,13));image.setClipToOutline(true);
        image.setContentDescription("查看自动修复后的"+(video?"视频":"图片"));
        image.setOnClickListener(v->open(saved,video,false));
        TextView detail=add(body,line(this,"点预览查看完整作品",12,SUB,false),MATCH,36);
        detail.setGravity(Gravity.CENTER);
        LinearLayout row=add(body,row(this),MATCH,44);
        add(row,btn(this,"查看",PRIMARY,MINT,v->open(saved,video,false)),0,MATCH,1);
        spacer(row,10);
        add(row,btn(this,"分享",PRIMARY,MINT,v->open(saved,video,true)),0,MATCH,1);
        spacer(body,2);
        AlertDialog dialog=new AlertDialog.Builder(this).setView(body).setPositiveButton("完成",null)
                .setNeutralButton("手动修原件",(d,k)->load(original,video,Editor.CLEAN)).show();
        io.execute(()->{
            try{
                Bitmap after=getContentResolver().loadThumbnail(saved,new android.util.Size(800,800),null);
                ui(()->{if(dialog.isShowing())image.setImageBitmap(after);});
                if(video)return;
                Bitmap before=Photo.load(this,original,800);
                ui(()->{
                    if(!dialog.isShowing())return;
                    detail.setText("按住图片看原图，松开看修复效果");
                    image.setOnTouchListener((v,event)->{
                        switch(event.getActionMasked()){
                            case MotionEvent.ACTION_DOWN:
                                image.setImageBitmap(before);detail.setText("原图");return true;
                            case MotionEvent.ACTION_CANCEL:
                            case MotionEvent.ACTION_UP:
                                image.setImageBitmap(after);detail.setText("按住图片看原图，松开看修复效果");return true;
                            default:return true;
                        }
                    });
                });
            }catch(Exception|OutOfMemoryError ignored){
                ui(()->{if(dialog.isShowing()&&image.getDrawable()==null){
                    image.setVisibility(View.GONE);detail.setText("点「查看」检查处理效果");
                }});
            }
        });
    }
    void actions(Uri u,boolean video){
        new AlertDialog.Builder(this).setTitle(video?"已导出的视频":"已导出的图片")
            .setItems(new String[]{"查看作品","重新编辑副本","分享"},(d,i)->{if(i==1)load(u,video,video?Editor.TRIM:Editor.MASK);else open(u,video,i==2);})
            .setNegativeButton("取消",null).show();
    }
    void open(Uri uri,boolean video,boolean share){
        try{
            String type=getContentResolver().getType(uri);
            if(type==null)type=video?"video/*":"image/*";
            Intent i=new Intent(share?Intent.ACTION_SEND:Intent.ACTION_VIEW);
            if(share)i.putExtra(Intent.EXTRA_STREAM,uri).setType(type);else i.setDataAndType(uri,type);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(share?Intent.createChooser(i,"分享作品"):i);
        }catch(Exception ex){toast(this,"找不到文件或可打开它的应用");}
    }
}
