package cn.qingjian.studio;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.media.*;
import android.net.Uri;
import android.text.*;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.util.*;
import static cn.qingjian.studio.Ui.*;

final class Editor extends LinearLayout {
    static final int MASK=0,MARK=1,CROP=2,TRIM=3,CLEAN=4;
    private static final String[] names={"打码","加水印","裁剪","剪辑","去水印"};
    private static final int[] icons={R.drawable.i_mosaic,R.drawable.i_stamp,R.drawable.i_crop,R.drawable.i_cut,R.drawable.i_clean};
    final MainActivity a;
    final Uri uri;
    final boolean video;
    final long duration;
    final Bitmap[] frames=new Bitmap[8];
    final Board board;
    private final LinearLayout tools,tabs;
    private final ImageView undoBtn,redoBtn,eye;
    private final TextView title;
    private final LinearLayout exitPreview;
    boolean previewing;
    private final Deque<Edit> back=new ArrayDeque<>(),forward=new ArrayDeque<>();
    private ImageView playBtn,volume;
    private TextView counter,limits;
    private Timeline timeline;
    private SeekBar scrub;
    Edit e;
    int mode,selected=-1;
    boolean solid,forceNew;
    int repair=1;
    Edit beforeRepair;
    private int previousTool=MASK;
    float block=.032f;
    private boolean changed;
    private int tune;
    private MediaPlayer player;
    private Surface output;
    private boolean ready,suspended;
    private volatile boolean released;
    boolean playing;
    long position;

