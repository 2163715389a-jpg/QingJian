package cn.qingjian.studio;

/**
 * Estimate the common ink stencil by folding high-pass observations into a
 * lattice cell. The background changes between repetitions, the ink does not.
 * The raster mask is used only for the automatic path.
 */
final class PeriodicInk {
    final int width,height;
    final byte[] opacity;
    final boolean light;
    private PeriodicInk(int w,int h,boolean white,byte[] alpha){
        width=w;height=h;light=white;opacity=alpha;
    }
    private static int luma(int c){
        return ((c>>16&255)+2*(c>>8&255)+(c&255)+2)>>2;
    }
    private static int saturation(int c){
        int r=c>>16&255,g=c>>8&255,b=c&255;
        return Math.max(r,Math.max(g,b))-Math.min(r,Math.min(g,b));
    }
    static PeriodicInk find(int[] pixels,int w,int h) {
        if(w<96||h<90||w*h>4200000)return null;
        int[] lum=new int[w*h];
        for(int p=0;p<lum.length;p++)lum[p]=luma(pixels[p]);
        InkGrid grid=InkGrid.find(lum,w,h);
        if(grid==null)return null;
        int n=grid.cols*grid.rows;
        if(n>920000)return null;
        int[] sum=new int[n],count=new int[n],votes=new int[n];
        int[] neutral=new int[n];
        int r=Math.max(2,Math.min(22,Math.round(Math.min(w,h)*.014f)));
        for(int y=r;y<h-r;y++)for(int x=r,p=y*w+x;x<w-r;x++,p++){
            if((pixels[p]>>>24)<249)continue;
            int d=r*w;
            int avg=(lum[p-r]+lum[p+r]+lum[p-d]+lum[p+d]+
                    lum[p-r-d]+lum[p+r-d]+lum[p-r+d]+lum[p+r+d]+4)>>3;
            int v=lum[p]-avg;
            int k=grid.phase(x,y);
            if(Math.abs(v)>4){
                int delta=saturation(pixels[p-r])+saturation(pixels[p+r])+saturation(pixels[p-d])+saturation(pixels[p+d])
                        -4*saturation(pixels[p]);
                neutral[k]+=Math.max(-80,Math.min(80,delta));
            }
            sum[k]+=Math.min(48,Math.max(-48,v));
            count[k]++;
            if(v>4)votes[k]++;
            else if(v< -4)votes[k]--;
        }
        int minCount=Math.max(4,Math.round((float)(w*h)/n*.51f));
        int positive=0,negative=0,valid=0,peakPlus=0,peakMinus=0;
        for(int k=0;k<n;k++){
            if(count[k]<minCount)continue;
            valid++;
            int strength=sum[k]/count[k];
            if(Math.abs(votes[k])<count[k]*.43f)continue;
            float evidence=Math.max(.4f,Math.min(2f,1+neutral[k]/(30f*count[k])));
            if(strength>5){positive+=Math.round(evidence*strength*strength);peakPlus=Math.max(peakPlus,strength);}
            if(strength< -5){negative+=Math.round(evidence*strength*strength);peakMinus=Math.max(peakMinus,-strength);}
        }
        boolean white=positive>negative;
        int peak=white?peakPlus:peakMinus;
        if(valid<140||peak<9||Math.max(positive,negative)<1.17f*Math.min(positive,negative))return null;
        int sign=white?1:-1;
        int hard=Math.max(6,Math.round(peak*.31f));
        int strong=0;
        for(int k=0;k<n;k++){
            if(count[k]<minCount){sum[k]=0;continue;}
            int v=sign*sum[k]/count[k];
            float agreement=(float)(sign*votes[k])/count[k];
            if(v>=hard&&agreement>=.46f){sum[k]=2;strong++;}
            else sum[k]=(v>=Math.max(2,hard/3)&&agreement>.16f)?1:0;
        }
        if(strong<Math.max(22,valid*.002f)||strong>valid*.24f)return null;
        // Reject stripes, ruled paper, isolated dots and scattered peaks.
        byte[] mask=new byte[w*h];
        for(int y=0,p=0;y<h;y++)for(int x=0;x<w;x++,p++)
            mask[p]=(byte)sum[grid.phase(x,y)];
        byte[] result=new byte[w*h];
        int total=0,core=0;
        int[] spread=new int[16];
        for(int y=0,p=0;y<h;y++)for(int x=0;x<w;x++,p++){
            if(mask[p]==0)continue;
            int local=0,lines=0;
            for(int j=Math.max(0,y-2);j<=Math.min(y+2,h-1);j++){
                int a=0;
                for(int i=Math.max(0,x-2);i<=Math.min(x+2,w-1);i++)
                    if(mask[j*w+i]==2)a++;
                local+=a;if(a>0)lines++;
            }
            if(local<(mask[p]==2?4:6)||lines<2)continue;
            if(mask[p]==2){core++;spread[4*(y*4/h)+x*4/w]++;}
            total++;
            for(int j=Math.max(0,y-1);j<=Math.min(y+1,h-1);j++)
                for(int i=Math.max(0,x-1);i<=Math.min(x+1,w-1);i++)result[j*w+i]=1;
        }
        int occupied=0;
        for(int k:spread)if(k>=Math.max(4,w*h/15000))occupied++;
        if(occupied<8||core<w*h*.002f||total>w*h*.25f)return null;
        PeriodicInk model=new PeriodicInk(w,h,white,result);
        if(!model.fit(grid,pixels,mask))return null;
        return model;
    }

