package cn.qingjian.studio;

/** Match overlapping clean patches around a bright account line. */
final class TextFill {
    private TextFill() {}
    private static int gray(int c) {
        return ((c>>16&255)+2*(c>>8&255)+(c&255)+2)>>2;
    }
    private static int clamp(int v,int hi){return v<0?0:v>hi?hi:v;}
    private static int mean(int[] p,int w,int h,int x,int y,int sign,int limit){
        int n=0,red=0,g=0,b=0;
        for(int k=0;k<=limit;k++)for(int i=-limit;i<=limit;i++) {
            int j=clamp(y+k*sign,h-1)*w+clamp(x+i,w-1);
            int c=p[j];
            red+=c>>16&255;g+=c>>8&255;b+=c&255;n++;
        }
        return ((red+n/2)/n<<16)|((g+n/2)/n<<8)|((b+n/2)/n);
    }
    private static int diff(int a,int b) {
        int r=(a>>16&255)-(b>>16&255),g=(a>>8&255)-(b>>8&255),bl=(a&255)-(b&255);
        return Math.min(13000,(r*r+2*g*g+bl*bl)/4);
    }
    private static int mix(int a,int b,int k) {
        int m=256-k;
        int rb=(((a&0xff00ff)*m+(b&0xff00ff)*k+0x800080)>>>8)&0xff00ff;
        int g=(((a&0xff00)*m+(b&0xff00)*k+0x8000)>>>8)&0xff00;
        return (a&0xff000000)|rb|g;
    }
    static boolean apply(int[] p,int w,int h,int[] line) {
        if(line==null||line.length<4||p==null||w<8||h<8||(long)w*h>p.length)return false;
        int size=line[3]-line[1],width=line[2]-line[0];
        int pad=Math.max(2,Math.round(size*.13f)),r=Math.max(3,Math.round(size*.20f));
        int x0=line[0]-pad,y0=line[1]-pad,x1=line[2]+pad,y1=line[3]+pad;
        if(size<9||width<2*r||x0<2||x1>w-2||y0<r*3||y1>h-r*3)return false;
        int dx=x1-x0,dy=y1-y0;
        if((long)dx*dy>1000000)return false;
        int pale=0,tally=0,contrast=0;
        for(int x=x0;x<x1;x++){
            int a=gray(p[(y0-1)*w+x]),b=gray(p[y1*w+x]);
            if(a>=177||b>=177)pale++;
            if(Math.abs(a-b)>18)contrast++;
        }
        // On high-key scenes, simple brightness is not enough to separate
        // the letters from the background. Use the geometric fill instead.
        if(pale*5>dx||contrast*12<dx)return false;
        int[] mask=new int[dx*dy];
        int rad=Math.max(2,Math.round(size*.08f));
        for(int y=y0;y<y1;y++)for(int x=x0;x<x1;x++){
            if(gray(p[y*w+x])>=190)tally++;
            else mask[(y-y0)*dx+x-x0]=1<<20;
        }
        if(tally*15<width*size||tally*2>width*size)return false;
        // Linear-time chamfer distance. Exclude cores from matching, and
        // replace a narrow additional rim to catch compression artifacts.
        for(int pass=0;pass<2;pass++)for(int k=0;k<mask.length;k++){
            int j=pass==0?k:mask.length-k-1;
            if(mask[j]==0)continue;
            int x=k%dx,step=pass==0?1:-1,d=mask[j];
            if(x>0)d=Math.min(d,mask[j-step]+5);
            if(k>=dx){
                d=Math.min(d,mask[j-step*dx]+5);
                if(x>0)d=Math.min(d,mask[j-step*(dx+1)]+7);
                if(x<dx-1)d=Math.min(d,mask[j-step*(dx-1)]+7);
            }
            mask[j]=d;
        }
        for(int x=x0;x<x1;x++){
            int a=p[(y0-1)*w+x],b=p[y1*w+x],va=0,vb=0;
            for(int i=-rad;i<=rad;i++){
                int q=clamp(x+i,w-1);
                va+=diff(a,p[(y0-1)*w+q]);
                vb+=diff(b,p[y1*w+q]);
            }
            for(int y=y0;y<y1;y++){
                int k=(y-y0)*dx+x-x0;
                boolean halo=(y-y0<dy*.57f&&va<(2*rad+1)*44)||(y1-y<dy*.57f&&vb<(2*rad+1)*44);
                int step=5*(halo?rad+1:rad);
                mask[k]=mask[k]<=step-3?2:mask[k]<=step+2?1:0;
            }
        }
        float[] rs=new float[mask.length],gs=new float[mask.length],bs=new float[mask.length],weights=new float[mask.length];
        int stride=Math.max(2,Math.round(size*.16f)),hop=Math.max(1,Math.round(size*.11f));
        int radius=(int)(r*1.65f),range=(int)(size*1.7f);
        int samples=2*radius/hop+1;
        int[] offset=new int[samples*samples],obs=new int[samples*samples];
        for(int y=y0;y<y1+stride;y+=stride)for(int x=x0;x<x1+stride;x+=stride) {
            int count=0,holes=0;
            for(int j=-radius;j<=radius;j+=hop)for(int i=-radius;i<=radius;i+=hop){
                int rr=x+i,yy=y+j;
                if(rr<0||yy<0||rr>=w||yy>=h)continue;
                if(rr>=x0&&yy>=y0&&rr<x1&&yy<y1&&mask[(yy-y0)*dx+rr-x0]==2){holes++;continue;}
                offset[count]=j*w+i;obs[count]=p[yy*w+rr];count++;
            }
            if(holes==0||count<3)continue;
            int best=-1;
            float min=Float.MAX_VALUE;
            for(int yy=Math.max(radius,y-range);yy<=Math.min(y+range,h-radius-1);yy+=hop)
                for(int xx=Math.max(radius,x-range);xx<=Math.min(x+range,w-radius-1);xx+=hop){
                    if(xx>=x0-radius&&xx<x1+radius&&yy>=y0-radius&&yy<y1+radius)continue;
                    int src=yy*w+xx;
                    float err=(float)((xx-x)*(xx-x)+(yy-y)*(yy-y))*110f/(size*size)*count;
                    for(int i=0;i<count&&err<min;i++)err+=diff(obs[i],p[src+offset[i]]);
                    if(err<min){min=err;best=src;}
                }
            if(best<0)continue;
            float confidence=Math.min(1,count*.12f)/(200f+min/count);
            for(int j=-r;j<=r;j++)for(int i=-r;i<=r;i++) {
                int xx=x+i,yy=y+j;
                if(xx<x0||xx>=x1||yy<y0||yy>=y1)continue;
                int k=(yy-y0)*dx+xx-x0;
                if(mask[k]==0)continue;
                int c=p[best+j*w+i];
                float wt=(r+1-Math.abs(j))*(r+1-Math.abs(i))*confidence;
                wt*=wt;
                rs[k]+=(c>>16&255)*wt;gs[k]+=(c>>8&255)*wt;bs[k]+=(c&255)*wt;weights[k]+=wt;
            }
        }
        // If a glyph covered the entire matching patch, propagate the
        // nearest supported estimate instead of using a random donor.
        for(int pass=0;pass<2;pass++)for(int k=0;k<mask.length;k++){
            int j=pass==0?k:mask.length-k-1;
            if(mask[j]==0||weights[j]>0)continue;
            int near=pass==0?j-dx:j+dx;
            if(near<0||near>=mask.length||weights[near]<=0){
                if(k%dx==0)continue;
                near=pass==0?j-1:j+1;
            }
            if(near<0||near>=mask.length||weights[near]<=0)continue;
            rs[j]=rs[near];gs[j]=gs[near];bs[j]=bs[near];weights[j]=weights[near];
        }
        for(int k=0;k<mask.length;k++)if(mask[k]>0&&weights[k]==0)return false;
        // On a featureless wall, compression noise can outline glyphs
        // several pixels outside their bright strokes. Join the two sides
        // only where nearby samples agree at several distances.
        float[] flat=new float[dx];
        int[] hi=new int[dx],lo=new int[dx];
        int f=Math.max(2,Math.round(size*.16f));
        for(int x=x0;x<x1;x++){
            float err=0;int n=0;
            int a=p[(y0-1)*w+x],b=p[y1*w+x];
            for(int xx=Math.max(0,x-f);xx<=Math.min(w-1,x+f);xx++) {
                err+=diff(a,p[(y0-1)*w+xx])+diff(b,p[y1*w+xx])+diff(a,b);
                n++;
            }
            flat[x-x0]=Math.max(0,Math.min(1,1.3f-err/(n*450f)));
            hi[x-x0]=mean(p,w,h,x,y0-1,-1,f/2);lo[x-x0]=mean(p,w,h,x,y1,1,f/2);
        }
        // Feather flat and textured regions so branches may reach into space.
        for(int t=0;t<4;t++){
            float prev=flat[0];
            for(int j=1;j<dx-1;j++){
                float old=flat[j];
                flat[j]=.25f*(prev+old+old+flat[j+1]);prev=old;
            }
        }
        for(int y=y0,k=0;y<y1;y++)for(int x=x0;x<x1;x++,k++) {
            int orig=p[y*w+x];
            int c=mask[k]==0?orig:(Math.round(rs[k]/weights[k])<<16)|(Math.round(gs[k]/weights[k])<<8)|Math.round(bs[k]/weights[k]);
            int avg=mix(hi[x-x0],lo[x-x0],(y-y0+1)*256/(y1-y0+1));
            p[y*w+x]=mix((orig&0xff000000)|(c&0x00ffffff),avg,Math.round(256*flat[x-x0]));
        }
        return true;
    }
}
