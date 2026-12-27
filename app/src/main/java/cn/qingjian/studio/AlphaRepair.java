package cn.qingjian.studio;

/**
 * A neutral ink layer acts as a contraction of each RGB triple toward
 * (ink,ink,ink). Short pixel pairs crossing a stamp's edge therefore vote
 * for a common opacity even when the colours underneath vary considerably.
 */
final class AlphaRepair {
    private AlphaRepair() {}

    static boolean apply(int[] source,int[] result,int w,int h) {
        int stride=w+2,n=w*h;
        int[] votes=new int[3*105];
        for(int y=1;y<=h;++y)for(int x=1,k=y*stride+1;x<=w;++x,++k){
            int c=source[k];
            if(x>1)vote(c,source[k-2],votes);
            if(x<w)vote(c,source[k+2],votes);
            if(y>1)vote(c,source[k-2*stride],votes);
            if(y<h)vote(c,source[k+2*stride],votes);
        }
        int peak=0,maximum=0;
        for(int k=9;k<votes.length-2;++k){
            if(k%105<9||k%105>100)continue;
            int value=votes[k-2]+votes[k-1]*2+votes[k]*3+votes[k+1]*2+votes[k+2];
            // Background texture contributes many weak transitions. Weight
            // against those, while keeping an opaque peak as a veto.
            value*=k%105>79?30:k%105+3;
            if(value>maximum){maximum=value;peak=k;}
        }
        int opacity=peak%105,ink=Math.min(255,(peak/105)*128);
        if(maximum<n*1.8f||opacity>79)return false;
        // Undo c=(1-alpha)*background + alpha*ink. A partial stroke
        // is allowed to move only a fraction of this full correction.
        float scale=opacity/(float)(100-opacity);
        int[] steps={1,stride,stride-1,stride+1};
        int radius=Math.min(18,Math.max(4,h/5));
        // Opposing samples across each stroke approximate the hidden
        // background without using a single colour for the whole rectangle.
        byte[] map=new byte[source.length];
        for(int y=1;y<=h;++y)for(int x=1,k=y*stride+1;x<=w;++x,++k){
            int c=source[k],r=c>>16&255,g=c>>8&255,b=c&255;
            float dr=(r-ink)*scale,dg=(g-ink)*scale,db=(b-ink)*scale;
            float strength=dr*dr+dg*dg+db*db;
            if(strength<100||r+dr>269||r+dr< -14||g+dg>269||g+dg< -14||b+db>269||b+db< -14)continue;
            float best=0,level=0;
            for(int d:steps){
                int limit=Math.min(radius,Math.min(d==1?radius:Math.min(y,h+1-y),d==stride?radius:Math.min(x,w+1-x)));
                for(int i=1;i<=limit;++i){
                    int a=source[k-d*i],z=source[k+d*i];
                    float u=((a>>16&255)+(z>>16&255))*.5f-r;
                    float v=((a>>8&255)+(z>>8&255))*.5f-g;
                    float t=((a&255)+(z&255))*.5f-b;
                    float q=(u*dr+v*dg+t*db)/strength;
                    if(q<.12f||q>1.80f)continue;
                    float f=Math.min(q,1f);
                    float ar=u-dr*f,ag=v-dg*f,ab=t-db*f;
                    float err=ar*ar+ag*ag+ab*ab+.20f*distance(a,z);
                    float conf=f/(1+err/(28+.045f*strength)+.018f*i);
                    if(conf>best){best=conf;level=f;}
                }
            }
            if(best>.19f)map[k]=(byte)Math.round(level*100);
        }
        int covered=0;
        byte[] mask=new byte[map.length];
        for(int y=1;y<=h;++y)for(int x=1,k=y*stride+1;x<=w;++x,++k){
            int near=0;
            for(int d:steps){if(map[k+d]>40)near++;if(map[k-d]>40)near++;}
            int v=map[k];
            if(near>=6&&v<70)v=90;
            if(near>=2&&v>0){mask[k]=(byte)v;covered++;}
        }
        if(covered<.025f*n||covered>.66f*n)return false;
        // At an antialiased edge only a fraction of the ink covers the
        // pixel. Compare opposite already-decoded neighbours, favouring
        // directions which agree. Never diffuse into unrelated background.
        for(int iteration=0;iteration<2;iteration++){
            System.arraycopy(mask,0,map,0,map.length);
            for(int y=1;y<=h;y++)for(int x=1,k=y*stride+1;x<=w;x++,k++){
                int support=0;
                for(int step:steps) {
                    if(map[k-step]!=0)support++;
                    if(map[k+step]!=0)support++;
                }
                if(support<2)continue;
                int c=source[k],r=c>>16&255,g=c>>8&255,b=c&255;
                float dr=(r-ink)*scale,dg=(g-ink)*scale,db=(b-ink)*scale;
                float strength=dr*dr+dg*dg+db*db;
                if(strength<75)continue;
                float best=0,change=0;
                for(int step:steps){
                    int i=k-step,j=k+step;
                    int a=decoded(source[i],ink,scale,map[i]);
                    int z=decoded(source[j],ink,scale,map[j]);
                    float u=((a>>16&255)+(z>>16&255))*.5f-r;
                    float v=((a>>8&255)+(z>>8&255))*.5f-g;
                    float t=((a&255)+(z&255))*.5f-b;
                    float f=Math.min(1f,Math.max(0,(u*dr+v*dg+t*db)/strength));
                    float ar=u-dr*f,ag=v-dg*f,ab=t-db*f;
                    float err=ar*ar+ag*ag+ab*ab+.26f*distance(a,z);
                    float conf=1f/(1+err/(28+.07f*strength));
                    if(conf>best){best=conf;change=f;}
                }
                if(best>.39f&&change>.025f)mask[k]=(byte)Math.round(change*100);
            }
        }
        for(int y=1,j=0;y<=h;++y)for(int x=1,k=y*stride+1;x<=w;++x,++k,++j){
            result[j]=decoded(source[k],ink,scale,mask[k]);
        }
        return true;
    }
    private static int decoded(int c,int ink,float scale,int level){
        if(level==0)return c;
        float factor=level*.01f*scale;
        return 0xff000000|restore(c>>16&255,ink,factor)<<16
                |restore(c>>8&255,ink,factor)<<8|restore(c&255,ink,factor);
    }
    private static int restore(int c,int ink,float factor){
        return Math.max(0,Math.min(255,Math.round(c+(c-ink)*factor)));
    }
    private static int distance(int a,int b){
        int r=(a>>16&255)-(b>>16&255),g=(a>>8&255)-(b>>8&255),u=(a&255)-(b&255);
        return r*r+g*g+u*u;
    }
    // Project the colour jump onto the segment joining the nearby
    // background to each ink colour. Reject mismatches in chromaticity.
    private static void vote(int c,int b,int[] votes){
        int r=b>>16&255,g=b>>8&255,u=b&255;
        int dr=(c>>16&255)-r,dg=(c>>8&255)-g,db=(c&255)-u;
        int length=dr*dr+dg*dg+db*db;
        if(length<125)return;
        for(int k=0;k<3;k++){
            int ink=k==2?255:128*k;
            int cr=ink-r,cg=ink-g,cb=ink-u;
            int dot=cr*dr+cg*dg+cb*db,space=cr*cr+cg*cg+cb*cb;
            if(space<192||dot<=0||dot>space*1.03f)continue;
            float a=dot/(float)space;
            float err=length-a*dot;
            if(err>12+.032f*length)continue;
            votes[k*105+Math.round(a*100)] += err<5+.003f*length?4:1;
        }
    }
}