    Editor(MainActivity a,Uri uri,boolean video,Bitmap frame,Edit data,int tool){
        super(a); this.a=a;this.uri=uri;this.video=video;this.e=data;duration=video?e.endMs:0;
        setOrientation(VERTICAL);setBackgroundColor(WHITE);
        mode=tool==TRIM&&!video?MASK:tool;
        LinearLayout bar=add(this,row(a),MATCH,58);pad(bar,6,0,14,0);
        add(bar,action(a,R.drawable.i_close,"关闭编辑",v->a.leave()),43,46);
        title=add(bar,line(a,video?"视频剪辑":"图片编辑",17,INK,true),0,40,1);
        pad(title,3,0,0,0);
        title.setAutoSizeTextTypeUniformWithConfiguration(11,17,1,TypedValue.COMPLEX_UNIT_SP);
        eye=add(bar,action(a,R.drawable.i_eye,"预览成片",v->togglePreview()),39,44);
        undoBtn=add(bar,action(a,R.drawable.i_undo,"撤销",v->undo(false)),40,44);
        redoBtn=add(bar,action(a,R.drawable.i_redo,"重做",v->undo(true)),40,44);
        spacer(bar,8);add(bar,btn(a,"导出",WHITE,PRIMARY,v->a.prepareExport(this)),68,37);
        board=add(this,new Board(this,frame),MATCH,0,1);
        if(video){
            LinearLayout transport=add(this,row(a),MATCH,48);pad(transport,6,0,6,0);
            playBtn=add(transport,action(a,R.drawable.i_play,"播放选中片段",v->togglePlay()),42,44);
            counter=add(transport,line(a,"",12,INK,true),WRAP,WRAP);counter.setTypeface(Typeface.MONOSPACE);
            counter.setTextColor(PRIMARY);
            counter.setContentDescription("输入秒数精确定位");
            click(counter,0,8,v->positionDialog());
            scrub=add(transport,new PositionBar(this),0,42,1);scrub.setMax(10000);scrub.setContentDescription("定位视频");
            scrub.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onStartTrackingTouch(SeekBar s){pause();}
                public void onStopTrackingTouch(SeekBar s){}
                public void onProgressChanged(SeekBar s,int pos,boolean user){if(user)seek(pos*duration/10000L);}
            });
            volume=add(transport,action(a,R.drawable.i_sound,"关闭原声",v->{checkpoint();e.mute=!e.mute;volume();}),43,44);
            updateTime();
        }
        exitPreview=add(this,row(a),MATCH,62);
        exitPreview.setGravity(Gravity.CENTER);
        add(exitPreview,btn(a,"返回编辑",PRIMARY,MINT,v->togglePreview()),148,40);
        exitPreview.setVisibility(GONE);
        tools=add(this,col(a),MATCH,video?172:179);pad(tools,15,4,15,5);tools.setGravity(Gravity.CENTER_VERTICAL);
        View hair=add(this,new View(a),MATCH,1);hair.setBackgroundColor(LIGHT);
        tabs=add(this,row(a),MATCH,69);pad(tabs,14,4,14,4);tabs.setBackgroundColor(BG);
        refreshUi();
        if(video)makeStrip();
    }
    void togglePreview(){
        pause();beforeRepair=null;previewing=!previewing;
        int visible=previewing?GONE:VISIBLE;
        tabs.setVisibility(visible);tools.setVisibility(visible);
        undoBtn.setVisibility(visible);redoBtn.setVisibility(visible);
        exitPreview.setVisibility(previewing?VISIBLE:GONE);
        setIcon(eye,R.drawable.i_eye,previewing?PRIMARY:INK,22);
        eye.setContentDescription(previewing?"结束预览":"预览成片");
        title.setText(previewing?"成片预览":video?"视频剪辑":"图片编辑");
        board.resetView();
        if(previewing&&video){seek(e.startMs);if(ready)togglePlay();}
        else if(!previewing)panel();
    }
    private void makeStrip(){
        a.io.execute(()->{
            MediaMetadataRetriever r=new MediaMetadataRetriever();
            try{
                r.setDataSource(a,uri);
                for(int j=0;j<frames.length&&!released;j++){
                    final int k=j;
                    final Bitmap b=MainActivity.frame(r,(long)((j+.5)*duration/frames.length),e.width,e.height,192);
                    if(b!=null)a.ui(()->{if(!released){frames[k]=b;if(timeline!=null)timeline.invalidate();}});
                }
            }catch(Exception|OutOfMemoryError ignored){}
            finally{try{r.release();}catch(Exception ignored){}}
        });
    }
    boolean dirty(){return changed;}
    void saved(){changed=false;}
    private void historyButtons(){enable(undoBtn,!back.isEmpty());enable(redoBtn,!forward.isEmpty());}
    void checkpoint(){
        back.addLast(e.copy());forward.clear();changed=true;
        if(back.size()>28)back.removeFirst();historyButtons();
    }
    private void undo(boolean redo){
        Deque<Edit> from=redo?forward:back,to=redo?back:forward;
        if(from.isEmpty())return;
        pause();to.addLast(e);e=from.removeLast();changed=true;forceNew=false;
        selected=Math.min(selected,e.masks.size()-1);
        if(isRegionTool() && active()!=null && !accepts(active()))selected=-1;
        syncStyle();board.resetView();board.capture();refreshUi();
    }
    private void refreshUi(){
        historyButtons();tabs.removeAllViews();
        int[] order=video?new int[]{TRIM,CLEAN,MASK,MARK,CROP}:new int[]{MASK,CLEAN,MARK,CROP};
        for(int j:order){
            final int k=j;boolean on=k==mode;
            LinearLayout t=add(tabs,col(a),0,MATCH,1);t.setGravity(Gravity.CENTER);
            click(t,on?MINT:0,15,v->switchTool(k));
            t.setSelected(on);int col=on?PRIMARY:SUB;
            add(t,icon(a,icons[j],col,22,null),30,26);spacer(t,2);
            add(t,line(a,names[j],12,col,on),WRAP,WRAP);
        }
        panel();volume();updateTime();board.refresh();
    }
    Edit.Mask active(){return selected<0||selected>=e.masks.size()?null:e.masks.get(selected);}
    boolean isRegionTool(){return mode==MASK||mode==CLEAN;}
    boolean accepts(Edit.Mask m){return (mode==CLEAN)==(m.repair!=0);}
    private void switchTool(int k){
        pause();
        if(mode!=k) previousTool=mode;
        mode=k;forceNew=false;beforeRepair=null;
        if(isRegionTool() && (active()==null||!accepts(active()))){
            selected=-1;
            for(int j=e.masks.size()-1;j>=0;j--){
                Edit.Mask m=e.masks.get(j);
                if(accepts(m)&&position>=m.startMs&&position<m.endMs){selected=j;break;}
            }
        }
        syncStyle();board.resetView();board.capture();refreshUi();
    }
    private void syncStyle(){
        Edit.Mask m=active();
        if(m==null)return;
        if(m.repair>0)repair=m.repair;else {solid=m.solid;block=m.block;}
    }
    void select(int index){selected=index;syncStyle();panel();board.invalidate();}
    void panel(){
        tools.removeAllViews();timeline=null;limits=null;
        if(scrub!=null)scrub.invalidate();
        switch(mode){
            case CLEAN:
            case MASK:maskPanel();break;
            case MARK:markPanel();break;
            case CROP:cropPanel();break;
            case TRIM:trimPanel();break;
        }
    }
    private LinearLayout lane(int h){return add(tools,row(a),MATCH,h);}
    private void hint(String t){
        TextView v=add(tools,line(a,t,13,SUB,false),MATCH,31);
        v.setGravity(Gravity.CENTER);v.setAutoSizeTextTypeUniformWithConfiguration(10,13,1,TypedValue.COMPLEX_UNIT_SP);
    }
    private TextView option(LinearLayout line,String text,boolean current,View.OnClickListener listener){
        if(line.getChildCount()>0)spacer(line,7);
        TextView v=add(line,btn(a,text,current?PRIMARY:INK,current?MINT:LIGHT,listener),0,39,1);
        pad(v,2,0,2,0);v.setAutoSizeTextTypeUniformWithConfiguration(10,14,1,TypedValue.COMPLEX_UNIT_SP);
        v.setSelected(current);return v;
    }
    private void style(boolean black){
        if(active()!=null&&active().solid!=black){checkpoint();active().solid=black;}
        solid=black;panel();board.capture();board.invalidate();
    }
    private interface Slider {void change(int value);}
    private void slider(String label,int min,int max,int value,String suffix,Slider f){
        LinearLayout l=lane(42);add(l,line(a,label,13,SUB,false),WRAP,36);
        SeekBar s=add(l,new SeekBar(a),0,42,1);s.setMin(min);s.setMax(max);s.setProgress(value);
        s.setContentDescription(label);
        TextView num=add(l,line(a,value+suffix,13,INK,true),54,38);num.setGravity(Gravity.CENTER);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            boolean started;
            public void onStartTrackingTouch(SeekBar b){started=true;checkpoint();}
            public void onStopTrackingTouch(SeekBar b){started=false;}
            public void onProgressChanged(SeekBar b,int p,boolean user){
                if(!user)return;
                if(!started)checkpoint();
                f.change(p);num.setText(p+suffix);board.invalidate();
            }
        });
    }
    private void setRepair(int kind){
        pause();
        Edit.Mask m=active();
        if(m!=null&&kind!=m.repair){
            checkpoint();m.repair=kind;
            if(kind==2)board.suggest(m);
        }
        repair=kind;
        panel();board.capture();board.invalidate();
    }
    private void maskPanel(){
        boolean clean=mode==CLEAN;
        Edit.Mask m=active();
        int count=0,number=0;
        for(int i=0;i<e.masks.size();i++)if(accepts(e.masks.get(i))){
            count++;if(selected==i)number=count;
        }
        LinearLayout l=lane(44);
        if(clean){
            option(l,"自然填充",repair==1,v->setRepair(1));
            option(l,"仿制取样",repair==2,v->setRepair(2));
        }else{
            option(l,"马赛克",!solid,v->style(false));option(l,"黑块",solid,v->style(true));
        }
        option(l,"＋ 新增",forceNew,v->{pause();forceNew=true;select(-1);});
        spacer(l,6);
        ImageView remove=add(l,action(a,R.drawable.i_erase,"删除选中区域",v->{
            if(active()==null)return;pause();checkpoint();e.masks.remove(selected);select(-1);
        }),41,41);enable(remove,m!=null);
        spacer(tools,3);
        if(clean){
            LinearLayout compare=lane(41);
            TextView hold=option(compare,"按住对比",false,v->{});
            enable(hold,count>0);
            hold.setOnTouchListener((v,event)->{
                int action=event.getActionMasked();
                if(action==MotionEvent.ACTION_DOWN){
                    pause();beforeRepair=e.copy();
                    beforeRepair.masks.removeIf(x->x.repair!=0);
                    hold.setText("修复前");hold.setTextColor(PRIMARY);v.setPressed(true);
                }else if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
                    beforeRepair=null;hold.setText("按住对比");hold.setTextColor(INK);v.setPressed(false);
                }
                board.invalidate();return true;
            });
            TextView edge=option(compare,"裁去边标",false,v->cropOut());
            enable(edge,m!=null);
            if(repair==2){
                TextView reset=option(compare,"推荐取样",false,v->{
                    if(active()==null)return;
                    pause();checkpoint();board.suggest(active());
                    board.invalidate();panel();
                });
                enable(reset,m!=null);
            }else option(compare,"使用技巧",false,v->repairTips());
        }else if(!solid)slider("方块大小",8,120,Math.round(block*1000),"",value->{block=value/1000f;if(active()!=null)active().block=block;});
        else hint("不透明黑块适合遮挡姓名、证件号等敏感信息");
        if(video||count>0){
            LinearLayout r=lane(40);
            TextView pick=option(r,count==0?"区域列表":m==null?"共 "+count+" 处":"区域 "+number+" / "+count,false,v->pickMask());
            enable(pick,count>0);
            if(video){
                TextView time=option(r,"设置时段",m!=null&&(m.startMs>0||m.endMs<duration),v->timeDialog(true));
                enable(time,m!=null);
                TextView motion=option(r,m==null||m.keys.isEmpty()?(clean?"移动去印":"移动打码"):"关键帧 "+m.keys.size(),m!=null&&!m.keys.isEmpty(),v->motion());
                enable(motion,m!=null);
            }else option(r,clean?"清除修复":"清除打码",false,v->{
                checkpoint();e.masks.removeIf(this::accepts);select(-1);
            });
        }
        if(clean&&m!=null&&repair==2){
            if(e.donorRedacted(m,position))hint("取样包含打码内容，请移动橙框，避开隐私区域");
            else if(RectF.intersects(m.at(position),m.sourceAt(position)))hint("取样和水印重叠，请把橙框拖到干净的位置");
            else hint("已推荐取样位置，可拖动橙框微调背景");
        }
        else if(m!=null&&!m.keys.isEmpty())hint("点时间可精确定位，拖动选框记录新位置");
        else if(m!=null&&video&&(m.startMs>0||m.endMs<duration))hint("生效时段  "+precise(m.startMs)+" – "+precise(Math.min(duration,m.endMs)));
        else if(clean)hint(m!=null?"拖动绿框调整位置，拉动四角微调范围":"拖框圈住整个水印，留一点边距。双指可放大");
        else hint(m!=null?"拖动框内可移动，拉动四角可调整大小":"在画面上拖出遮挡区域，双指可缩放查看");
    }
    private void repairTips(){
        new AlertDialog.Builder(a).setTitle("怎样去得更干净？")
            .setMessage("天空、墙面等平整背景，用「自然填充」。双指放大，框住全部文字和阴影，周围多留几像素。\n\n重复纹理用「仿制取样」。轻剪会推荐相似的背景。也可将橙框拖到干净位置，避开水印和隐私信息。\n\n边角标志可以直接「裁去边标」。轻剪会计算保留面积较大的裁法。\n\n视频水印会移动时，点「移动去印」手动设置关键帧。多个水印可分开框选。\n\n不透明水印遮住的细节只能估算，导出前请预览检查。")
            .setPositiveButton("知道了",null).show();
    }
    // Only linear key interpolation is used, so the union of all endpoints
    // also bounds the complete trajectory. Keep the largest remaining strip.
    private void cropOut(){
        pause();Edit.Mask m=active();if(m==null)return;
        RectF box=new RectF(m.at(position));
        for(RectF key:m.keys.values())box.union(key);
        RectF c=e.crop;
        if(!RectF.intersects(box,c)){toast(a,"该水印已在画面外");return;}
        box.inset(-2f/e.width,-2f/e.height);
        RectF best=null;float area=0;
        for(int i=0;i<4;i++){
            RectF r=new RectF(c);
            if(i==0)r.left=box.right;else if(i==1)r.top=box.bottom;
            else if(i==2)r.right=box.left;else r.bottom=box.top;
            if(r.width()<.07f||r.height()<.07f)continue;
            if(r.width()*r.height()>area){best=r;area=r.width()*r.height();}
        }
        if(best==null){toast(a,"无法保留足够的画面，请缩小选框");return;}
        final RectF chosen=best;
        int pct=Math.round(100*area/(c.width()*c.height()));
        String side=(chosen.left>c.left?"左":chosen.right<c.right?"右":chosen.top>c.top?"上":"下");
        new AlertDialog.Builder(a).setTitle("裁掉"+side+"侧的水印？")
            .setMessage((video?"整段视频":"图片")+"将保留约 "+pct+"% 的画面，宽高比会改变。此操作可撤销。")
            .setNegativeButton("取消",null).setPositiveButton("裁去边标",(d,k)->{
                checkpoint();e.crop.set(chosen);e.masks.remove(selected);select(-1);board.resetView();
            }).show();
    }
    private void motion(){
        pause();
        final Edit.Mask m=active();if(m==null)return;
        if(m.keys.isEmpty()){
            new AlertDialog.Builder(a).setTitle(mode==CLEAN?"让修复框跟着水印移动":"让打码框跟着移动")
                .setMessage("记录起点后，拖动进度条或点时间数字精确定位，再移动或缩放选框。进度条下方的菱形表示关键帧。\n\n轻剪会在两次定位之间匀速移动选框。转弯时多设几个位置，导出前请点顶部眼睛检查。")
                .setPositiveButton("记录起点",(d,k)->{
                    if(position<m.startMs||position>=m.endMs)seek(m.startMs);
                    checkpoint();m.keys.put(position,new RectF(m.rect));panel();board.invalidate();
                }).setNegativeButton("取消",null).show();
            return;
        }
        Long[] ticks=m.keys.keySet().toArray(new Long[0]);
        String[] options=new String[ticks.length+2];
        options[0]="记录当前位置";options[1]="固定在当前位置，清除轨迹";
        for(int j=0;j<ticks.length;j++)options[j+2]="位置 "+(j+1)+"     "+String.format(Locale.US,"%.3f 秒",ticks[j]/1000.);
        new AlertDialog.Builder(a).setTitle("管理关键帧").setItems(options,(d,i)->{
            if(i==0){
                if(position<m.startMs||position>=m.endMs){toast(a,"请先定位到选框生效时段内");return;}
                checkpoint();m.editableAt(position);panel();board.invalidate();
            }else if(i==1){
                checkpoint();m.rect.set(m.at(position));m.keys.clear();panel();board.invalidate();
            }else{
                long t=ticks[i-2];seek(t);
                new AlertDialog.Builder(a).setTitle(options[i]).setMessage("关闭此窗口后，可直接移动或缩放这个位置的选框。")
                    .setPositiveButton("调整位置",null).setNegativeButton("删除此帧",(dd,kk)->{
                        checkpoint();if(m.keys.size()==1)m.rect.set(m.at(t));m.keys.remove(t);panel();board.invalidate();
                    }).show();
            }
        }).setNegativeButton("关闭",null).show();
    }
    private void pickMask(){
        pause();
        ArrayList<Integer> indices=new ArrayList<>();
        ArrayList<String> names=new ArrayList<>();
        for(int j=0;j<e.masks.size();j++){
            Edit.Mask m=e.masks.get(j);
            if(!accepts(m))continue;
            indices.add(j);
            String kind=m.repair==1?"自然填充":m.repair==2?"仿制取样":m.solid?"黑块":"马赛克";
            names.add(indices.size()+"   "+kind+(video?"    "+precise(m.startMs)+" – "+precise(Math.min(duration,m.endMs)):""));
        }
        new AlertDialog.Builder(a).setTitle(mode==CLEAN?"选择去水印区域":"选择打码区域").setItems(names.toArray(new String[0]),(d,k)->{
            forceNew=false;
            int index=indices.get(k);
            if(video)seek(e.masks.get(index).startMs);
            select(index);
        }).setNegativeButton("取消",null).show();
    }
    private void markPanel(){
        boolean has=e.hasMark();
        LinearLayout src=lane(43);
        option(src,e.text.isEmpty()?"文字水印":"改文字",has&&e.logo==null,v->textDialog());
        option(src,"图片水印",e.logo!=null,v->a.logo());
        if(has){
            option(src,e.tile?"平铺中":"平铺",e.tile,v->{checkpoint();e.tile=!e.tile;panel();board.invalidate();});
            spacer(src,4);
            add(src,action(a,R.drawable.i_erase,"移除水印",v->{checkpoint();e.logo=null;e.text="";e.tile=false;panel();board.invalidate();}),37,40);
            LinearLayout props=lane(40);
            String[] labels={"大小","透明度","角度"};
            for(int j=0;j<3;j++){final int t=j;option(props,labels[j],tune==j,v->{tune=t;panel();});}
            if(e.logo==null)option(props,"颜色",tune==3,v->{tune=3;panel();});
            if(tune==0)slider("大小",1,24,Math.round(e.size*100),"%",p->e.size=p/100f);
            else if(tune==1)slider("透明度",0,95,Math.round(100-e.alpha*100f/255f),"%",p->e.alpha=Math.round(255*(100-p)/100f));
            else if(tune==2)slider("旋转",-90,90,(int)e.angle,"°",p->e.angle=p);
            else{
                LinearLayout colors=lane(42);
                for(int color:new int[]{WHITE,0xff111315,0xffffd054,0xfff65b52,0xffffa6c7,0xff57f8bd,0xff75baff}){
                    FrameLayout holder=add(colors,new FrameLayout(a),0,42,1);
                    View swatch=new View(a);GradientDrawable g=bg(swatch,color,18);
                    g.setStroke(dp(a,e.color==color?3:1),e.color==color?PRIMARY:0xffd7dedb);swatch.setBackground(g);
                    holder.addView(swatch,new FrameLayout.LayoutParams(dp(a,28),dp(a,28),Gravity.CENTER));
                    holder.setOnClickListener(v->{checkpoint();e.color=color;board.invalidate();panel();});
                }
            }
            hint(e.tile?"拖动调整平铺位置，点「平铺中」切换为单个":"轻点或拖动画面，调整水印位置");
        }else{
            spacer(tools,12);hint("输入文字或选择标志图片，可调整角度和透明度");
        }
    }
    private void textDialog(){
        pause();EditText input=new EditText(a);
        input.setText(e.text);input.setHint("输入水印文字");input.setSingleLine();input.setSelection(input.length());
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(80)});
        LinearLayout r=row(a);pad(r,20,10,20,4);add(r,input,MATCH,54);
        AlertDialog d=new AlertDialog.Builder(a).setTitle("文字水印").setView(r)
            .setNegativeButton("取消",null).setPositiveButton("添加",null).create();
        d.setOnShowListener(x->{input.requestFocus();d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String s=input.getText().toString().trim();
            if(s.isEmpty()){input.setError("请输入文字");return;}
            checkpoint();e.logo=null;e.text=s;tune=0;panel();board.invalidate();d.dismiss();
        });});
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.show();
    }
    void setLogo(Bitmap b){checkpoint();e.logo=b;e.text="";tune=0;panel();board.invalidate();}
    private void cropPanel(){
        RectF r=e.crop;
        hint("拖动边角自由裁剪，拖动框内移动位置");
        LinearLayout ratios=lane(47);
        float[] aspect={1,3f/4,4f/3,9f/16,16f/9};String[] labels={"1:1","3:4","4:3","9:16","16:9"};
        for(int j=0;j<aspect.length;j++){
            final float k=aspect[j];
            option(ratios,labels[j],Math.abs(r.width()*e.width/(r.height()*e.height)-k)<.001,v->{
                checkpoint();
                float rel=k*e.height/e.width,w=Math.min(1,rel),h=Math.min(1,1/rel);
                r.set((1-w)/2,(1-h)/2,(1+w)/2,(1+h)/2);board.resetView();panel();
            });
        }
        LinearLayout controls=lane(46);
        option(controls,"还原裁剪",false,v->{checkpoint();e.crop.set(0,0,1,1);board.resetView();panel();});
        if(!video)option(controls,"顺时针 90°",false,v->{
            checkpoint();rotateRect(e.crop);for(Edit.Mask m:e.masks){
                rotateRect(m.rect);float x=m.offsetX;m.offsetX=-m.offsetY;m.offsetY=x;
            }
            int w=e.width;e.width=e.height;e.height=w;e.turns=(e.turns+1)%4;
            board.resetView();panel();
        });
        option(controls,"完成裁剪",true,v->switchTool(previousTool==CROP?(video?TRIM:MASK):previousTool));
        hint("选区  "+Math.round(r.width()*e.width)+" × "+Math.round(r.height()*e.height)+"  像素");
    }
    private static void rotateRect(RectF r){r.set(1-r.bottom,r.left,1-r.top,r.right);}
    long minimum(){return Math.min(duration,200);}
    private void trimPanel(){
        limits=add(tools,line(a,"",13,INK,true),MATCH,28);
        limits.setGravity(Gravity.CENTER);limits.setAutoSizeTextTypeUniformWithConfiguration(10,13,1,TypedValue.COMPLEX_UNIT_SP);limits.setOnClickListener(v->timeDialog(false));
        timeline=add(tools,new Timeline(this),MATCH,67);
        LinearLayout opts=lane(46);
        option(opts,"精确截取",true,v->timeDialog(false));
        option(opts,"保存当前帧",false,v->a.saveFrame(this));
        option(opts,"还原时长",false,v->{pause();checkpoint();e.startMs=0;e.endMs=duration;seek(0);});
        updateTime();
    }
    private EditText seconds(LinearLayout g,String label,long t){
        add(g,txt(a,label,13,SUB,false),MATCH,30);
        EditText x=add(g,new EditText(a),MATCH,45);
        x.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);
        x.setText(String.format(Locale.US,"%.3f",t/1000.));x.setSelectAllOnFocus(true);
        x.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12)});
        return x;
    }
    private void positionDialog(){
        pause();
        LinearLayout g=col(a);pad(g,24,12,24,4);
        EditText input=seconds(g,"定位到原视频（秒）",position);
        LinearLayout nudge=add(g,row(a),MATCH,49);
        for(int step:new int[]{-1000,-100,100,1000}){
            option(nudge,(step<0?"−":"+")+(Math.abs(step)==100?"0.1":"1")+" 秒",false,v->{
                try{
                    long now=Math.round(Double.parseDouble(input.getText().toString())*1000);
                    long dest=Math.min(duration-1,Math.max(0,now+step));
                    input.setText(String.format(Locale.US,"%.3f",dest/1000.));
                }catch(NumberFormatException ignored){input.setError("请输入秒数");}
            });
        }
        AlertDialog d=new AlertDialog.Builder(a).setTitle("精确定位").setView(g)
            .setNegativeButton("取消",null).setPositiveButton("跳转",null).show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try{
                long ms=Math.round(Double.parseDouble(input.getText().toString())*1000);
                if(ms<0||ms>duration)throw new NumberFormatException();
                seek(ms);d.dismiss();
            }catch(NumberFormatException ex){input.setError("请输入原视频范围内的秒数");}
        });
    }
    private void timeDialog(boolean mask){
        pause();
        Edit.Mask m=mask?active():null;if(mask&&m==null)return;
        LinearLayout g=col(a);pad(g,22,9,22,5);
        add(g,txt(a,"原视频时长 "+String.format(Locale.US,"%.3f",duration/1000.)+" 秒",14,SUB,false),MATCH,32);
        LinearLayout r=add(g,row(a),MATCH,WRAP);
        EditText from=seconds(add(r,col(a),0,WRAP,1),"开始（秒）",mask?m.startMs:e.startMs);
        spacer(r,12);
        EditText to=seconds(add(r,col(a),0,WRAP,1),"结束（秒）",mask?Math.min(duration,m.endMs):e.endMs);
        spacer(g,7);
        LinearLayout shortcuts=add(g,row(a),MATCH,42);
        String s=String.format(Locale.US,"%.3f",position/1000.);
        option(shortcuts,"当前为起点",false,v->from.setText(s));option(shortcuts,"当前为终点",false,v->to.setText(s));
        TextView error=add(g,txt(a,"",13,RED,false),MATCH,WRAP);
        AlertDialog d=new AlertDialog.Builder(a).setTitle(mask?(mode==CLEAN?"去水印生效时段":"打码生效时段"):"截取保留片段").setView(g)
            .setPositiveButton("确定",null).setNegativeButton("取消",null)
            .setNeutralButton("全片",(dialog,k)->{
                checkpoint();
                if(mask){m.startMs=0;m.endMs=Long.MAX_VALUE;}else{e.startMs=0;e.endMs=duration;}
                panel();seek(0);
            }).show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try{
                long l=Math.round(Double.parseDouble(from.getText().toString())*1000);
                long h=Math.round(Double.parseDouble(to.getText().toString())*1000);
                if(l<0||h>duration||h-l<(mask?1:minimum()))throw new NumberFormatException();
                checkpoint();if(mask){m.startMs=l;m.endMs=h;}else{e.startMs=l;e.endMs=h;}
                panel();seek(l);d.dismiss();
            }catch(NumberFormatException ex){error.setText(mask?"请在原视频内选择有效的起止时间":"请检查起止时间，至少保留 0.2 秒");}
        });
    }
    // TextureView and the codec are paused/released before offline rendering.
    void surface(SurfaceTexture s){
        dropPlayer();if(output!=null){output.release();output=null;}
        if(s!=null){output=new Surface(s);if(!suspended&&!released)openPlayer();}
    }
    void suspendPlayer(){suspended=true;dropPlayer();}
    void resumePlayer(){suspended=false;if(output!=null&&!released)openPlayer();}
    private void openPlayer(){
        if(!video||output==null||player!=null)return;
        try{
            MediaPlayer p=new MediaPlayer();player=p;p.setSurface(output);
            p.setOnPreparedListener(mp->{
                if(player!=mp||released)return;
                ready=true;volume();seek(position);
            });
            p.setOnCompletionListener(mp->{if(player==mp){pause();seek(e.startMs);}});
            p.setOnErrorListener((mp,what,extra)->{
                if(player==mp){dropPlayer();toast(a,"该视频无法预览，请尝试普通 MP4 文件");}return true;
            });
            p.setDataSource(a,uri);p.prepareAsync();
        }catch(Exception ex){dropPlayer();toast(a,"无法播放此视频");}
    }
    private void dropPlayer(){
        pause();ready=false;
        if(player!=null){MediaPlayer old=player;player=null;old.release();}
    }
    private void volume(){
        if(!video)return;
        setIcon(volume,e.mute?R.drawable.i_mute:R.drawable.i_sound,e.mute?RED:INK,21);
        volume.setContentDescription(e.mute?"恢复原声":"关闭原声");
        float f=e.mute?0:1;if(ready)try{player.setVolume(f,f);}catch(Exception ignored){}
    }
    private final Runnable tick=new Runnable(){public void run(){
        if(!playing||!ready)return;
        try{
            position=Math.max(0,player.getCurrentPosition());
            if(position>=e.endMs){pause();seek(e.startMs);return;}
            updateTime();postDelayed(this,34);
        }catch(Exception ex){pause();}
    }};
    void updateTime(){
        if(!video)return;
        if(counter!=null)counter.setText(clock(position)+" / "+clock(duration));
        if(scrub!=null&&!scrub.isPressed()){
            scrub.setProgress((int)(position*10000L/duration));
            scrub.invalidate();
        }
        if(timeline!=null)timeline.invalidate();
        if(limits!=null&&!playing)limits.setText(precise(e.startMs)+" – "+precise(e.endMs)+"  ·  保留 "+precise(e.endMs-e.startMs));
        board.invalidate();
    }
    void seek(long ms){
        long lo=previewing?e.startMs:0,hi=previewing?e.endMs:duration;
        position=Math.min(hi-1,Math.max(lo,ms));
        if(ready)try{player.seekTo(position,MediaPlayer.SEEK_CLOSEST);}catch(IllegalStateException ignored){}
        updateTime();
    }
    void togglePlay(){
        if(playing){pause();return;}
        if(!ready){toast(a,"正在准备视频，请稍候");return;}
        try{
            if(position<e.startMs||position>=e.endMs-40)seek(e.startMs);
            player.start();playing=true;setIcon(playBtn,R.drawable.i_pause,PRIMARY,21);playBtn.setContentDescription("暂停");
            postDelayed(tick,45);
        }catch(Exception ex){pause();toast(a,"暂时无法播放");}
    }
    void pause(){
        if(!video||!playing)return;playing=false;removeCallbacks(tick);
        if(ready)try{position=Math.max(0,Math.min(duration-1,player.getCurrentPosition()));updateTime();}catch(IllegalStateException ignored){}
        if(ready)try{player.pause();}catch(IllegalStateException ignored){}
        board.capture();setIcon(playBtn,R.drawable.i_play,INK,21);playBtn.setContentDescription("播放选中片段");board.invalidate();
    }
    void release(){board.stop();released=true;dropPlayer();if(output!=null)output.release();output=null;}
}
