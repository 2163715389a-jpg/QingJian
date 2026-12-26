package cn.qingjian.studio;

import android.graphics.*;
import android.view.*;
import static cn.qingjian.studio.Ui.*;

/** Selection handles set in/out points. A drag in the filmstrip scrubs the source. */
final class Timeline extends View {
    final Editor ed;int drag;
    final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    final RectF r=new RectF();float left,breadth,grab;
    Timeline(Editor ed){super(ed.a);this.ed=ed;setContentDescription("片段时间轴，拖动两端截取视频，拖动中间预览");}
    float px(long t){return left+breadth*t/ed.duration;}
    @Override protected void onDraw(Canvas c){
        left=dp(this,14);breadth=getWidth()-2*left;
        float h=getHeight(),pad=dp(this,6);
        r.set(left,pad,left+breadth,h-pad);
        p.setColor(0xff263837);c.drawRect(r,p);
        c.save();c.clipRect(r);
        int n=ed.frames.length;
        for(int j=0;j<n;j++){
            Bitmap b=ed.frames[j];if(b==null)continue;
            float x=left+breadth*j/n,w=breadth/n;
            c.save();c.clipRect(x,pad,x+w+1,h-pad);
            float f=Math.max(w/b.getWidth(),(h-2*pad)/b.getHeight());
            float bw=b.getWidth()*f,bh=b.getHeight()*f;
            r.set(x+(w-bw)*.5f,(h-bh)*.5f,x+(w+bw)*.5f,(h+bh)*.5f);
            c.drawBitmap(b,null,r,p);c.restore();
        }
        float x=px(ed.e.startMs),y=px(ed.e.endMs);
        p.setColor(0xb9061317);
        c.drawRect(0,0,x,h,p);c.drawRect(y,0,getWidth(),h,p);
        p.setColor(PRIMARY);
        c.drawRect(x,pad,y,pad+dp(this,2.5f),p);
        c.drawRect(x,h-pad-dp(this,2.5f),y,h-pad,p);
        c.restore();
        for(int j=0;j<2;j++){
            float center=j==0?x-left*.45f:y+left*.45f;
            p.setColor(PRIMARY);r.set(center-left*.55f,pad,center+left*.55f,h-pad);
            c.drawRoundRect(r,dp(this,4),dp(this,4),p);
            p.setColor(WHITE);
            c.drawRoundRect(center-dp(this,1),h*.35f,center+dp(this,1),h*.65f,dp(this,1),dp(this,1),p);
        }
        float m=px(ed.position);
        p.setColor(0x80001612);p.setStrokeWidth(dp(this,4));c.drawLine(m,1,m,h-1,p);
        p.setColor(WHITE);p.setStrokeWidth(dp(this,2));c.drawLine(m,1,m,h-1,p);
    }
    @Override public boolean onTouchEvent(MotionEvent ev){
        if(breadth<=0)return false;
        float x=ev.getX();
        if(ev.getActionMasked()==MotionEvent.ACTION_DOWN){
            ed.pause();getParent().requestDisallowInterceptTouchEvent(true);
            float l=px(ed.e.startMs),r=px(ed.e.endMs);
            drag=Math.min(Math.abs(l-x),Math.abs(r-x))<dp(this,18)?Math.abs(x-l)<Math.abs(x-r)?1:2:0;
            grab=drag==0?0:x-(drag==1?l:r);
            if(drag!=0)ed.checkpoint();
        }
        if(ev.getActionMasked()==MotionEvent.ACTION_CANCEL){getParent().requestDisallowInterceptTouchEvent(false);return true;}
        long ms=Math.round((double)clamp((x-left-grab)/breadth,0,1)*ed.duration);
        if(drag==1)ms=ed.e.startMs=Math.min(ms,ed.e.endMs-ed.minimum());
        if(drag==2){ed.e.endMs=Math.max(ms,ed.e.startMs+ed.minimum()); ms=Math.max(0,ed.e.endMs-36);}
        ed.seek(ms);ed.updateTime();
        if(ev.getActionMasked()==MotionEvent.ACTION_UP)getParent().requestDisallowInterceptTouchEvent(false);
        invalidate();return true;
    }
}
