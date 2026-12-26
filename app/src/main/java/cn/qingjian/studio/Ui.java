package cn.qingjian.studio;

import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import android.text.TextUtils;
import static android.view.ViewGroup.LayoutParams.*;

final class Ui {
    static final int INK=0xff142c30, SUB=0xff526668, GREY=0xff738384, PRIMARY=0xff007d70,
        MINT=0xffd9f4ea, BG=0xfff6f8f7, LIGHT=0xffedf2f0, WHITE=Color.WHITE, RED=0xffba493b;
    static final int MATCH=MATCH_PARENT, WRAP=WRAP_CONTENT;
    static int dp(Context c,float n){return Math.round(c.getResources().getDisplayMetrics().density*n);}
    static int dp(View v,float n){return dp(v.getContext(),n);}
    static int unit(View v,int d){return d<=0?d:dp(v,d);}
    static LinearLayout row(Context c){ LinearLayout p=new LinearLayout(c); p.setGravity(Gravity.CENTER_VERTICAL); return p; }
    static LinearLayout col(Context c){ LinearLayout p=row(c); p.setOrientation(LinearLayout.VERTICAL);p.setGravity(Gravity.START);return p; }
    static <T extends View> T add(LinearLayout parent,T view,int w,int h,float weight){
        parent.addView(view,new LinearLayout.LayoutParams(unit(view,w),unit(view,h),weight));
        return view;
    }
    static <T extends View> T add(LinearLayout parent,T view,int w,int h){return add(parent,view,w,h,0);}
    static void spacer(LinearLayout v,int size){ add(v,new Space(v.getContext()),size,size); }
    static void fill(LinearLayout v){ add(v,new Space(v.getContext()),0,0,1); }
    static void pad(View v,int l,int t,int r,int b){ v.setPadding(dp(v,l),dp(v,t),dp(v,r),dp(v,b)); }
    static GradientDrawable bg(View v,int color,float corner){
        GradientDrawable g=new GradientDrawable();g.setCornerRadius(dp(v,corner));g.setColor(color);return g;
    }
    static void click(View v,int color,float radius,View.OnClickListener listener) {
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(color==PRIMARY||color==INK?0x38ffffff:0x19006455),bg(v,color,radius),bg(v,WHITE,radius)));
        v.setOnClickListener(listener);v.setFocusable(true);
    }
    static TextView txt(Context c,String text,float size,int color,boolean bold) {
        TextView t=new TextView(c);
        t.setIncludeFontPadding(false);t.setTextSize(size);t.setTextColor(color);
        t.setText(text);t.setGravity(Gravity.CENTER_VERTICAL);
        if(bold)t.setTypeface(Typeface.create("sans-serif",Typeface.BOLD));
        return t;
    }
    static TextView line(Context c,String text,float size,int color,boolean bold) {
        TextView t=txt(c,text,size,color,bold); t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END);return t;
    }
    static ImageView icon(Context c,int res,int tint,int size,String desc) {
        ImageView i=new ImageView(c); setIcon(i,res,tint,size);i.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        if(desc!=null)i.setContentDescription(desc);return i;
    }
    static void setIcon(ImageView i,int res,int tint,int size) {
        Drawable d=i.getContext().getDrawable(res).mutate();
        if(tint!=0)d.setTint(tint);
        int s=dp(i,size);
        // Render vector resources at their intended physical size.
        Bitmap b=Bitmap.createBitmap(s,s,Bitmap.Config.ARGB_8888);
        b.setDensity(i.getResources().getDisplayMetrics().densityDpi);
        d.setBounds(0,0,s,s);d.draw(new Canvas(b));
        i.setImageBitmap(b);
    }
    static ImageView action(Context c,int res,String desc,View.OnClickListener listener){
        ImageView i=icon(c,res,INK,22,desc);click(i,Color.TRANSPARENT,25,listener);return i;
    }
    static TextView btn(Context c,String label,int color,int bg,View.OnClickListener listener) {
        TextView t=line(c,label,14,color,true);t.setGravity(Gravity.CENTER);
        click(t,bg,12,listener);pad(t,10,0,10,0);return t;
    }
    static String clock(long ms){
        ms=Math.max(0,ms); long s=ms/1000;
        return String.format(java.util.Locale.US,"%02d:%02d.%d",s/60,s%60,(ms/100)%10);
    }
    static String precise(long ms){
        ms=Math.max(0,ms);long s=ms/1000;
        return String.format(java.util.Locale.US,"%02d:%02d.%03d",s/60,s%60,ms%1000);
    }
    static float clamp(float v,float l,float r){return Math.max(l,Math.min(r,v));}
    static void toast(Context c,String s){Toast.makeText(c,s,Toast.LENGTH_SHORT).show();}
    static void enable(View v,boolean e){v.setEnabled(e);v.setAlpha(e?1f:.3f);}
    static void trans(View root){root.setAlpha(.45f);root.animate().alpha(1f).setDuration(150).start();}
}
