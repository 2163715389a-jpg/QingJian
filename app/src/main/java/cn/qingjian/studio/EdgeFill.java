package cn.qingjian.studio;

import java.util.Arrays;

/** Continue a matching edge and its shadow through an opaque corner badge. */
final class EdgeFill {
    private EdgeFill() {}

    // A median profile rejects small distracting details next to the badge.
    private static int[] profile(int[] p,int w,int x,int n,int top,int end) {
        int[] result=new int[end-top],samples=new int[n];
        for(int y=top;y<end;y++){
            int q=0;
            for(int s=0;s<=24;s+=8){
                for(int j=0;j<n;j++)samples[j]=(p[y*w+x+j]>>>s)&255;
                Arrays.sort(samples);
                q|=samples[n/2]<<s;
            }
            result[y-top]=q;
        }
        return result;
    }
    private static int lum(int c){return ((c>>>16&255)+2*(c>>>8&255)+(c&255)+2)/4;}
    private static int delta(int[] data,int i,int span){
        return lum(data[i+span])-lum(data[i-span]);
    }
    private static float center(int[] data,int i,int span) {
        float weight=0,sum=0;
        int sign=delta(data,i,span)>0?1:-1;
        for(int j=Math.max(1,i-2*span);j<=Math.min(i+2*span,data.length-1);j++){
            int slope=sign*(lum(data[j])-lum(data[j-1]));
            if(slope>1){sum+=(j-.5f)*slope;weight+=slope;}
        }
        return weight>0?sum/weight:i;
    }
    // Avoid extending faint compression speckles into long horizontal bands.
    // Filter only the side samples on smooth surfaces away from the edge.
    private static int[] denoise(int[] src,int pivot,int span){
        int[] out=src.clone();
        int radius=Math.min(16,span*2);
        for(int i=0;i<src.length;i++){
            if(Math.abs(i-pivot)<=radius)continue;
            int r=0,g=0,b=0,n=0;
            for(int j=Math.max(0,i-radius);j<=Math.min(src.length-1,i+radius);j++){
                int c=src[j];
                if(Math.abs(lum(c)-lum(src[i]))>9)continue;
                int k=radius+1-Math.abs(i-j);
                r+=k*(c>>>16&255);g+=k*(c>>>8&255);b+=k*(c&255);n+=k;
            }
            out[i]=(src[i]&0xff000000)|((r+n/2)/n<<16)|((g+n/2)/n<<8)|(b+n/2)/n;
        }
        return out;
    }
    private static int sample(int[] data,float pos){
        if(pos<=0)return data[0];
        if(pos>=data.length-1)return data[data.length-1];
        int i=(int)pos;
        return BadgeRepair.mix(data[i],data[i+1],pos-i);
    }
    static boolean apply(int[] p,int w,int h,int[] box,int limit){
        if(box==null||box.length<4||box[0]<0||box[1]<0||box[2]>w||box[3]>h)return false;
        int size=box[3]-box[1],width=box[2]-box[0];
        if(size<9||width<8)return false;
        int pad=Math.max(3,Math.round(.18f*size)),fade=Math.max(2,pad/2);
        int x0=box[0]-pad,x1=box[2]+pad;
        int y0=Math.max(0,box[1]-pad),y1=Math.min(limit+1,box[3]+pad+1);
        int n=Math.min(41,Math.min(Math.min(x0,w-x1),Math.max(5,Math.round(.21f*size))))|1;
        if(n>Math.min(x0,w-x1))n-=2;
        if(n<3||box[1]-y0<2||y1-box[3]<2)return false;
        int span=Math.max(1,Math.round(.041f*size));
        int top=Math.max(0,y0-pad),end=Math.min(limit+1,y1+pad);
        int[] l=profile(p,w,x0-n,n,top,end),r=profile(p,w,x1,n,top,end);
        int left=0,right=0,best=0;
        int lo=Math.max(span,y0-top+1),hi=Math.min(l.length-span,y1-top-1);
        int reach=Math.max(3,Math.round(.20f*width));
        for(int i=lo;i<hi;i++){
            int a=delta(l,i,span);
            if(Math.abs(a)<18)continue;
            for(int j=Math.max(lo,i-reach);j<Math.min(hi,i+reach+1);j++){
                int b=delta(r,j,span);
                if(a*b<=0||Math.abs(b)<18)continue;
                int mismatch=Math.abs(lum(l[i-span])-lum(r[j-span]))+
                        Math.abs(lum(l[i+span])-lum(r[j+span]));
                int score=Math.min(Math.abs(a),Math.abs(b))-mismatch/3-12*Math.abs(i-j)/reach;
                if(score>best){best=score;left=i;right=j;}
            }
        }
        if(best<15)return false;
        float shift=center(r,right,span)-center(l,left,span);
        // Restrict this interpolation to two sides with compatible backgrounds.
        // Otherwise a strong accidental edge could smear an unrelated object.
        int disagree=0;
        for(int i=lo;i<hi;i++)if(Math.abs(lum(l[i])-lum(sample(r,i+shift)))>27)disagree++;
        if(disagree*5>hi-lo)return false;
        l=denoise(l,left,span);
        r=denoise(r,right,span);
        for(int x=x0;x<x1;x++){
            float t=(x-x0+(n+1)*.5f)/(x1-x0+n);
            int side=Math.min(x-x0+1,x1-x);
            for(int y=y0;y<y1;y++){
                int a=sample(l,y-top-t*shift),b=sample(r,y-top+(1-t)*shift);
                int c=BadgeRepair.mix(a,b,t);
                int edge=Math.min(side,Math.min(y-y0+1,y1-y));
                int k=y*w+x;
                p[k]=edge<fade?BadgeRepair.mix(p[k],c,edge/(float)fade):c;
            }
        }
        return true;
    }
}
