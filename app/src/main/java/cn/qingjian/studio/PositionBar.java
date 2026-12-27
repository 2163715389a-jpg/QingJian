package cn.qingjian.studio;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.widget.SeekBar;
import static cn.qingjian.studio.Ui.*;

/** One timeline in original time, shared by the trim, repair and masking tools. */
final class PositionBar extends SeekBar {
    private final Editor editor;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path point=new Path();
    PositionBar(Editor ed){super(ed.a);editor=ed;paint.setStrokeCap(Paint.Cap.ROUND);}
    private float at(long ms){
        return getPaddingLeft()+(getWidth()-getPaddingLeft()-getPaddingRight())
                *(float)Math.min(editor.duration,Math.max(0,ms))/editor.duration;
    }
    @Override protected synchronized void onDraw(Canvas canvas){
        super.onDraw(canvas);
        if(!editor.isRegionTool()||editor.previewing)return;
        Edit.Mask m=editor.active();
        if(m==null)return;
        float y=getHeight()-dp(this,6);
        if(m.startMs>0||m.endMs<editor.duration){
            paint.setColor(0xff77b9a9);paint.setStrokeWidth(dp(this,3));
            canvas.drawLine(at(m.startMs),y,at(m.endMs),y,paint);
        }
        float d=dp(this,3.5f);
        for(long ms:m.keys.keySet()){
            float x=at(ms);
            paint.setColor(ms==editor.position?0xffcb622c:PRIMARY);
            point.rewind();point.moveTo(x-d,y);point.lineTo(x,y-d);
            point.lineTo(x+d,y);point.lineTo(x,y+d);point.close();
            canvas.drawPath(point,paint);
        }
    }
}
