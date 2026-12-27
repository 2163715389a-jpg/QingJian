package cn.qingjian.studio;

import android.app.*;
import android.widget.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.util.Size;
import android.view.*;
import java.io.*;
import static cn.qingjian.studio.Ui.*;

final class Home extends ScrollView {
    final MainActivity a;
    final LinearLayout page;
    Home(MainActivity c){
        super(c); a=c;
        setBackgroundColor(BG);setFillViewport(true);setVerticalScrollBarEnabled(false);
        page=col(a);pad(page,20,8,20,18);addView(page,new ScrollView.LayoutParams(MATCH,WRAP));
        LinearLayout top=add(page,row(a),MATCH,60);
        add(top,icon(a,R.drawable.brand,0,34,null),34,34);
        spacer(top,10);add(top,txt(a,"轻剪",24,INK,true),0,WRAP,1);
        add(top,action(a,R.drawable.i_help,"使用说明",v->help()),40,44);
        spacer(page,10);
        FrameLayout demo=new FrameLayout(a) {
            @Override protected void onMeasure(int w,int h){super.onMeasure(w,MeasureSpec.makeMeasureSpec(Math.min(dp(this,220),Math.round(MeasureSpec.getSize(w)*.49f)),MeasureSpec.EXACTLY));}
        };
        add(page,demo,MATCH,WRAP);click(demo,0xffcfe4e5,23,v->a.sample());demo.setClipToOutline(true);demo.setContentDescription("用海岸列车样图体验编辑");
        demo.setOutlineProvider(new ViewOutlineProvider(){public void getOutline(View v,Outline o){o.setRoundRect(0,0,v.getWidth(),v.getHeight(),dp(v,23));}});
        ImageView photo=new ImageView(a);photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        demo.addView(photo,new FrameLayout.LayoutParams(MATCH,MATCH));
        a.io.execute(()->{try(InputStream in=a.getAssets().open("coast.png")){
            BitmapFactory.Options o=new BitmapFactory.Options();o.inSampleSize=a.getResources().getDisplayMetrics().widthPixels>960?1:2;
            Bitmap b=BitmapFactory.decodeStream(in,null,o);a.ui(()->photo.setImageBitmap(b));
        }catch(Exception ignored){}});
        LinearLayout badge=row(a);pad(badge,11,0,9,0);badge.setBackground(bg(badge,0xa90b2227,18));
        add(badge,txt(a,"试用样图",12,WHITE,true),WRAP,WRAP);spacer(badge,4);
        add(badge,icon(a,R.drawable.i_open,WHITE,15,null),15,16);
        FrameLayout.LayoutParams badgePos=new FrameLayout.LayoutParams(WRAP,dp(a,31),Gravity.BOTTOM|Gravity.LEFT);
        badgePos.setMargins(dp(a,13),0,0,dp(a,13));demo.addView(badge,badgePos);
        spacer(page,12);
        LinearLayout clean=add(page,row(a),MATCH,82);
        pad(clean,16,0,14,0);
        click(clean,PRIMARY,20,v->a.pick("*/*",MainActivity.AUTO));
        clean.setOnLongClickListener(v->a.pickFiles("*/*",MainActivity.AUTO));
        clean.setContentDescription("一键去水印，选择图片或视频后自动修复并保存");
        add(clean,icon(a,R.drawable.i_magic,0xffc1ffe0,32,null),34,38);
        spacer(clean,12);
        LinearLayout title=add(clean,col(a),0,WRAP,1);
        add(title,line(a,"一键去水印",20,WHITE,true),MATCH,29);
        TextView tip=add(title,line(a,"选图片或视频，自动修复并保存",12,0xffd6fcf1,false),MATCH,22);
        tip.setAutoSizeTextTypeUniformWithConfiguration(9,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        spacer(clean,6);
        add(clean,icon(a,R.drawable.i_open,WHITE,22,null),24,28);
        spacer(page,11);
        LinearLayout entries=add(page,row(a),MATCH,60);
        entry(entries,true,"图片编辑",R.drawable.i_photo,MINT);
        spacer(entries,12);entry(entries,false,"视频剪辑",R.drawable.i_film,INK);
        spacer(page,20);
        LinearLayout quickTitle=add(page,row(a),MATCH,34);
        add(quickTitle,txt(a,"常用工具",18,INK,true),0,30,1);
        TextView demoBtn=add(quickTitle,line(a,"试试去水印",13,PRIMARY,true),WRAP,34);
        pad(demoBtn,13,0,13,0);click(demoBtn,MINT,17,v->a.repairSample());
        spacer(page,10);
        LinearLayout quick=add(page,row(a),MATCH,88);
        quick.setBackground(bg(quick,WHITE,20));pad(quick,4,0,4,0);
        tool(quick,"手动去印",R.drawable.i_clean,0xffbc502b,0xffffece1,Editor.CLEAN);
        tool(quick,"打码",R.drawable.i_mosaic,0xff047d70,0xffe0f7ef,Editor.MASK);
        tool(quick,"加水印",R.drawable.i_stamp,0xff3168b4,0xffe5f1ff,Editor.MARK);
        tool(quick,"裁剪",R.drawable.i_crop,0xffb97022,0xfffff1d7,Editor.CROP);
        tool(quick,"截视频",R.drawable.i_cut,0xff7756b5,0xfff1e9ff,Editor.TRIM);
        spacer(page,16);
        LinearLayout recent=add(page,row(a),MATCH,36);
        add(recent,txt(a,"最近导出",18,INK,true),0,WRAP,1);
        String history=a.prefs().getString("items","");
        if(!history.isEmpty()){
            TextView clear=add(recent,line(a,"清空记录",13,SUB,false),WRAP,36);
            click(clear,0,10,v->new AlertDialog.Builder(a).setTitle("清空最近导出记录？").setMessage("相册里的文件会保留。")
                .setNegativeButton("取消",null).setPositiveButton("清空",(d,k)->{a.prefs().edit().remove("items").apply();a.home();}).show());
            spacer(page,8); LinearLayout rr=null;
            int n=0;
            for(String record:history.split("\n")){
                String[] f=record.split("\\|"); if(f.length<2)continue;
                if(n%3==0){if(n>0)spacer(page,9);rr=add(page,row(a),MATCH,106);}
                if(n%3!=0)spacer(rr,9);
                Uri u=Uri.parse(f[0]);boolean vid=f[1].equals("v");n++;
                FrameLayout item=add(rr,new FrameLayout(a),0,MATCH,1);
                ImageView b=new ImageView(a);b.setScaleType(ImageView.ScaleType.CENTER_CROP);
                b.setBackground(bg(b,0xffe6ebe9,13));b.setClipToOutline(true);
                item.addView(b,new FrameLayout.LayoutParams(MATCH,MATCH));
                ImageView tag=icon(a,vid?R.drawable.i_play:R.drawable.i_photo,WHITE,14,null);
                tag.setBackground(bg(tag,0x8e08181f,15));
                FrameLayout.LayoutParams tagPos=new FrameLayout.LayoutParams(dp(a,24),dp(a,24),Gravity.BOTTOM|Gravity.RIGHT);
                tagPos.setMargins(0,0,dp(a,6),dp(a,6));item.addView(tag,tagPos);
                click(item,0,13,v->a.actions(u,vid));
                item.setContentDescription((vid?"视频":"图片")+"作品 "+n);
                a.io.execute(()->{try{
                    Bitmap bmp=a.getContentResolver().loadThumbnail(u,new Size(380,380),null);
                    a.ui(()->b.setImageBitmap(bmp));
                }catch(Exception ex){a.ui(()->{b.setScaleType(ImageView.ScaleType.CENTER);b.setImageResource(R.drawable.i_folder);});}});
            }
            while(n%3!=0){spacer(rr,9);add(rr,new Space(a),0,1,1);n++;}
        }else{
            spacer(page,8);
            LinearLayout empty=add(page,col(a),MATCH,112);
            empty.setBackground(bg(empty,0xffedf2f0,18));empty.setGravity(Gravity.CENTER);
            add(empty,icon(a,R.drawable.i_folder,0xff8ca59f,32,null),38,40);spacer(empty,5);
            add(empty,txt(a,"编辑后导出的作品会显示在这里",13,SUB,false),WRAP,WRAP);
        }
        fill(page);spacer(page,23);
        LinearLayout privacy=add(page,row(a),MATCH,21);privacy.setGravity(Gravity.CENTER);
        add(privacy,icon(a,R.drawable.i_shield,0xff718681,14,null),16,16);spacer(privacy,4);
        add(privacy,txt(a,"本机处理，原文件保留",12,0xff687f79,false),WRAP,WRAP);
    }
    void entry(LinearLayout r,boolean image,String name,int icon,int color){
        LinearLayout v=add(r,row(a),0,MATCH,1);
        click(v,color,18,x->a.pick(image?"image/*":"video/*",image?Editor.MASK:Editor.TRIM));
        v.setOnLongClickListener(x->a.pickFiles(image?"image/*":"video/*",image?Editor.MASK:Editor.TRIM));
        v.setGravity(Gravity.CENTER);
        add(v,icon(a,icon,image?PRIMARY:0xffaeebf6,25,null),26,32);
        spacer(v,9); TextView t=add(v,line(a,name,17,image?PRIMARY:WHITE,true),WRAP,WRAP);
        t.setAutoSizeTextTypeUniformWithConfiguration(12,17,1,android.util.TypedValue.COMPLEX_UNIT_SP);
    }
    void tool(LinearLayout r,String label,int res,int tint,int pastel,int mode){
        LinearLayout box=add(r,col(a),0,MATCH,1);box.setGravity(Gravity.CENTER);
        click(box,0,15,v->a.pick(mode==Editor.TRIM?"video/*":"*/*",mode));
        box.setOnLongClickListener(v->a.pickFiles(mode==Editor.TRIM?"video/*":"*/*",mode));
        ImageView i=add(box,icon(a,res,tint,24,null),44,44);i.setBackground(bg(i,pastel,14));
        spacer(box,6);TextView name=add(box,line(a,label,13,INK,false),MATCH,21);
        name.setGravity(Gravity.CENTER);
        name.setAutoSizeTextTypeUniformWithConfiguration(10,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
    }
    void help(){
        new AlertDialog.Builder(a).setTitle("轻剪  ·  使用说明")
        .setMessage("一键去水印\n点首页「一键去水印」，选择一张图片或一段视频，软件会在手机上自动识别并另存到相册，不需要画框、设置关键帧或点导出。「试试去水印」会用内置样图演示。相册打不开或选完后自动返回时，长按「一键去水印」或其他编辑入口可从系统文件中选择。\n\n识别范围\n请选带水印的原图。照片底部的白色角标和账号行会分别修复，遇到连续边线时尝试接好线条，在电线、织物和树叶等背景上尝试按笔画修复，减少对原图的改动。支持半透明文字、规则平铺和交错排列的斜字、固定和移动的标记。视频会跟踪水印位置，优先保留原分辨率和帧率。过淡、排列不规则、频繁跳动或融入背景的水印可能漏检，正常文字也可能被误认为水印。未找到可信目标时不会写入副本。请保留原件并检查处理结果。\n\n手动去印\n选图片或视频后，双指放大，拖框圈住水印和阴影。平整背景用「自然填充」，有纹理时用「仿制取样」，把橙色虚线框移到干净区域，避开隐私信息。按住对比查看修复前的画面。边角标志也可直接裁掉。\n\n移动水印\n先框选，再点「移动去印」记录起点。拖动进度条或点时间数字精确定位，再调整选框。菱形标出关键帧，选框在两个位置之间匀速移动。跳变位置请分时段添加多个框。\n\n请仅处理有权修改的素材。填充只估算遮挡内容，无法还原全部细节。\n\n打码\n在画面上拖出矩形，可添加多处。点选后能拖动位置或拉动四角。视频可为每个框设置时段。「移动打码」先记录起点，再拖动进度条并调整框的位置，两个位置之间会自动补间。可点顶部的眼睛预览。遮挡敏感信息建议选「黑块」，导出后逐段检查。\n\n水印\n可输入文字或选择图片。单个水印可在画面上拖动，点「平铺」可铺满画面。\n\n剪辑\n拖动裁剪框边角改变范围。视频时间轴两端控制保留区间，中间用于定位。可关闭原声，点「保存当前帧」可单独导出一张带编辑效果的 PNG。\n\n导出\n在前台完成导出。图片保存到 Pictures/轻剪，视频保存到 Movies/轻剪。退出编辑不会保存草稿。\n\n轻剪 1.3.3 修复版  ·  本地离线版")
        .setPositiveButton("知道了",null).show();
    }
}
