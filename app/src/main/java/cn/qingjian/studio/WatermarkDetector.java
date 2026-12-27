package cn.qingjian.studio;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** A small, offline detector operating on upright ARGB pixels. */
final class WatermarkDetector {
    static final class Hit {
        final int left, top, right, bottom;
        final float score;
        Hit(int left, int top, int right, int bottom, float score) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
            this.score = score;
        }
    }

    static List<Hit> detect(int[] argb, int w, int h) {
        List<Hit> hits=new WatermarkDetector().frame(argb,w,h);
        if(hits.size()<4)return hits;
        // A photographed settings panel can have a grey cast and skew. Do
        // not erase ordinary text arranged in several rows AND columns.
        // This guard is photo-only. Leave corner signatures eligible.
        ArrayList<Hit> labels=new ArrayList<>();
        for(Hit p:hits){
            int height=p.bottom-p.top;
            if(p.top<h*.10f||p.bottom>h*.90f||p.left<w*.055f||p.right>w*.945f||
                    height>h*.07f||p.right-p.left<height*1.6f)continue;
            int pale=0,count=0;
            for(int y=p.top;y<p.bottom;y+=2)for(int x=p.left;x<p.right;x+=2){
                int c=argb[y*w+x],g=c>>>8&255;
                if(g>175&&Math.abs((c>>>16&255)-g)+Math.abs((c&255)-g)<40)pale++;
                count++;
            }
            if(pale>.60f*count)labels.add(p);
        }
        if(labels.size()<4)return hits;
        for(Hit a:labels){
            boolean row=false,column=false;
            int height=a.bottom-a.top;
            for(Hit b:labels){
                if(a==b)continue;
                if(Math.abs(a.top-b.top)<height*.48f &&
                        Math.max(a.left,b.left)>=Math.min(a.right,b.right))row=true;
                if(Math.abs(a.top-b.top)>height*1.6f &&
                        Math.min(Math.abs(a.left-b.left),Math.abs(a.right-b.right))<height)column=true;
            }
            if(row&&column){
                List<Hit> filtered=new ArrayList<>(hits);
                filtered.removeAll(labels);
                return filtered;
            }
        }
        return hits;
    }

    /**
     * Use one detector per video worker. A new resolution replaces the scratch
     * buffers. Completed calls retain neither source pixels nor returned hits.
     */
    List<Hit> frame(int[] argb, int w, int h) {
        if (argb == null || w < 40 || h < 40 || (long)w*h > argb.length)
            return Collections.emptyList();
        try {
            return find(argb,w,h);
        } finally {
            pixels = null;
            found.clear();
            parts.clear();
        }
    }

    private final NeutralEdges neutral=new NeutralEdges();
    private int[] pixels, integral, queue;
    private byte[] layer, contrast, high, sharp, tint;
    private int w, h, minH, maxH;
    private final ArrayList<Hit> found = new ArrayList<>();
    private final ArrayList<Part> parts = new ArrayList<>();

    private static final class Part {
        int l,t,r,b,n,kind;
        int red, green, blue;
        int width(){return r-l;}
        int height(){return b-t;}
        int difference(Part p) {
            return Math.max(Math.abs(red-p.red),Math.max(Math.abs(green-p.green),Math.abs(blue-p.blue)));
        }
    }

    private List<Hit> find(int[] argb,int width,int height) {
        boolean reuse = width==w && height==h && tint!=null;
        pixels=argb;w=width;h=height;
        int total=w*h, shortSide=Math.min(w,h),longSide=Math.max(w,h);
        minH=Math.max(5,shortSide/100);
        maxH=Math.min(shortSide/4,Math.max(26,longSide/8));
        if (reuse) {
            // Queue, contrast and the integral image are overwritten before
            // being read. The integral image's top and left edges stay zero.
            Arrays.fill(layer,(byte)0);
            Arrays.fill(high,(byte)0);
            Arrays.fill(sharp,(byte)0);
            Arrays.fill(tint,(byte)0);
        } else {
            tint=null;
            integral=new int[(w+1)*(h+1)];
            queue=new int[total];
            layer=new byte[total];
            contrast=new byte[total];
            high=new byte[total];
            sharp=new byte[total];
            tint=new byte[total];
        }
        for(int y=0,k=0;y<h;y++){
            int sum=0,offset=(y+1)*(w+1)+1;
            for(int x=0;x<w;x++,k++){
                int c=argb[k],r=(c>>16)&255,g=(c>>8)&255,b=c&255;
                int v=(r+2*g+b)>>2;
                sum+=v;
                contrast[k]=(byte)v;
                integral[offset+x]=sum+integral[offset+x-w-1];
                if((c>>>24)<96){contrast[k]=0;continue;}
                if(v>=207 && Math.min(r,Math.min(g,b))>153)layer[k]=1;
                else if(v<=52 && Math.max(r,Math.max(g,b))<96)layer[k]=2;
                else if(Math.max(r,Math.max(g,b))>212&&Math.min(r,Math.min(g,b))<87)layer[k]=(byte)(r>=g&&r>=b?3:g>=b?4:5);
            }
        }
        // The first layer covers opaque white, dark and chromatic ink.
        // A second layer uses box-mean residuals, independent of absolute tone.
        int radius=Math.max(3,Math.min(11,(shortSide+35)/70));
        for(int y=0,k=0;y<h;y++){
            int t=Math.max(0,y-radius),b=Math.min(h,y+radius+1);
            int upper=t*(w+1),lower=b*(w+1);
            for(int x=0;x<w;x++,k++){
                if((argb[k]>>>24)<96)continue;
                int l=Math.max(0,x-radius),r=Math.min(w,x+radius+1);
                int avg=(integral[lower+r]-integral[lower+l]-integral[upper+r]+integral[upper+l])/((r-l)*(b-t));
                int d=(contrast[k]&255)-avg;
                // Use opponent colour for badges whose brightness is close
                // to the original background. Keep it separate from luminance
                // so busy texture cannot join strokes in the first two passes.
                if(x>radius && y>radius && x+radius<w && y+radius<h){
                    int c=pixels[k],x1=pixels[k-radius],x2=pixels[k+radius],
                            y1=pixels[k-radius*w],y2=pixels[k+radius*w];
                    int chroma=(opponent(c)*4-opponent(x1)-opponent(x2)-opponent(y1)-opponent(y2))/4;
                    if(Math.abs(chroma)>45)tint[k]=(byte)(chroma>0?1:2);
                }
                contrast[k]=(byte)Math.abs(d);
                if(Math.abs(d)>=17)high[k]=(byte)(d>0?1:2);
                if(Math.abs(d)>=39)sharp[k]=high[k];
            }
        }
        process(layer);
        process(high);
        // Separate neighbouring antialiased strokes, where a lower
        // threshold joined them through video codec ringing or shadows.
        if(parts.size()<1500)process(sharp);
        if(parts.size()<600){
            int radius2=radius*2,active=0;
            // A second, broader, low-threshold window recovers soft white
            // marks on flat backgrounds and near-equal-luma coloured marks.
            for(int y=0,k=0;y<h;y++){
                int t=Math.max(0,y-radius2),b=Math.min(h,y+radius2+1);
                int upper=t*(w+1),lower=b*(w+1);
                for(int x=0;x<w;x++,k++){
                    int c=argb[k];
                    if((c>>>24)<96)continue;
                    int l=Math.max(0,x-radius2),r=Math.min(w,x+radius2+1);
                    int avg=(integral[lower+r]-integral[lower+l]-integral[upper+r]+integral[upper+l])/((r-l)*(b-t));
                    int d=((((c>>16)&255)+2*((c>>8)&255)+(c&255))>>2)-avg;
                    if(tint[k]!=0)contrast[k]=(byte)Math.max(24,contrast[k]&255);
                    if(Math.abs(d)>=11||tint[k]!=0){
                        contrast[k]=(byte)Math.max(13,Math.max(contrast[k]&255,Math.abs(d)));
                        if(tint[k]==0)tint[k]=(byte)(d>0?3:4);
                        active++;
                    }
                }
            }
            if(active<.20f*total)process(tint);
        }
        // Skip the expensive edge search for a confidently identified
        // overlay. Keep scratch buffers private to this instance.
        softLayers(radius*2);
        boolean complete=false;
        for(Hit p:found)if(p.score>=.79f){complete=true;break;}
        if(!complete)neutral.look(pixels,w,h,queue,found);
        if(found.isEmpty())return Collections.emptyList();
        // Most of a white article or an app screenshot consists of many
        // repeated flat rows. Avoid deleting its labels as watermarks.
        int paleRows=0,edgeRows=0;
        for(int y=0;y<h;y+=4){
            int count=0;
            for(int x=0;x<w;x+=4){
                int p=pixels[y*w+x];
                if((p&255)>225&&(p&0xff00)>0xe100&&(p&0xff0000)>0xe10000)count++;
            }
            if(count*4>w*.88f)paleRows++;
            if(count*4>w*.48f&&(y<h*.07f||y>h*.93f))edgeRows++;
        }
        if(paleRows*4>h*.34f && edgeRows*4>h*.097f &&
                (found.size()>21 || h>w*1.65f&&paleRows*4<h*.9f))return Collections.emptyList();
        Collections.sort(found,(a,b)->Float.compare(b.score,a.score));
        ArrayList<Hit> out=new ArrayList<>();
        for(Hit a:found){
            boolean same=false;
            for(int i=0;i<out.size();i++){
                Hit b=out.get(i);
                int dx=Math.min(a.right,b.right)-Math.max(a.left,b.left);
                int dy=Math.min(a.bottom,b.bottom)-Math.max(a.top,b.top);
                int small=Math.min(a.bottom-a.top,b.bottom-b.top);
                int tall=Math.max(a.bottom-a.top,b.bottom-b.top);
                if(dx>0&&dy>0)same=true;
                if(same && (a.bottom-a.top)>(b.bottom-b.top)*1.34f && (a.right-a.left)>(b.right-b.left)*1.38f &&
                        b.score>.89f)break;
                if(same && dx>.83f*Math.max(a.right-a.left,b.right-b.left) && small>.76f*tall)break;
                if(a.score>=.695f&&dy>.65f*small && dx>-1.45f*small && tall<2.2f*small){
                    int l=Math.min(a.left,b.left),r=Math.max(a.right,b.right);
                    int t=Math.min(a.top,b.top),bottom=Math.max(a.bottom,b.bottom);
                    if((r-l)<.675f*w && (r-l)*(bottom-t)<.114f*w*h){
                        out.set(i,new Hit(l,t,r,bottom,b.score));
                        same=true;
                    }
                }
                if(same)break;
            }
            if(!same && out.size()<12)out.add(a);
        }
        // Suppress full caption rows even if punctuation split a long
        // sentence into more than one set of connected components.
        for(int i=out.size()-1;i>=0;i--){
            Hit q=out.get(i);
            if(q.top>h*.68f&&Math.abs(q.left+q.right-w)<.26f*w&&q.right-q.left>.24f*w)
                out.remove(i);
        }
        // A stack of similarly positioned text rows is more likely to be
        // page content, captions or a navigation menu than watermarks.
        for(Hit anchor:out){
            if(anchor.score<.71f)break;
            int rows=1,dy=anchor.bottom-anchor.top,previous=anchor.top;
            for(Hit p:out){
                if(p==anchor||p.score<.69f||Math.abs(p.top-previous)<.80f*dy||
                        Math.abs(p.top-anchor.top)<.8f*dy)continue;
                if(Math.abs(p.bottom-p.top-dy)>.50f*dy)continue;
                if(Math.min(anchor.right,p.right)-Math.max(anchor.left,p.left)<dy)continue;
                previous=p.top;
                if(++rows>=4)return Collections.emptyList();
            }
        }
        if(out.size()>=3){
            int strong=0;
            for(Hit p:out)if(p.score>.67f)strong++;
            if(strong>=3){
                for(Hit item:out){
                    int row=0;
                    for(Hit other:out){
                        if(Math.abs(item.top-other.top)<(item.bottom-item.top)*.37f && other.score>.67f)row++;
                    }
                    if(row>=3)return Collections.emptyList();
                }
            }
        }
        // Keep both lines of short corner signatures such as an account
        // name and its ID together, including the space between them.
        for(int i=0;i<out.size();i++){
            Hit a=out.get(i);
            if(a.score<.75f)continue;
            for(int j=out.size()-1;j>i;j--){
                Hit b=out.get(j);
                if(b.score<.66f)continue;
                int x0=Math.min(a.left,b.left),x1=Math.max(a.right,b.right);
                int y0=Math.min(a.top,b.top),y1=Math.max(a.bottom,b.bottom);
                if(Math.min(x0,w-x1)>.19f*w||Math.min(y0,h-y1)>.19f*h)continue;
                if(x1-x0>.48f*w || y1-y0>.22f*h)continue;
                int small=Math.min(a.bottom-a.top,b.bottom-b.top);
                int over=Math.min(a.right,b.right)-Math.max(a.left,b.left);
                if(over<.54f*Math.min(a.right-a.left,b.right-b.left))continue;
                if(Math.max(a.top,b.top)-Math.min(a.bottom,b.bottom)>.65f*small)continue;
                if(Math.min(Math.abs(a.left-b.left), Math.abs(a.right-b.right))>small*.76f &&
                        Math.abs(a.left+a.right-b.left-b.right)>small)continue;
                out.set(i,new Hit(x0,y0,x1,y1,a.score));out.remove(j);break;
            }
        }
        return out;
    }

    // A neutral layer contracts the RGB range even on a coloured background
    // with identical luminance. Reuse the flood-fill queue as signed luma
    // scratch while the integral image is rebuilt for the RGB range.
    private void softLayers(int radius){
        Arrays.fill(sharp,(byte)0);
        Arrays.fill(tint,(byte)0);
        for(int y=0,k=0;y<h;y++){
            int t=Math.max(0,y-radius),b=Math.min(h,y+radius+1);
            int upper=t*(w+1),lower=b*(w+1);
            for(int x=0;x<w;x++,k++){
                int c=pixels[k],l=Math.max(0,x-radius),r=Math.min(w,x+radius+1);
                int avg=(integral[lower+r]-integral[lower+l]-integral[upper+r]+integral[upper+l])/((r-l)*(b-t));
                queue[k]=((c>>16&255)+2*(c>>8&255)+(c&255))/4-avg;
            }
        }
        for(int y=0,k=0;y<h;y++){
            int sum=0,offset=(y+1)*(w+1)+1;
            for(int x=0;x<w;x++,k++){
                int c=pixels[k],r=c>>16&255,g=c>>8&255,b=c&255;
                int range=Math.max(r,Math.max(g,b))-Math.min(r,Math.min(g,b));
                sum+=range;
                layer[k]=(byte)range;
                integral[offset+x]=sum+integral[offset+x-w-1];
            }
        }
        for(int y=0,k=0;y<h;y++){
            int t=Math.max(0,y-radius),b=Math.min(h,y+radius+1);
            int upper=t*(w+1),lower=b*(w+1);
            for(int x=0;x<w;x++,k++){
                if((pixels[k]>>>24)<96)continue;
                int l=Math.max(0,x-radius),r=Math.min(w,x+radius+1);
                int chroma=(integral[lower+r]-integral[lower+l]-integral[upper+r]+integral[upper+l])/((r-l)*(b-t));
                int delta=chroma-(layer[k]&255),lum=queue[k];
                int value=Math.max(Math.abs(lum),delta);
                contrast[k]=(byte)(value>=5?Math.min(80,2*value):0);
                if(delta>=Math.max(6,chroma/8))sharp[k]=1;
                if(delta>=Math.max(14,chroma/4))tint[k]=1;
                if(Math.abs(lum)>=6)high[k]=(byte)(lum>0?1:2);
            }
        }
        process(sharp);
        process(tint);
        process(high);
    }

    private static int opponent(int color){
        return ((color>>16)&255)-(color&255);
    }

    // Eight-neighbour flood fill. Each point is queued at most once.
    // Components are grouped by baseline, height, spacing and colour.
    private void process(byte[] signal) {
        parts.clear();
        int total=w*h;
        for(int index=0;index<total;index++){
            int kind=signal[index];
            if(kind==0)continue;
            int l=w,r=0,t=h,b=0,head=0,tail=1,red=0,green=0,blue=0;
            queue[0]=index;
            signal[index]=0;
            while(head<tail){
                int k=queue[head++],y=k/w,x=k-y*w;
                int c=pixels[k];
                red+=(c>>16)&255;green+=(c>>8)&255;blue+=c&255;
                if(l>x)l=x;if(t>y)t=y;if(r<=x)r=x+1;if(b<=y)b=y+1;
                int start=x==0?0:-1,end=x==w-1?0:1;
                for(int a=y==0?k:k-w;a<=(y==h-1?k:k+w);a+=w){
                    for(int j=a+start;j<=a+end;j++){
                        if(signal[j]==kind){signal[j]=0;queue[tail++]=j;}
                    }
                }
            }
            int ph=b-t,pw=r-l;
            if(ph<minH||ph>maxH||pw>ph*4||tail<Math.max(ph,7)||tail*10<pw*ph)continue;
            if(tail*100>=97*pw*ph&&pw>ph*.43f)continue;
            Part p=new Part();p.l=l;p.t=t;p.r=r;p.b=b;p.n=tail;p.kind=kind;
            p.red=red/tail;p.green=green/tail;p.blue=blue/tail;
            parts.add(p);
            if(signal==layer && ph>=Math.max(11,Math.min(w,h)/32) && pw>=.76f*ph && pw<3.91f*ph &&
                    tail>.44f*pw*ph && tail<.94f*pw*ph && Math.min(l,w-r)<.135f*w && Math.min(t,h-b)<.16f*h)
                badge(p);
        }
        if(parts.size()>1900 || parts.size()<2)return;
        Collections.sort(parts,(a,b)->a.l-b.l);
        for(int i=0;i<parts.size() && found.size()<200;i++){
            Part base=parts.get(i);
            int s=base.height(),right=base.r,t=base.t,b=base.b,ink=base.n,amount=1,big=base.width()*2>=s ? 1:0;
            float shifts=0,diff=0,uniform=0;
            if(base.width()>2.8f*s)continue;
            for(int j=i+1;j<parts.size();j++){
                Part p=parts.get(j);
                if(p.l-right>1.22f*s || p.r-base.l>w*.70f)break;
                if(p.kind!=base.kind||p.l<right-.22f*s||p.r<=right||p.height()<.50f*s
                        ||p.height()>1.39f*s||p.width()>s*2.9f)continue;
                int shift=Math.abs(p.b+p.t-base.b-base.t),variation=base.difference(p);
                if(shift>.72f*s || variation>64)continue;
                int top=Math.min(t,p.t),bottom=Math.max(b,p.b);
                if(bottom-top>1.52f*s)continue;
                t=top;b=bottom;amount++;right=p.r;ink+=p.n;
                if(p.width()*2>=s)big++;
                shifts+=shift*.5f/s;diff+=variation;
                uniform+=Math.abs(p.height()-s)/(float)s;
            }
            if(amount<2 || (amount==2&&(big<2||right-base.l<1.39f*s)))continue;
            float align=(shifts+uniform*.52f)/(amount-1);
            float variation=diff/(amount-1);
            if(align>.33f||variation>45)continue;
            assess(base,t,right,b,ink,amount,align,variation);
        }
    }

    // A flat-colour badge usually has a contrasting symbol fully enclosed
    // inside its boundary. Check each scanline, skipping open silhouettes.
    private void badge(Part p){
        int count=p.n,ph=p.height(),pw=p.width();
        int[] left=new int[ph],right=new int[ph];
        int level=(p.red+2*p.green+p.blue)/4,consistent=0;
        for(int n=0;n<count;n++){
            int index=queue[n],y=index/w-p.t,x=index%w,c=pixels[index];
            if(Math.abs(((c>>16)&255)-p.red)+Math.abs(((c>>8)&255)-p.green)+Math.abs((c&255)-p.blue)<55)
                consistent++;
            x=x-p.l+1;
            if(left[y]==0||left[y]>x)left[y]=x;
            if(right[y]<x)right[y]=x;
        }
        if(consistent<.93f*count||p.l==0||p.r==w||p.t==0||p.b==h)return;
        int inside=0,span=0,margin=Math.max(1,ph/14),rows=0;
        for(int y=0;y<ph;y++){
            span+=right[y]-left[y]+1;
            if(y<margin||y>=ph-margin)continue;
            int row=(p.t+y)*w+p.l-1,ink=0;
            for(int x=left[y]+margin;x<=right[y]-margin;x++){
                int c=pixels[row+x],luma=(((c>>16)&255)+2*((c>>8)&255)+(c&255))>>2;
                if(Math.abs(level-luma)>51 || (Math.abs(((c>>16)&255)-p.red)+
                        Math.abs(((c>>8)&255)-p.green)+Math.abs((c&255)-p.blue))>238)ink++;
            }
            inside+=ink;
            if(ink>0)rows++;
        }
        int area=pw*ph;
        if(span<area*.70f || inside<area*.062f || inside>area*.39f || rows<ph*.28f)return;
        int pad=Math.max(3,ph/8);
        found.add(new Hit(Math.max(0,p.l-pad),Math.max(0,p.t-pad),
            Math.min(w,p.r+pad),Math.min(h,p.b+pad),.87f));
    }

    private int strength(int l,int t,int r,int b){
        int sum=0;
        for(int y=t;y<b;y++)for(int i=y*w+l,end=y*w+r;i<end;i++){
            int m=contrast[i]&255;
            if(m>=12)sum+=Math.min(80,m);
        }
        return sum;
    }

    // Estimate whether the row stands out from the texture immediately
    // around it. Scores are ranking weights, not calibrated probabilities.
    private void assess(Part base,int t,int r,int b,int ink,int amount,float align,float variation){
        int l=base.l;
        int d=b-t,length=r-l,area=d*length;
        float fill=ink/(float)area,shape=length/(float)d;
        if(fill<.092f||fill>.7f||shape<1.27f||shape>23||area>.098f*w*h)return;
        float centerX=(l+r)*.5f/w,centerY=(t+b)*.5f/h;
        float edgeX=Math.min(l,w-r)/(float)w,edgeY=Math.min(t,h-b)/(float)h;
        boolean corner=edgeX<.175f&&edgeY<.195f;
        boolean flank=edgeX<.16f || edgeY<.17f;
        if(centerY>.735f&&Math.abs(centerX-.5f)<.115f&&length>.23f*w)return;
        if(!flank&&(amount<4 || align>.145f || variation>23))return;
        if(amount==2&&(!corner || align>.11f ||variation>24 || length>3.7f*d))return;
        int mx=Math.max(3,(int)(d*.54f)),my=Math.max(4,(int)(d*.58f));
        int left=Math.max(0,l-mx),right=Math.min(w,r+mx),top=Math.max(0,t-my),bottom=Math.min(h,b+my);
        int margin=Math.max(1,d/7);
        int u=Math.max(0,t-margin),v=Math.min(h,b+margin);
        int x=Math.max(0,l-margin),z=Math.min(w,r+margin);
        float inner=strength(l,t,r,b)/(float)area;
        int outside=(right-left)*(bottom-top)-(z-x)*(v-u);
        if(inner<4.7f||outside==0)return;
        float outer=(strength(left,top,right,u)+strength(left,v,right,bottom)
                   +strength(left,u,x,v)+strength(z,u,right,v))/(float)outside;
        float clutter=outer/inner;
        if(clutter>1.10f||amount==2 && clutter>.30f) return;
        float score=.57f + (corner?.17f:flank?.078f:-.014f)
                + Math.min(.16f,(amount-2)*.048f)
                + Math.min(.095f,(inner-4)*.0045f)
                + Math.max(-.24f,.14f-.39f*clutter)
                - align*.76f-variation*.004f;
        if(fill<.15f)score-=.064f;
        if(amount==2)score-=.104f;
        if(d<7)score-=.06f;
        if(l==0||r==w||t==0||b==h)score-=.24f;
        if(outer>6.5f && align>.125f && variation>12)score-=.040f;
        if(outer>7f && clutter>.45f && variation>14)score-=.025f;
        if(amount<5 && (shape>6.9f || (d<11 && shape>5.7f)))score-=.085f;
        if(amount<5 && align>.15f && outer>8 && variation>8)score-=.105f;
        if(d<8 && align>.105f)score-=.054f;
        if(score<.635f || (clutter>.68f && (align>.125f||variation>18)))return;
        // Restore initials, descenders and nearby icons omitted by strict
        // baseline grouping. Keep search anchored to the measured line.
        int leftLimit=l-Math.max(5*d,length),rightLimit=r+Math.max(5*d,length);
        int center=t+b;
        int topLine=t,bottomLine=b;
        for(int side=0;side<2;side++){
            for(int a=0;a<parts.size();a++){
                Part other=parts.get(side==0?parts.size()-1-a:a);
                if(other.kind!=base.kind||other.l<leftLimit||other.r>rightLimit)continue;
                if(other.height()<d*.42f || other.height()>d*1.50f || other.width()>d*3.4f)continue;
                if(Math.abs(other.t+other.b-center)>d*.75f ||other.difference(base)>(clutter<.35f?59:35))continue;
                float maxGap=(clutter<.36f?2.45f:1.61f)*d;
                if(other.r<l-maxGap || other.l>r+maxGap)continue;
                if(clutter>.30f&&Math.abs(other.b-b)>.44f*d&&Math.abs(other.t-t)>.25f*d)continue;
                if(Math.max(r,other.r)-Math.min(l,other.l)>w*.65f)continue;
                if((other.l-r>d*.9f || l-other.r>d*.9f) && other.difference(base)>16 &&
                        (other.height()<.66f*d || Math.abs(other.b+other.t-center)>.48f*d))continue;
                l=Math.min(l,other.l);r=Math.max(r,other.r);
                topLine=Math.min(topLine,other.t);bottomLine=Math.max(bottomLine,other.b);
            }
        }
        t=topLine;b=bottomLine;
        float cx=(l+r)*.5f/w;
        if(centerY>.72f && Math.abs(cx-.5f)<.14f && r-l>w*.2f)return;
        if(centerY>.72f && l>.185f*w && r<.815f*w && d>.054f*h && r-l>d*2.5f)return;
        if((r-l)*(b-t)>.105*w*h)return;
        if(d<8 && centerY>.19f && centerY<.81f && (length<.165f*w || shape>8.0f))return;
        int px=Math.max(3,(int)Math.ceil(d*.18)),py=Math.max(3,(int)Math.ceil(d*.21));
        found.add(new Hit(Math.max(0,l-px),Math.max(0,t-py),Math.min(w,r+px),Math.min(h,b+py),Math.min(.99f,score)));
    }

    /**
     * For textured regions where thresholding fragments the strokes, seek
     * clusters of similarly translucent edges. Each cell votes at 5 percent
     * opacity intervals for black, grey and white. Requiring both polarities
     * in both axes rejects isolated scene edges.
     */
    private static final class NeutralEdges {
        // RGB pair votes for an opacity, and the direction of the transition
        // along X or Y. The four directions occupy independent byte counters.
        static void count(int a,int b,int axis,int[] hist,int start) {
            int red=a>>16&255,green=a>>8&255,blue=a&255;
            int r=(b>>16&255)-red,g=(b>>8&255)-green,u=(b&255)-blue;
            int norm=r*r+g*g+u*u;
            if(norm<172||norm>100000)return;
            for(int j=0;j<3;j++){
                int ink=j==2?255:j*128;
                int x=ink-red,y=ink-green,z=ink-blue;
                int dot=x*r+y*g+z*u;
                int shift=axis;
                int length=x*x+y*y+z*z;
                if(dot<0){length+=norm-2*dot;dot=norm-dot;shift+=8;}
                if(dot<length*.04f||dot>length*.755f||length<760)continue;
                float alpha=dot/(float)length;
                if(norm-alpha*dot>7+.0045f*norm)continue;
                hist[start+j*18+Math.round(alpha*20)] += 1<<shift;
            }
        }
        int[] hist;
        byte[] labels;
        static int sum(int a){return (a&255)+(a>>8&255)+(a>>16&255)+(a>>>24);}
        void look(int[] px,int w,int h,int[] queue,List<Hit> out){
            int s=Math.max(6,Math.min(10,(Math.min(w,h)+30)/54)),cw=(w+s-1)/s,ch=(h+s-1)/s,n=cw*ch;
            if(hist==null||hist.length<54*n){hist=new int[54*n];labels=new byte[n];}
            else {Arrays.fill(hist,0);Arrays.fill(labels,(byte)0);}
            for(int y=1;y<h-1;y++){
                int row=y/s*cw;
                for(int x=1,k=y*w+1;x<w-1;x++,k++){
                    int index=(row+x/s)*54;
                    if((px[k]>>>24)!=255)continue;
                    count(px[k-1],px[k+1],0,hist,index);
                    count(px[k-w],px[k+w],16,hist,index);
                }
            }
            for(int i=0;i<n;i++){
                int best=0,which=0;
                for(int m=2;m<52;m++){
                    if(m%18<3||m%18>14)continue;
                    int k=i*54+m;
                    int support=hist[k-1]+hist[k]+hist[k+1],strength=sum(support)*2+sum(hist[k]);
                    if(strength>best){best=strength;which=m;}
                }
                if(best>=s*2)labels[i]=(byte)which;
            }
            // Merge adjacent cells. A genuine overlay produces a narrow
            // opacity peak even when the underlying colours are unrelated.
            int[] bins=new int[18];
            for(int i=0;i<n;i++){
                int id=labels[i];
                if(id==0)continue;
                int l=cw,r=0,t=ch,b=0,tail=1;
                queue[0]=i;labels[i]=0;
                Arrays.fill(bins,0);
                int f=0,v=0,g=0,j=0,total=0;
                for(int head=0;head<tail;head++){
                    int cur=queue[head],x=cur%cw,y=cur/cw;
                    int offset=cur*54+id,support=hist[offset-1]+hist[offset]+hist[offset+1];
                    for(int o=0;o<18;o++)bins[o]+=sum(hist[offset-id%18+o]);
                    f+=support&255;v+=support>>8&255;g+=support>>16&255;j+=support>>>24;
                    total+=sum(support);
                    l=Math.min(l,x);r=Math.max(r,x+1);t=Math.min(t,y);b=Math.max(b,y+1);
                    for(int a=Math.max(0,x-1);a<=Math.min(x+1,cw-1);a++)for(int u=Math.max(0,y-1);u<=Math.min(y+1,ch-1);u++){
                        int p=u*cw+a;
                        if(labels[p]!=0&&Math.abs(labels[p]-id)<=1){labels[p]=0;queue[tail++]=p;}
                    }
                }
                int width=(r-l)*s,height=(b-t)*s;
                if(tail<9||height<2*s||height>h*.22f||width>w*.6f||total<60
                        ||Math.min(Math.min(f,v),Math.min(g,j))<6)continue;
                int key=id%18;
                for(int o=Math.max(3,id%18-1);o<=Math.min(14,id%18+1);o++)if(bins[o]>bins[key])key=o;
                int center=bins[key],adjacent=bins[key-1]+bins[key+1],far=bins[key-2]+bins[key+2];
                if(center<105||width<height*.70f||center<adjacent*1.17f||center<far*1.8f)continue;
                if(l==0 || t==0 || r==cw || b==ch || f+v<.77f*(g+j))continue;
                if(key<=3 && center<adjacent*1.65f)continue;
                if(width<height*1.45f&&(center<145||g+j<.5f*(f+v)))continue;
                if(tail<(r-l)*(b-t)*.2f||Math.min(f,v)<Math.max(f,v)*.35f||Math.min(g,j)<Math.max(g,j)*.35f)continue;
                int pad=width<height*1.45f ? s : Math.max(s,(int)(height*.78f));
                int a=Math.max(1,l*s-pad),c=Math.min(w-1,r*s+pad),e=Math.max(0,t*s-s),d=Math.min(h,b*s+s);
                int x=a+c,y=e+d;
                boolean known=false;
                for(Hit other:out){
                    if(other.score>=.72f&&other.left<c&&other.right>a&&other.bottom>e&&other.top<d){known=true;break;}
                }
                if(known)continue;
                if(y>h*1.4f&&Math.abs(x-w)<w*.30f&&width>.2f*w)continue;
                out.add(new Hit(a,e,c,d,.78f));
            }
        }
    }
}