    // Estimate the background from the nearest uncontaminated pixels in four
    // directions. Similar opposite colours are preferred across a sharp edge.
    private static int background(int[] src,byte[] map,int p,int x,int y,int w,int h,int limit) {
        float red=0,green=0,blue=0,sum=0;
        for(int d=0;d<4;d++){
            int dx=d==1?0:d==3?-1:1,dy=d==0?0:1;
            int stride=dx+dy*w;
            int neg=dx==0?limit:dx>0?x:w-x-1, pos=dx==0?limit:dx>0?w-x-1:x;
            if(dy>0){neg=Math.min(neg,y);pos=Math.min(pos,h-1-y);}
            neg=Math.min(neg,limit);pos=Math.min(pos,limit);
            int i=1,j=1;
            while(i<=neg&&map[p-i*stride]!=0)i++;
            while(j<=pos&&map[p+j*stride]!=0)j++;
            if(i>neg||j>pos)continue;
            int a=src[p-i*stride],b=src[p+j*stride];
            int dr=(a>>16&255)-(b>>16&255),dg=(a>>8&255)-(b>>8&255),db=(a&255)-(b&255);
            float strength=(d<2?1f:.56f)/(i*j*(1+(dr*dr+dg*dg+db*db)/420f));
            float u=strength*j/(i+j);
            red+=u*dr+strength*(b>>16&255);
            green+=u*dg+strength*(b>>8&255);
            blue+=u*db+strength*(b&255);
            sum+=strength;
        }
        if(sum==0)return 0;
        int confidence=Math.max(1,Math.min(255,(int)(sum*450)));
        return (confidence<<24)|(Math.round(red/sum)<<16)|(Math.round(green/sum)<<8)|Math.round(blue/sum);
    }
    private boolean fit(InkGrid grid,int[] src,byte[] mask){
        int n=grid.cols*grid.rows;
        float[] top=new float[n],bottom=new float[n];
        int white=light?255:0;
        int radius=Math.min(62,Math.max(9,Math.min(width,height)/20));
        for(int y=0,p=0;y<height;y++)for(int x=0;x<width;x++,p++){
            if(opacity[p]==0)continue;
            int bg=background(src,opacity,p,x,y,width,height,radius);
            if(bg==0)continue;
            int k=grid.phase(x,y);
            float weight=Math.min(1f,.018f*(bg>>>24))+.05f;
            for(int shift=0;shift<=16;shift+=8){
                int base=(bg>>shift)&255, v=((src[p]>>shift)&255)-base;
                int span=white-base;
                if(Math.abs(span)<36)continue;
                top[k]+=weight*Math.max(-.25f*span*span,Math.min(span*span,span*v));
                bottom[k]+=weight*span*span;
            }
        }
        int strong=0,all=0;
        for(int y=0,p=0;y<height;y++)for(int x=0;x<width;x++,p++){
            if(opacity[p]==0)continue;
            int k=grid.phase(x,y);
            int a=Math.round(255*top[k]/Math.max(1,bottom[k]));
            if(mask[p]==2){all++;if(a>13)strong++;}
            opacity[p]=(byte)(a>4?Math.min(255,a):mask[p]>0?2:1);
        }
        return strong>all*.45f;
    }
    /** Process an upright strip including a halo. Caller only commits its
     * interior, so reads always see the original, including on large images. */
    void restore(int[] data,int[] dest,int w,int h,int y0,int fullHeight){
        byte[] map;
        if(w==width&&height==fullHeight&&h==height)map=opacity;
        else{
            map=new byte[w*h];
            for(int y=0,k=0;y<h;y++){
                int row=Math.min(height-1,(int)((y+y0+.5)*height/fullHeight))*width;
                for(int x=0;x<w;x++)map[k++]=opacity[row+Math.min(width-1,(int)((x+.5)*width/w))];
            }
        }
        int ink=light?255:0;
        int radius=Math.max(12,Math.min(72,Math.min(w,fullHeight)/17));
        for(int y=0,p=0;y<h;y++)for(int x=0;x<w;x++,p++){
            int c=data[p],alpha=map[p]&255;
            dest[p]=c;
            if(alpha==0||(c>>>24)<249)continue;
            int predicted=background(data,map,p,x,y,w,h,radius);
            if(predicted==0)continue;
            float a=alpha/255f;
            float confidence=(predicted>>>24)/255f;
            float mix=Math.max(Math.min(1,(a-.45f)*2),Math.min(1,confidence*1.3f));
            // Edge copies may have been clipped, or never printed. Avoid
            // projecting inverse ink onto the untouched outside margins.
            if(x<radius||y+y0<radius||x>=w-radius||y+y0>=fullHeight-radius){
                int diff=(light?1:-1)*(luma(c)-luma(predicted));
                if(diff<Math.max(2,a*Math.abs(ink-luma(predicted))*.29f))continue;
            }
            if(alpha<=4&&confidence<.14f)continue;
            float inv=1/Math.max(.20f,1-a);
            int out=c&0xff000000;
            for(int s=0;s<=16;s+=8){
                int v=c>>s&255,b=predicted>>s&255;
                float restored=(v-a*ink)*inv;
                float clean=restored+(b-restored)*mix;
                out|=Math.min(255,Math.max(0,Math.round(clean)))<<s;
            }
            dest[p]=out;
        }
    }
    boolean agrees(PeriodicInk fine){
        if(light!=fine.light)return false;
        int votes=0,total=0;
        for(int y=0;y<height;y++)for(int x=0;x<width;x++){
            if((opacity[y*width+x]&255)<16)continue;
            int u=(int)((x+.5)*fine.width/width),v=(int)((y+.5)*fine.height/height);
            if(fine.opacity[v*fine.width+u]!=0)votes++;
            total++;
        }
        return votes>total*.68f;
    }
    // Check whether the recovered stencil is also present at this timestamp.
    // This keeps a watermark from one shot out of unmarked scenes.
    private final java.util.TreeMap<Long,Boolean> frames=new java.util.TreeMap<>();
    private int matches;
    boolean observe(long ms,int[] src,int w,int h){
        if(w!=width||h!=height)return false;
        int radius=Math.max(2,Math.min(w,h)/95),d=radius*w;
        int sum=0,n=0;
        for(int y=radius;y<h-radius;y+=2){
            for(int x=radius,p=y*w+x;x<w-radius;x++,p++){
                if((opacity[p]&255)<16)continue;
                int outer=(luma(src[p-radius])+luma(src[p+radius])+luma(src[p-d])+luma(src[p+d])+2)/4;
                int value=(light?1:-1)*(luma(src[p])-outer);
                sum+=Math.max(-44,Math.min(44,value));n++;
            }
        }
        boolean visible=n>12&&sum>n*3;
        frames.put(ms,visible);
        if(visible)matches++;
        return visible;
    }
    boolean confirm(int good){
        return matches>=Math.min(2,good);
    }
    boolean visible(long ms){
        java.util.Map.Entry<Long,Boolean> a=frames.floorEntry(ms),b=frames.ceilingEntry(ms);
        if(a==null)return b!=null&&b.getKey()-ms<=50&&b.getValue();
        return b==null||ms-a.getKey()<b.getKey()-ms?a.getValue():b.getValue();
    }

}
