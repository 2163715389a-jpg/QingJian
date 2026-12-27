package cn.qingjian.studio;

import java.util.ArrayList;


/**
 * Find translations shared by many copies of the same overlay. Search on a
 * bounded high-pass image, refine the two periods on the original pixel grid.
 * No dependence on a particular alphabet, font, tilt, or column alignment.
 */
final class InkGrid {
    final float ax,ay,bx,by;
    final int cols,rows;
    private final double ux,uy,vx,vy;
    private InkGrid(Peak a,Peak b){
        ax=a.x;ay=a.y;bx=b.x;by=b.y;
        double det=ax*by-ay*bx;
        cols=(int)Math.round(Math.hypot(ax,ay)*1.5);
        rows=(int)Math.round(Math.abs(det)*2.25/cols);
        ux=by/det;uy=-bx/det;vx=-ay/det;vy=ax/det;
    }
    int phase(int x,int y){
        double u=ux*x+uy*y,v=vx*x+vy*y;
        int i=(int)((u-Math.floor(u))*cols+.50001);
        int j=(int)((v-Math.floor(v))*rows+.50001);
        return (j==rows?0:j*cols)+(i==cols?0:i);
    }
    private static final class Peak {
        float x,y,score;
        Peak(float x,float y,float score){this.x=x;this.y=y;this.score=score;}
    }

