package cn.qingjian.studio;

/** Fill an opaque badge and the text beneath it from separate clean borders. */
final class BadgeRepair {
    private BadgeRepair() {}

    static void apply(int[] px,int w,int h,int[] badge,int[] line) {
        if(px==null||w<2||h<2||px.length<(long)w*h)return;
        // The badge's lower sampling strip must not pick up the first row
        // of white lettering on small images.
        int limit=h-1;
        if(line!=null&&line.length>=4&&badge!=null&&badge.length>=4&&line[1]>badge[3])
            limit=Math.min(limit,(line[1]+badge[3]-1)/2);
        if(!EdgeFill.apply(px,w,h,badge,limit) && !RimFill.apply(px,w,h,badge,limit))
            bridge(px,w,h,badge,false,limit);
        if(!WeaveFill.apply(px,w,h,line) && !TextFill.apply(px,w,h,line))
            bridge(px,w,h,line,true,h-1);
    }
    private static int clamp(int x,int hi) {return x<0?0:x>hi?hi:x;}
    private static int rgb(int c,int s){return (c>>>s)&255;}
    private static float cost(int a,int b) {
        int r=rgb(a,16)-rgb(b,16),g=rgb(a,8)-rgb(b,8),bl=rgb(a,0)-rgb(b,0);
        return Math.min(2200,(r*r+2*g*g+bl*bl)*.25f);
    }
    static int mix(int a,int b,float t) {
        int k=clamp(Math.round(t*256),256),m=256-k;
        int rb=(((a&0xff00ff)*m+(b&0xff00ff)*k+0x800080)>>>8)&0xff00ff;
        int g=(((a&0xff00)*m+(b&0xff00)*k+0x8000)>>>8)&0xff00;
        int alpha=(rgb(a,24)*m+rgb(b,24)*k+128)>>8;
        return (alpha<<24)|rb|g;
    }
    private static int sample(int[] p,int w,float x,int y){
        if(x<=0)return p[y*w];
        if(x>=w-1)return p[(y+1)*w-1];
        int i=(int)x,idx=y*w+i;
        return mix(p[idx],p[idx+1],x-i);
    }
    // Fit a smoothly varying horizontal displacement between two strips of
    // valid pixels. Keep the grid bounded even on multi-megapixel originals.
    private static float[] align(int[] p,int w,int left,int right,int top,int bot) {
        int length=right-left,span=Math.abs(bot-top);
        int step=Math.max(1,Math.max((length+749)/750,(span+79)/80));
        int columns=(length+step-1)/step,reach=Math.min(66,Math.round((top>bot?1.65f:.68f)*span/step));
        int n=reach*2+1;
        float[] a=new float[n],b=new float[n];
        byte[] back=new byte[n*columns];
        for(int i=0;i<columns;i++) {
            int x=left+i*step;
            for(int j=0;j<n;j++){
                int d=(j-reach)*step;
                float c=0;
                for(int u=-2;u<=2;u++){
                    int z=x+step*u;
                    int m=p[top*w+clamp(z,w-1)],v=p[bot*w+clamp(z+d,w-1)];
                    c+=cost(m,v);
                }
                c=c*.2f+(top>bot?24f:170f)*d*d/(span*span);
                float best=a[j];int move=0;
                for(int k=-1;k<=1;k+=2){
                    if(j+k>=0&&j+k<n&&a[j+k]+120<best) {
                        best=a[j+k]+120;
                        move=k;
                    }
                }
                b[j]=c+best;
                back[i*n+j]=(byte)move;
            }
            float[] tmp=a;a=b;b=tmp;
        }
        int pick=0;
        for(int j=1;j<n;j++)if(a[j]<a[pick])pick=j;
        float[] shifts=new float[columns+1];
        for(int i=columns-1;i>=0;i--){
            shifts[i]=(pick-reach)*step;
            pick+=back[i*n+pick];
        }
        shifts[columns]=shifts[columns-1];
        float[] result=new float[length];
        for(int i=0;i<length;i++){
            int index=i/step;
            result[i]=shifts[index]+(shifts[index+1]-shifts[index])*(i%step)/step;
        }
        for(int i=0;i<3;i++) {
            float prev=result[0];
            for(int x=1;x<length-1;x++){
                float current=result[x];
                result[x]=.25f*(prev+2*current+result[x+1]);
                prev=current;
            }
        }
        return result;
    }
    private static int luma(int c){return (rgb(c,16)+2*rgb(c,8)+rgb(c,0)+2)>>2;}

