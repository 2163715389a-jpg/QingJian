package cn.qingjian.studio;

/** Follow compatible edges across individual strokes on a high-contrast surface. */
final class WeaveFill {
    private WeaveFill(){}
    private static int gray(int c){ return ((c>>16&255)+2*(c>>8&255)+(c&255)+2)>>2; }
    private static int dist(int a, int b) {
        return (Math.abs((a>>16&255)-(b>>16&255))+2*Math.abs((a>>8&255)-(b>>8&255))+Math.abs((a&255)-(b&255)))>>2;
    }
    // On a reduced photo a thin highlight can disappear completely
    // under a single row of antialiased strokes. Continue only ridges
    // supported by clear samples above and throughout the text band.
    private static void follow(int[] orig,int[] filtered,int w,int h,int x0,int x1,int top,int bot) {
        int rows=bot-top;
        if(rows<8||rows>33||top<7||bot+3>=h)return;
        int wing=Math.max(2,Math.round(rows*.17f));
        for(int s=x0;s<x1;s++){
            if(s<wing+2||s+wing+2>=w)continue;
            int k=(top-1)*w+s,v=gray(orig[k]);
            if(v<94||v>213||v<gray(orig[k-1])||v<=gray(orig[k+1]))continue;
            if(Math.max(gray(orig[k-wing]),gray(orig[k+wing]))>v-42)continue;
            int prev=s,mass=0,look=Math.min(4,Math.max(2,rows/7));
            for(int j=2;j<=look+1;j++){
                int best=0;
                for(int q=Math.max(0,prev-2);q<=Math.min(w-1,prev+2);q++){
                    int value=gray(orig[(top-j)*w+q]);
                    if(value>best){best=value;mass=q;}
                }
                if(best<64||best>222){mass=s;break;}
                prev=mass;
            }
            float slope=(s-mass)/(float)look;
            if(Math.abs(slope)<.4f||Math.abs(slope)>1.6f)continue;
            float best=0,dx=0,bend=0;
            for(int i=2;i<=12;i++)for(int j=0;j<=8;j++) {
                float off=i*.075f*rows*Math.signum(slope),curve=j*.10f;
                float gain=0;int support=0,erased=0,steady=0;
                for(int n=1;n<=rows;n++){
                    float t=n/(float)rows;
                    int x=Math.round(s+off*t*(1+curve*(1-t)));
                    if(x<wing+1||x+wing+1>=w){support=0;break;}
                    int a=k+n*w+x-s;
                    int m=gray(orig[a]);
                    if(m>=107)support++;
                    if(m>120&&m<224)steady++;
                    if(m-gray(filtered[a])>65)erased++;
                    gain+=Math.min(m,198)-.15f*(gray(orig[a-wing])+gray(orig[a+wing]))-Math.max(0,m-220)*.88f;
                }
                if(support<rows*.91f||erased<rows*.44f||steady<rows*.42f)continue;
                int end=k+rows*w+Math.round(off);
                if(gray(orig[end+w])<88)continue;
                gain-=25*rows*Math.abs(off*(1+curve)/rows-slope);
                if(gain>best){best=gain;dx=off;bend=curve;}
            }
            if(best<rows*106)continue;
            int end=k+rows*w+Math.round(dx);
            float high=Math.min(196,gray(orig[end+w]));
            for(int n=0;n<=rows;n++){
                float t=n/(float)(rows+1),u=n/(float)rows;
                float center=s+dx*u*(1+bend*(1-u));
                float bright=(1-t)*v+t*high+30*4*t*(1-t);
                float sigma=Math.max(.82f,.057f*rows);
                for(int x=Math.round(center)-wing;x<=Math.round(center)+wing;x++){
                    int a=k+n*w+x-s;
                    float z=(x-center)/sigma;
                    int change=Math.round(24+(bright-24)*(float)Math.exp(-.5f*z*z))-gray(filtered[a]);
                    if(change<=0)continue;
                    int color=filtered[a]&0xff000000;
                    for(int c=0;c<24;c+=8)color|=Math.min(255,(filtered[a]>>c&255)+change)<<c;
                    filtered[a]=color;
                }
            }
            s+=wing;
        }
    }
    static boolean apply(int[] p,int w,int h,int[] line){
        if(line==null||line.length<4||w<1||h<1||p==null||p.length<(long)w*h)return false;
        int size=line[3]-line[1],width=line[2]-line[0];
        int pad=Math.max(2,Math.round(size*.11f));
        int x0=line[0]-pad,y0=line[1]-pad,x1=line[2]+pad,y1=line[3]+pad;
        if(size<8||size>512||width<3*size||x0<5||x1>w-5||y0<5||y1>h-5||(long)w*h>4000000)return false;
        int count=0,low=0,upper=0,texture=0;
        for(int x=x0;x<x1;x++){
            int a=gray(p[(y0-1)*w+x]),b=gray(p[(y1+1)*w+x]);
            if(Math.min(a,b)<75)low++;
            if(Math.max(a,b)>145)upper++;
            if(Math.abs(a-b)>75)texture++;
        }
        if(upper*3<width||low*3<width||texture*5<width)return false;
        byte[] mask=new byte[w*h];
        int[] hist=new int[y1-y0];
        for(int y=y0;y<y1;y++)for(int x=x0;x<x1;x++){
            int c=p[y*w+x];
            // Antialiasing on a reduced photo can remove all white cores
            // from a narrow stroke. Look for a peak with a dark neighbour
            // on each side, and avoid saturated coloured surface details.
            int v=gray(c),k=y*w+x;
            boolean bright=v>232;
            if(!bright&&size<30&&v>106){
                int gap=Math.max(2,Math.round(.106f*size));
                for(int u=1;u<=gap&&!bright;u++){
                    int dark=Math.min(Math.max(gray(p[k-u]),gray(p[k+u])),
                            Math.max(gray(p[k-u*w]),gray(p[k+u*w])));
                    if(v>dark+76)bright=true;
                }
                if(size<=21&&v>184&&Math.abs((c&255)-(c>>16&255))<16&&
                        Math.min(Math.min(gray(p[k-2]),gray(p[k+2])),Math.min(gray(p[k-2*w]),gray(p[k+2*w])))<105)
                    bright=true;
            }
            if(!bright&&size>=35&&v>185){
                int span=Math.min(5,Math.max(2,size/24));
                bright=Math.min(Math.min(gray(p[k-span]),gray(p[k+span])),
                        Math.min(gray(p[k-span*w]),gray(p[k+span*w])))<125;
            }
            if(bright){
                mask[y*w+x]=1;count++;
                hist[y-y0]++;
            }
        }
        if(count*24<width*size||count*2>width*size)return false;
        int first=y1,last=y0;
        for(int i=0;i<hist.length;i++)if(hist[i]>width/25){first=Math.min(first,y0+i);last=Math.max(last,y0+i);}
        int scale=last-first+1;
        if(scale<6||scale*2<size)return false;
        int rad=Math.max(1,Math.round(scale*.043f)),search=Math.min(144,Math.round(.86f*scale));
        for(int y=y0;y<y1;y++)for(int x=x0;x<x1;x++){
            int k=y*w+x;
            if(mask[k]!=1)continue;
            if(y<first-3||y>last+3){mask[k]=0;continue;}
            for(int i=Math.max(x0,x-rad);i<=Math.min(x1-1,x+rad);i++)
                for(int j=Math.max(y0,y-rad);j<=Math.min(y1-1,y+rad);j++)
                    if(mask[j*w+i]==0&&(i-x)*(i-x)+(j-y)*(j-y)<=rad*rad+1)mask[j*w+i]=2;
        }
        // Trace opposing rays across each missing stroke. Prefer a short
        // continuation with compatible tone and matching outer gradients.
        int[] orig=size<30&&(long)w*h<600000?p.clone():null;
        int[] out=p.clone();
        int n=32;
        int[][] off=new int[n][search+3];
        for(int i=0;i<n;i++){
            double a=i*Math.PI/n;
            for(int j=1;j<search+3;j++)off[i][j]=(int)Math.round(j*Math.cos(a))+(int)Math.round(j*Math.sin(a))*w;
        }
        for(int y=y0;y<y1;y++)for(int x=x0;x<x1;x++){
            int k=y*w+x;
            if(mask[k]==0)continue;
            float red=0,green=0,blue=0,total=0;
            int max=Math.min(search,Math.min(Math.min(y,h-1-y),Math.min(x,w-1-x))-2);
            for(int i=0;i<n;i++){
                int[] shift=off[i];
                int a=1,b=1;
                while(a<=max&&mask[k-shift[a]]!=0)a++;
                while(b<=max&&mask[k+shift[b]]!=0)b++;
                if(a>max||b>max)continue;
                int l=p[k-shift[a]],r=p[k+shift[b]];
                int u=p[k-shift[a+2]],v=p[k+shift[b+2]];
                int d=dist(l,r);
                float score=14+d+.24f*(dist(l,u)+dist(r,v))+(a+b)*74f/scale;
                float weight=100f/score;weight*=weight;weight*=weight;weight*=weight;
                float t=weight/(a+b);
                red+=((l>>16&255)*b+(r>>16&255)*a)*t;
                green+=((l>>8&255)*b+(r>>8&255)*a)*t;
                blue+=((l&255)*b+(r&255)*a)*t;
                total+=weight;
            }
            if(total==0)return false;
            out[k]=(p[k]&0xff000000)|(Math.round(red/total)<<16)|(Math.round(green/total)<<8)|Math.round(blue/total);
        }
        // Filter the seams by the local guide, including grain samples only
        // when the corresponding donors have a similar colour.
        int radius=Math.min(5,Math.max(2,scale/10));
        int reach=Math.min(24,Math.max(8,Math.round(.55f*scale)));
        for(int y=y0;y<y1;y++)for(int x=x0;x<x1;x++){
            int k=y*w+x;
            if(mask[k]==0)continue;
            int a=out[k],red=0,green=0,blue=0,total=0;
            for(int j=-radius;j<=radius;j++)for(int i=-radius;i<=radius;i++){
                int c=out[k+j*w+i],d=dist(a,c);
                int weight=(radius+1-Math.abs(i))*(radius+1-Math.abs(j))*Math.max(0,68-d);
                red+=(c>>16&255)*weight;
                green+=(c>>8&255)*weight;
                blue+=(c&255)*weight;
                total+=weight;
            }
            int color=a&0xff000000;
            color|=(red+total/2)/total<<16|(green+total/2)/total<<8|(blue+total/2)/total;
            int searchSeed=(y-y0)*234387+(x-x0)*123456791;
            for(int nTry=0;nTry<23;nTry++){
                searchSeed=searchSeed*1664525+1013904223;
                int xx=x+((searchSeed>>16)*reach>>15),yy=y+((short)searchSeed*reach>>15);
                if(xx<1||yy<1||xx>=w-1||yy>=h-1)continue;
                int j=yy*w+xx;
                if(mask[j]!=0||dist(color,out[j])>14)continue;
                int noise=gray(out[j])*4-gray(out[j-1])-gray(out[j+1])-gray(out[j-w])-gray(out[j+w]);
                if(Math.abs(noise)>60)continue;
                noise=Math.round(.19f*noise);
                int val=color&0xff000000;
                for(int u=0;u<24;u+=8)val|=Math.max(0,Math.min(255,(color>>u&255)+noise))<<u;
                color=val;break;
            }
            p[k]=color;
        }
        // Lossy encoders can leave a ring of pinholes around a
        // white stroke on a near-black surface. Only smooth small deviations
        // in a dark, locally flat neighbourhood. Preserve strong ridges.
        int ring=Math.max(2,Math.min(5,Math.round(.12f*scale)));
        for(int y=y0;y<y1;y++)System.arraycopy(p,y*w+x0,out,y*w+x0,x1-x0);
        for(int y=y0;y<y1;y++)for(int x=x0;x<x1;x++){
            int k=y*w+x,c=out[k];
            if(gray(c)>72)continue;
            boolean near=mask[k]!=0;
            for(int i=1;i<=ring&&!near;i++)
                near=(mask[k+i]|mask[k-i]|mask[k+i*w]|mask[k-i*w])!=0;
            if(!near)continue;
            int nr=0,ng=0,nb=0,weight=0;
            for(int j=-ring;j<=ring;j++)for(int i=-ring;i<=ring;i++){
                int m=out[k+i+j*w];
                if(dist(m,c)>32)continue;
                int a=(ring+1-Math.abs(i))*(ring+1-Math.abs(j));
                weight+=a;nr+=a*(m>>16&255);ng+=a*(m>>8&255);nb+=a*(m&255);
            }
            int total=(ring+1)*(ring+1);
            if(weight<.80f*total*total)continue;
            p[k]=(c&0xff000000)|((nr+weight/2)/weight<<16)|((ng+weight/2)/weight<<8)|(nb+weight/2)/weight;
        }
        if(orig!=null)follow(orig,p,w,h,x0,x1,first,last+1);
        return true;
    }
}
