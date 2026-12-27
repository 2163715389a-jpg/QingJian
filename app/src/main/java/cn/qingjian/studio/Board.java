package cn.qingjian.studio;

import android.graphics.*;
import android.os.SystemClock;
import android.view.*;
import android.widget.FrameLayout;
import static cn.qingjian.studio.Ui.*;

final class Board extends FrameLayout implements TextureView.SurfaceTextureListener {
    private final Editor ed;
    private final Bitmap original;
    private Bitmap preview,sample;
    private int shownTurns;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final RectF full=new RectF(),crop=new RectF(),shown=new RectF(),initial=new RectF();
    private final RectF basis=new RectF();
    private final TextureView video;
    private int gesture;
    private float downX,downY,zoom=1,panX,panY,span,origZoom,focalX,focalY;
    private boolean moved,pinching,rendered;
    private long prevCapture;
    private static final int MOVE=16, NEW=32, MARK=64, SOURCE=128;
    private static final int L=1,T=2,R=4,B=8;
    Board(Editor editor,Bitmap frame){
        super(editor.a);ed=editor;preview=original=frame;
        setBackgroundColor(0xff101818);setContentDescription("编辑画布，双指缩放查看");
        if(ed.video){
            video=new TextureView(ed.a);video.setSurfaceTextureListener(this);
            video.setOpaque(false);video.setPivotX(0);video.setPivotY(0);
            addView(video,new FrameLayout.LayoutParams(MATCH,MATCH));
        }else video=null;
    }
    void resetView(){zoom=1;panX=panY=0;refresh();}
    void refresh(){
        if(!ed.video&&shownTurns!=ed.e.turns){
            shownTurns=ed.e.turns;preview=Photo.rotate(original,shownTurns);
        }
        layoutImage();invalidate();
    }
    private RectF mapped(RectF r,RectF out){
        out.set(full.left+r.left*full.width(),full.top+r.top*full.height(),
                full.left+r.right*full.width(),full.top+r.bottom*full.height());return out;
    }
    private void layoutImage(){
        if(getWidth()<2||getHeight()<2)return;
        Edit e=ed.e;
        boolean cutting=ed.mode==Editor.CROP&&!ed.previewing;
        if(cutting)basis.set(0,0,1,1);else basis.set(e.crop);
        float pad=dp(this,cutting?20:8);
        float availW=Math.max(1,getWidth()-2*pad),availH=Math.max(1,getHeight()-2*pad);
        float k=Math.min(availW/(basis.width()*e.width),availH/(basis.height()*e.height))*(cutting?1:zoom);
        float w=e.width*k,h=e.height*k;
        float dx=Math.max(0,(w*basis.width()-availW)/2),dy=Math.max(0,(h*basis.height()-availH)/2);
        panX=clamp(panX,-dx,dx);panY=clamp(panY,-dy,dy);
        float x=getWidth()*.5f+panX-w*basis.centerX(),y=getHeight()*.5f+panY-h*basis.centerY();
        full.set(x,y,x+w,y+h);
        mapped(e.crop,crop);mapped(basis,shown);
        if(video!=null){
            video.setTranslationX(x);video.setTranslationY(y);
            video.setScaleX(w/getWidth());video.setScaleY(h/getHeight());
        }
    }
    @Override protected void onSizeChanged(int w,int h,int ow,int oh){super.onSizeChanged(w,h,ow,oh);layoutImage();}
    @Override protected void dispatchDraw(Canvas c){
        if(full.isEmpty())layoutImage();
        if(full.isEmpty())return;
        c.save();c.clipRect(shown);
        // The first draw creates the TextureView surface, even before the first frame.
        if(video!=null)super.dispatchDraw(c);
        if((video==null||!rendered)&&preview!=null)c.drawBitmap(preview,null,full,paint);
        Photo.drawMasks(c,ed.video&&rendered?sample:preview,full,
                ed.beforeRepair!=null?ed.beforeRepair:ed.e,ed.position);
        ed.e.drawMark(c,crop);
        c.restore();
        if(ed.previewing||ed.beforeRepair!=null)return;
        if(ed.mode==Editor.CROP){
            c.save();c.clipRect(full);c.clipOutRect(crop);c.drawColor(0x9d030910);c.restore();
            border(c,crop,true);
        }else if(ed.isRegionTool()&&!ed.playing){
            Edit.Mask m=ed.active();
            if(m!=null&&ed.position>=m.startMs&&ed.position<m.endMs){
                RectF b=mapped(m.at(ed.position),new RectF());
                if(m.repair==2)sourceOutline(c,mapped(m.sourceAt(ed.position),new RectF()),b);
                if(RectF.intersects(b,shown))border(c,b,false);
            }
        }
    }
    private void sourceOutline(Canvas c,RectF src,RectF dest){
        int save=c.save();c.clipRect(shown);
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);p.setColor(0x800b2123);p.setStrokeWidth(dp(this,3));
        c.drawRect(src,p);
        p.setStrokeWidth(dp(this,2));p.setColor(0xffffc252);
        p.setPathEffect(new DashPathEffect(new float[]{dp(this,6),dp(this,3)},0));
        c.drawRect(src,p);
        if(!RectF.intersects(src,dest)){
            p.setStrokeWidth(dp(this,1));
            c.drawLine(src.centerX(),src.centerY(),dest.centerX(),dest.centerY(),p);
        }
        p.setPathEffect(null);p.setStrokeWidth(dp(this,2));
        c.drawCircle(src.centerX(),src.centerY(),dp(this,5),p);
        c.restoreToCount(save);
    }
    private void border(Canvas c,RectF b,boolean grid){
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        if(grid){
            p.setColor(0x98ffffff);p.setStrokeWidth(dp(this,1));
            for(int i=1;i<3;i++){
                float x=b.left+b.width()*i/3,y=b.top+b.height()*i/3;
                c.drawLine(x,b.top,x,b.bottom,p);c.drawLine(b.left,y,b.right,y,p);
            }
        }
        p.setColor(0x70000000);p.setStrokeWidth(dp(this,3));c.drawRect(b,p);
        p.setColor(grid?WHITE:0xff68ffcc);p.setStrokeWidth(dp(this,1.4f));c.drawRect(b,p);
        for(int i=0;i<4;i++){
            float x=(i&1)==0?b.left:b.right, y=i<2?b.top:b.bottom;
            if(grid){
                float s=Math.min(dp(this,20),Math.min(b.width(),b.height())*.35f);
                p.setStrokeWidth(dp(this,3.5f));p.setStrokeCap(Paint.Cap.SQUARE);
                c.drawLine(x,y,x+((i&1)==0?s:-s),y,p);c.drawLine(x,y,x,y+(i<2?s:-s),p);
            }else{
                p.setStyle(Paint.Style.FILL);p.setColor(0xff006657);c.drawCircle(x,y,dp(this,5),p);
                p.setColor(WHITE);c.drawCircle(x,y,dp(this,3.6f),p);
            }
        }
    }
    private int hit(RectF r,float x,float y,boolean cutting){
        RectF b=mapped(r,new RectF());float d=dp(this,cutting?20:15);
        if(x<b.left-d||x>b.right+d||y<b.top-d||y>b.bottom+d)return 0;
        int h=0;float ex=Math.min(d,b.width()*.28f),ey=Math.min(d,b.height()*.28f);
        if(x<b.left+ex)h|=L;else if(x>b.right-ex)h|=R;
        if(y<b.top+ey)h|=T;else if(y>b.bottom-ey)h|=B;
        if(!cutting&&h!=0&&Integer.bitCount(h)<2)h=0;
        return h==0?(b.contains(x,y)?MOVE:0):h;
    }
    private float nx(float x){return (x-full.left)/full.width();}
    private float ny(float y){return (y-full.top)/full.height();}
    private float distance(MotionEvent e){return (float)Math.hypot(e.getX(0)-e.getX(1),e.getY(0)-e.getY(1));}
    @Override public boolean onTouchEvent(MotionEvent ev){
        float x=ev.getX(),y=ev.getY();int act=ev.getActionMasked();
        if(full.isEmpty())return false;
        if(ed.beforeRepair!=null)return true;
        if(ed.previewing){
            if(act==MotionEvent.ACTION_UP){if(ed.video)ed.togglePlay();else ed.togglePreview();}
            return true;
        }
        if(act==MotionEvent.ACTION_DOWN){
            getParent().requestDisallowInterceptTouchEvent(true);
            ed.pause();downX=x;downY=y;pinching=moved=false;gesture=0;
            if(ed.mode==Editor.CROP){
                initial.set(ed.e.crop);gesture=hit(initial,x,y,true);
            }else if(ed.isRegionTool()){
                int index=-1;
                Edit.Mask current=ed.active();
                if(!ed.forceNew&&current!=null&&current.repair==2&&ed.position>=current.startMs&&ed.position<current.endMs){
                    RectF src=current.sourceAt(ed.position);
                    RectF sampleBox=mapped(src,new RectF());
                    RectF dest=mapped(current.at(ed.position),new RectF());
                    // Let the user recover a clone source even when the boxes coincide.
                    if(shown.contains(x,y)&&(Math.hypot(x-sampleBox.centerX(),y-sampleBox.centerY())<dp(this,9)||
                            (sampleBox.contains(x,y)&&!dest.contains(x,y)))){
                        gesture=SOURCE;initial.set(src);return true;
                    }
                }
                for(int k=ed.e.masks.size()-1;k>=0;k--){
                    Edit.Mask m=ed.e.masks.get(k);
                    if(!ed.accepts(m)||ed.position<m.startMs||ed.position>=m.endMs)continue;
                    RectF target=m.at(ed.position);
                    int t=hit(target,x,y,false);
                    if(t!=0&&!ed.forceNew){index=k;gesture=t;initial.set(target);break;}
                }
                if(index<0&&shown.contains(x,y))gesture=NEW;
                if(index>=0&&index!=ed.selected)ed.select(index);
            }else if(ed.mode==Editor.MARK&&ed.e.hasMark()&&crop.contains(x,y)){
                gesture=MARK; initial.set(ed.e.markX,ed.e.markY,0,0);
            }
            return true;
        }
        if(act==MotionEvent.ACTION_POINTER_DOWN&&ev.getPointerCount()==2&&ed.mode!=Editor.CROP&&!moved){
            pinching=true;gesture=0;origZoom=zoom;span=Math.max(1,distance(ev));
            focalX=nx((ev.getX(0)+ev.getX(1))/2);focalY=ny((ev.getY(0)+ev.getY(1))/2);return true;
        }
        if(pinching){
            if(act==MotionEvent.ACTION_MOVE&&ev.getPointerCount()==2){
                zoom=clamp(origZoom*distance(ev)/span,1f,6f);layoutImage();
                panX+=(ev.getX(0)+ev.getX(1))*.5f-(full.left+focalX*full.width());
                panY+=(ev.getY(0)+ev.getY(1))*.5f-(full.top+focalY*full.height());
                refresh();
            }
            if(act==MotionEvent.ACTION_UP||act==MotionEvent.ACTION_CANCEL)getParent().requestDisallowInterceptTouchEvent(false);
            return true;
        }
        if(act==MotionEvent.ACTION_UP&&ev.getPointerCount()==1&&gesture!=0&&
           (moved||Math.hypot(x-downX,y-downY)>=dp(this,3))){
            // A short, fast swipe can deliver its final coordinate only on release.
            MotionEvent finish=MotionEvent.obtain(ev);
            finish.setAction(MotionEvent.ACTION_MOVE);
            onTouchEvent(finish);finish.recycle();
        }
        if(act==MotionEvent.ACTION_CANCEL||act==MotionEvent.ACTION_UP){
            getParent().requestDisallowInterceptTouchEvent(false);
            if(!moved&&gesture==MARK&&act==MotionEvent.ACTION_UP){ed.checkpoint();placeMark(x,y);}
            if(!moved&&ed.mode==Editor.TRIM&&act==MotionEvent.ACTION_UP)ed.togglePlay();
            if(moved&&ed.isRegionTool()){
                if(gesture==NEW&&ed.active()!=null&&ed.active().repair==2)suggest(ed.active());
                else capture();
                ed.select(ed.selected);
            }
            else if(!moved&&gesture==NEW&&act==MotionEvent.ACTION_UP)ed.select(-1);
            if(moved&&ed.mode==Editor.CROP)ed.panel();
            gesture=0;refresh();return true;
        }
        if(act!=MotionEvent.ACTION_MOVE||gesture==0||ev.getPointerCount()!=1)return true;
        if(!moved){
            if(Math.hypot(x-downX,y-downY)<dp(this,3))return true;
            ed.checkpoint();moved=true;
            if(gesture==NEW){
                Edit.Mask m=new Edit.Mask();
                m.repair=ed.mode==Editor.CLEAN?ed.repair:0;
                m.solid=m.repair==0&&ed.solid;m.block=ed.block;
                ed.e.masks.add(m);ed.selected=ed.e.masks.size()-1;ed.forceNew=false;
            }
        }
        if(gesture==MARK){placeMark(x,y);refresh();return true;}
        if(gesture==SOURCE){
            Edit.Mask m=ed.active();if(m==null)return true;
            RectF dst=m.at(ed.position);
            float sx=clamp(initial.left+(x-downX)/full.width(),0,1-dst.width());
            float sy=clamp(initial.top+(y-downY)/full.height(),0,1-dst.height());
            m.offsetX=sx-dst.left;m.offsetY=sy-dst.top;
            invalidate();return true;
        }
        RectF r;
        if(ed.mode==Editor.CROP)r=ed.e.crop;else if(ed.active()!=null)r=ed.active().editableAt(ed.position);else return true;
        float dx=(x-downX)/full.width(),dy=(y-downY)/full.height();
        float minX=ed.mode==Editor.CROP?.07f:Math.min(.05f,dp(this,9)/full.width());
        float minY=ed.mode==Editor.CROP?.07f:Math.min(.05f,dp(this,9)/full.height());
        if(gesture==NEW){
            float a=clamp(nx(downX),0,1),b=clamp(ny(downY),0,1);
            float x1=clamp(nx(x),basis.left,basis.right),y1=clamp(ny(y),basis.top,basis.bottom);
            float l=Math.min(Math.min(a,x1),basis.right-minX),t=Math.min(Math.min(b,y1),basis.bottom-minY);
            r.set(l,t,Math.max(l+minX,Math.max(a,x1)),Math.max(t+minY,Math.max(b,y1)));
        }else if(gesture==MOVE){
            r.set(initial);
            float ml=Math.min(basis.left,initial.left),mt=Math.min(basis.top,initial.top);
            r.offset(clamp(dx,ml-initial.left,Math.max(initial.right,basis.right)-initial.right),
                clamp(dy,mt-initial.top,Math.max(initial.bottom,basis.bottom)-initial.bottom));
        }else{
            if((gesture&L)!=0)r.left=clamp(initial.left+dx,0,initial.right-minX);
            if((gesture&R)!=0)r.right=clamp(initial.right+dx,initial.left+minX,1);
            if((gesture&T)!=0)r.top=clamp(initial.top+dy,0,initial.bottom-minY);
            if((gesture&B)!=0)r.bottom=clamp(initial.bottom+dy,initial.top+minY,1);
        }
        if(gesture==NEW&&ed.active()!=null){
            if(ed.active().repair==2)ed.active().suggestSource(ed.position,basis,ed.e.width,ed.e.height);
            if(sample==null)capture();
        }
        refresh();return true;
    }
    private void placeMark(float x,float y){
        ed.e.markX=clamp((x-crop.left)/crop.width(),0,1);
        ed.e.markY=clamp((y-crop.top)/crop.height(),0,1);
    }
    void suggest(Edit.Mask m){
        capture();
        SampleFinder.suggest(ed.video&&rendered?sample:preview,ed.e,m,ed.position);
    }
    void capture(){
        if(video==null||!rendered||!video.isAvailable())return;
        int edge=0;
        for(Edit.Mask m:ed.e.masks){
            if(m.repair!=0){edge=ed.playing?640:1080;break;}
            if(!m.solid)edge=280;
        }
        if(edge==0){sample=null;return;}
        try{
            float f=Math.min(1f,(float)edge/Math.max(ed.e.width,ed.e.height));
            int w=Math.max(1,Math.round(ed.e.width*f)),h=Math.max(1,Math.round(ed.e.height*f));
            if(sample==null||w!=sample.getWidth()||h!=sample.getHeight())
                sample=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            sample=video.getBitmap(sample);prevCapture=SystemClock.uptimeMillis();
        }catch(RuntimeException|OutOfMemoryError ex){sample=null;}
    }
    void stop(){removeCallbacks(snapshot);sample=null;}
    private final Runnable snapshot=()->{capture();invalidate();};
    @Override public void onSurfaceTextureAvailable(SurfaceTexture s,int w,int h){ed.surface(s);}
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s,int w,int h){}
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s){rendered=false;ed.surface(null);return true;}
    @Override public void onSurfaceTextureUpdated(SurfaceTexture s){
        rendered=true;
        if(!ed.playing||SystemClock.uptimeMillis()-prevCapture>32){
            removeCallbacks(snapshot);post(snapshot);
        }
        invalidate();
    }
}