    // A thin dark feature can disappear between two pale donor strips. Keep
    // it only when it is visible repeatedly through the white print, has
    // consistent width/colour and spans much more than one glyph.
    private static void reconnect(int[] p,int w,int left,int top,int right,int bot,int height,int[] src) {
        final int width=right-left,rows=bot-top;
        float[] cy=new float[width],mass=new float[width];
        int[] color=new int[width];
        for(int x=0;x<width;x++) {
            float count=0,ys=0;
            int tone=255;
            for(int y=0;y<rows;y++) {
                int j=y*width+x,old=luma(src[j]),donor=luma(p[(top+y)*w+left+x]);
                if(old>=118||donor<142||donor-old<80)continue;
                float a=Math.min(1,(donor-old)/(.82f*donor));
                ys+=y*a;count+=a;
                if(old<tone){tone=old;color[x]=src[j];}
            }
            if(tone>=76 || count<Math.max(1,.05f*height)||count>.29f*height)continue;
            cy[x]=ys/count;mass[x]=count;
        }
        int gap=Math.max(2,Math.round(height*.30f));
        for(int start=0;start<width;start++){
            if(mass[start]==0) continue;
            int end=start,num=1;
            for(int j=start+1;j<width&&j-end<=gap;j++){
                if(mass[j]==0) continue;
                if(Math.abs(cy[j]-cy[end])>j-end+.08f*height)break;
                end=j;num++;
            }
            if(end-start>=height && num>.51f*(end-start+1)){
                for(int lo=start;lo<end;){
                    int hi=lo+1;
                    while(hi<end&&mass[hi]==0)hi++;
                    for(int j=lo+1;j<hi;j++){
                        float f=(j-lo)/(float)(hi-lo);
                        cy[j]=cy[lo]+(cy[hi]-cy[lo])*f;
                        mass[j]=mass[lo]+(mass[hi]-mass[lo])*f;
                        color[j]=mix(color[lo],color[hi],f);
                    }
                    lo=hi;
                }
                int radius=Math.max(2,Math.round(.16f*height));
                for(int x=start;x<=end;x++){
                    float m=0,pos=0,weights=0;
                    int c=0;
                    for(int j=Math.max(start,x-radius);j<=Math.min(end,x+radius);j++){
                        if(mass[j]==0)continue;
                        float wt=radius+1-Math.abs(x-j);
                        m+=mass[j]*wt;pos+=cy[j]*wt;weights+=wt;
                        c=mix(c,color[j],wt/weights);
                    }
                    if(weights==0)continue;
                    pos/=weights;
                    float half=.55f*m/weights;
                    float fade=Math.max(.8f,.055f*height);
                    float taper=Math.min(1,Math.min(x-start+1,end-x+1)/(fade*2.35f));
                    for(int y=0;y<rows;y++){
                        float a=Math.min(1,.5f+(half*(.6f+.4f*taper)-Math.abs(y-pos))/(fade*1.65f));
                        if(a<=0)continue;
                        int j=(top+y)*w+left+x;
                        p[j]=mix(p[j],c,a*taper);
                    }
                }
            }
            start=end;
        }
    }
    private static void bridge(int[] p,int w,int h,int[] rect,boolean text,int limit) {
        if(rect==null||rect.length<4)return;
        int height=rect[3]-rect[1],width=rect[2]-rect[0];
        if(height<1||width<1)return;
        int fade=Math.max(2,Math.round(.07f*height)),pad=Math.max(2,Math.round(.09f*height))+fade;
        int top=Math.max(0,rect[1]-pad-1),bot=Math.min(limit,rect[3]+pad);
        int left=Math.max(0,rect[0]-pad),right=Math.min(w,rect[2]+pad);
        if(right<=left||bot<=top)return;
        // With one edge clipped, extend only from the available clean strip.
        if(rect[1]<=0 || rect[3]>=h) {
            if(rect[1]<=0 && rect[3]>=h) return;
            int donor=rect[1]<=0?bot:top;
            for(int y=top;y<=bot;y++)System.arraycopy(p,donor*w+left,p,y*w+left,right-left);
            return;
        }
        int margin=bot-top,lo=Math.max(0,left-margin),hi=Math.min(w,right+margin);
        float[] shifts=align(p,w,lo,hi,top,bot);
        int[] region=null;
        if(text){
            region=new int[(right-left)*(bot-top)];
            for(int y=top;y<bot;y++)System.arraycopy(p,y*w+left,region,(y-top)*(right-left),right-left);
        }
        int extension=Math.max(2,Math.round(.23f*height));
        int first=Math.max(0,top-extension),last=Math.min(limit,bot+extension);
        float[] up=first<top?align(p,w,lo,hi,top,first):null;
        float[] down=last>bot?align(p,w,lo,hi,last,bot):null;
        float[] map=new float[shifts.length];
        for(int y=top+1;y<bot;y++){
            float t=(y-top)/(float)(bot-top);
            int idx=0;
            // Estimate tangents outside each strip and curve trajectories
            // through the hidden region. Enforce monotonicity before lookup.
            for(int i=0;i<shifts.length;i++){
                int k=clamp(Math.round(i+shifts[i]),shifts.length-1);
                float q=up!=null?-up[i]*margin/(top-first):shifts[i];
                float v=down!=null?-down[k]*margin/(last-bot):shifts[i];
                float z=t*(1-t)*((1-t)*(q-shifts[i])-t*(v-shifts[i]));
                map[i]=t*shifts[i]+(text?.68f:.37f)*z;
            }
            for(int j=0;j<6;j++){
                float prev=map[0];
                for(int i=1;i<map.length-1;i++) {
                    float a=map[i];map[i]=.25f*(prev+a+a+map[i+1]);prev=a;
                }
            }
            for(int i=1;i<map.length;i++)map[i]=Math.max(map[i-1]-.93f,map[i]);
            for(int x=left;x<right;x++) {
                while(idx+1<map.length-1&&lo+idx+1+map[idx+1]<x)idx++;
                float r=Math.min(1,Math.max(0,(x-lo-idx-map[idx])/(1+map[idx+1]-map[idx])));
                float u=shifts[idx]+(shifts[idx+1]-shifts[idx])*r;
                float sx=idx+r+lo;
                int a=sample(p,w,sx,top),b=sample(p,w,sx+u,bot);
                int c=mix(a,b,t);
                // Pull nearby texture into the transition on the sides.
                int side=x-left<right-x ? left-1 : right;
                if(side>=0 && side<w){
                    int gap=Math.abs(x-side);
                    int sideMid=p[y*w+side];
                    int sideA=p[top*w+side], sideB=p[bot*w+side];
                    float guard=(cost(sideA,a)+cost(sideB,b))*.001f;
                    float reliance=Math.max(0,1-gap/(.57f*height+1));
                    float amount=reliance*reliance/(1+guard);
                    c=mix(c,sideMid,amount);
                }
                int edge=Math.min(left>0?x+1-left:fade,right<w?right-x:fade);
                if(rect[1]-top>=fade)edge=Math.min(edge,y-top);
                if(bot-rect[3]+1>=fade)edge=Math.min(edge,bot-y);
                int z=y*w+x;
                p[z]=edge<fade?mix(p[z],c,edge/(float)fade):c;
            }
        }
        if(text)reconnect(p,w,left,top,right,bot,height,region);
    }
}