    private static final class FFT {
        final int n;
        final int[] reverse;
        final float[] cos, sin;
        FFT(int len){
            n=len;reverse=new int[n];cos=new float[n/2];sin=new float[n/2];
            int shift=Integer.numberOfLeadingZeros(n)+1;
            for(int i=0;i<n;i++) reverse[i]=Integer.reverse(i)>>>shift;
            for(int i=0;i<n/2;i++){
                cos[i]=(float)Math.cos(2*Math.PI*i/n);
                sin[i]=(float)Math.sin(2*Math.PI*i/n);
            }
        }
        void transform(float[] re,float[] im,int origin,int stride,boolean inverse) {
            for(int i=0;i<n;i++){
                if(reverse[i]<=i)continue;
                int a=origin+i*stride,b=origin+reverse[i]*stride;
                float r=re[a],s=im[a]; re[a]=re[b];im[a]=im[b];re[b]=r;im[b]=s;
            }
            for(int half=1;half<n;half*=2){
                int step=n/(2*half);
                for(int k=0;k<half;k++){
                    float c=cos[k*step],s=inverse?sin[k*step]:-sin[k*step];
                    for(int i=k;i<n;i+=2*half){
                        int a=origin+i*stride,b=a+half*stride;
                        float r=re[b]*c-im[b]*s, u=im[b]*c+re[b]*s;
                        re[b]=re[a]-r;im[b]=im[a]-u;re[a]+=r;im[a]+=u;
                    }
                }
            }
        }
    }
    private static int size(int n){return Integer.highestOneBit(n+n/3-1)*2;}
    private static int idx(int x,int y,int w,int h){return (y&(h-1))*w+(x&(w-1));}
    private static int clip(int v){return v<0?Math.max(-22,v+2):Math.min(22,v-2);}
    private static byte[] residual(int[] lum,int w,int h,int r){
        byte[] out=new byte[w*h];
        for(int y=r;y<h-r;y++)for(int x=r,p=y*w+x;x<w-r;x++,p++){
            int diff=lum[p]-((lum[p-r]+lum[p+r]+lum[p-w*r]+lum[p+w*r]+2)>>2);
            out[p]=(byte)(Math.abs(diff)<=2?0:clip(diff));
        }
        return out;
    }
    private static float corr(byte[] f,int w,int h,int x,int y) {
        int dx=Math.max(0,-x),dy=Math.max(0,-y);
        int maxX=Math.min(w,w-x),maxY=Math.min(h,h-y);
        int stride=Math.max(1,(maxY-dy)*(maxX-dx)/46000);
        int offset=y*w+x;long dot=0;
        for(int yy=dy;yy<maxY;yy++){
            int last=yy*w+maxX;
            for(int k=yy*w+dx+(yy*13)%stride;k<last;k+=stride)dot+=f[k]*f[k+offset];
        }
        return dot*(float)stride;
    }
    private static float sub(float a,float b,float c){
        if(a>=b||c>=b)return 0;
        float f=(c-a)/(2*(2*b-a-c));
        return Math.abs(f)<.23f?0:f;
    }
    private static void precise(Peak p,byte[] f,int w,int h,int radius){
        int x=Math.round(p.x), y=Math.round(p.y),u=x,v=y;
        float best=0;
        for(int i=y-radius;i<=y+radius;i++)for(int j=x-radius;j<=x+radius;j++){
            if((x==0&&j!=0)||(y==0&&i!=0))continue;
            float c=corr(f,w,h,j,i);if(c>best){u=j;v=i;best=c;}
        }
        p.x=u+sub(corr(f,w,h,u-1,v),best,corr(f,w,h,u+1,v));
        p.y=v+sub(corr(f,w,h,u,v-1),best,corr(f,w,h,u,v+1));
    }
    static InkGrid find(int[] lum,int width,int height){
        if(width<96||height<90)return null;
        float scale=Math.min(1f,384f/Math.max(width,height));
        int w=Math.round(width*scale),h=Math.round(height*scale);
        if(Math.min(w,h)<56)return null;
        int[] small=lum;
        if(w!=width||h!=height){
            small=new int[w*h];
            for(int y=0;y<h;y++)for(int x=0;x<w;x++){
                int v=0,n=0;
                for(int j=y*height/h;j<(y+1)*height/h;j++)for(int i=x*width/w;i<(x+1)*width/w;i++){
                    v+=lum[j*width+i];n++;
                }
                small[y*w+x]=(v+n/2)/n;
            }
        }
        byte[] data=residual(small,w,h,2);
        int energy=0,nonzero=0;
        for(byte b:data){energy+=b*b;if(b!=0)nonzero++;}
        if(nonzero<w*h/400||energy<w*h/4)return null;
        int W=size(w),H=size(h);
        float[] re=new float[W*H],im=new float[W*H];
        for(int y=0;y<h;y++)for(int x=0;x<w;x++)re[y*W+x]=data[y*w+x];
        FFT row=new FFT(W),col=new FFT(H);
        for(int y=0;y<H;y++)row.transform(re,im,y*W,1,false);
        for(int x=0;x<W;x++)col.transform(re,im,x,W,false);
        for(int k=0;k<re.length;k++){re[k]=re[k]*re[k]+im[k]*im[k];im[k]=0;}
        for(int x=0;x<W;x++)col.transform(re,im,x,W,true);
        for(int y=0;y<H;y++)row.transform(re,im,y*W,1,true);
        ArrayList<Peak> peaks=new ArrayList<>();
        int min=Math.max(14,Math.min(w,h)/12);
        float threshold=Math.max(.018f,4.6f/(float)Math.sqrt(w*h));
        for(int y=0;y<=h*.52f;y++)for(int x=-w/2;x<=w/2;x++){
            if((y==0&&x<=0)||x*x+y*y<min*min)continue;
            float s=re[idx(x,y,W,H)]/re[0];
            if(s<threshold)continue;
            boolean peak=true;
            float surround=0;
            for(int j=-3;j<=3&&peak;j++)for(int i=-3;i<=3;i++){
                float adjacent=re[idx(x+i,y+j,W,H)]/re[0];
                if(adjacent>s){peak=false;break;}
                if(Math.abs(i)==3||Math.abs(j)==3)surround+=adjacent;
            }
            if(!peak||surround>12*s)continue;
            peaks.add(new Peak(x,y,s-surround/32));
        }
        peaks.sort((a,b)->Float.compare(b.score,a.score));
        int limit=Math.min(16,peaks.size());
        Peak a=null,b=null;
        double best=0;
        for(int i=0;i<limit;i++)for(int j=i+1;j<limit;j++){
            Peak p=peaks.get(i),q=peaks.get(j);
            float det=Math.abs(p.x*q.y-q.x*p.y);
            if(det<Math.max(380,w*h*.0035f)||det>w*h*.185f||
                    det<.43*Math.hypot(p.x,p.y)*Math.hypot(q.x,q.y))continue;
            float related=0;
            for(int sign=-1;sign<=1;sign+=2){
                int dx=Math.round(p.x+sign*q.x),dy=Math.round(p.y+sign*q.y);
                if(Math.abs(dx)>.74*w||Math.abs(dy)>.74*h)continue;
                for(int k=-1;k<=1;k++)for(int l=-1;l<=1;l++)
                    related=Math.max(related,re[idx(dx+k,dy+l,W,H)]/re[0]);
            }
            if(related<.61f*threshold)continue;
            // Three translations are necessary but insufficient. A genuine
            // lattice predicts further independent, sharp correlation peaks.
            float support=0;
            int matches=0;
            for(int m=0;m<=3;m++)for(int n=-3;n<=3;n++){
                if((m==0&&n<=0)||Math.abs(m)+Math.abs(n)<2)continue;
                int x=Math.round(p.x*m+q.x*n),y=Math.round(p.y*m+q.y*n);
                if(Math.abs(x)>.52*w||Math.abs(y)>.52*h)continue;
                float hit=0;
                for(int l=-1;l<=1;l++)for(int k=-1;k<=1;k++)
                    hit=Math.max(hit,re[idx(x+k,y+l,W,H)]/re[0]);
                if(hit<Math.max(threshold*.85f,.23f*q.score))continue;
                matches++;
                support+=Math.min(q.score,hit);
            }
            if(matches<2&&q.score<.09f)continue;
            double merit=(p.score+q.score+Math.min(related,p.score)*.6+support*.45)*Math.pow(det,-.05);
            if(merit>best){a=p;b=q;best=merit;}
        }
        if(a==null)return null;
        byte[] field=residual(lum,width,height,Math.max(2,Math.round(1.5f/scale)));
        for(Peak p:new Peak[]{a,b}){
            p.x*=width/(float)w;p.y*=height/(float)h;
            precise(p,field,width,height,Math.max(2,(int)Math.ceil(1.5/scale)));
        }
        for(Peak p:new Peak[]{a,b}) { if(Math.abs(p.x)<1.25f)p.x=0; if(Math.abs(p.y)<1.25f)p.y=0; }
        float area=Math.abs(a.x*b.y-b.x*a.y);
        if(area<350||area>width*height*.19f)return null;
        return new InkGrid(a,b);
    }
}
