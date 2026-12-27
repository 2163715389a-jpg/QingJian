package cn.qingjian.studio;

/**
 * A small light badge above an account line in a lower corner. The outer
 * silhouette, lettering inside it and the line below are independent checks.
 * Work in image coordinates. No fixed pixel locations or stored logos.
 */
final class CornerStamp {
    final int[] badge,line;
    final int width,height;

    private CornerStamp(int[] box,int[] text,int w,int h){
        badge=box;
        line=text;
        width=w;
        height=h;
    }

    int[] project(int[] box,int w,int h){
        return new int[]{Math.round(box[0]*(float)w/width),Math.round(box[1]*(float)h/height),
                Math.round(box[2]*(float)w/width),Math.round(box[3]*(float)h/height)};
    }

    boolean overlaps(WatermarkDetector.Hit hit){
        int pad=(badge[3]-badge[1])/4;
        return hit.right>Math.min(line[0],badge[0])-pad && hit.left<Math.max(line[2],badge[2])+pad
                && hit.top<line[3]+pad && hit.bottom>badge[1]-pad;
    }

    private static int luma(int c){
        return ((c>>16&255)+2*(c>>8&255)+(c&255)+2)>>2;
    }

    static CornerStamp find(int[] pixels,int w,int h){
        if(w<112 || h<112 || (long)w*h>pixels.length)return null;
        // Use several thresholds: a white panel can be joined to a bright
        // desktop at the threshold used by the general text recognizer.
        int cw=(w*42)/100, ch=h*28/100, y0=h-ch;
        int minH=Math.max(8,Math.min(w,h)/55),maxH=Math.min(h/8,w/6);
        byte[] work=new byte[cw*ch];
        int[] queue=new int[work.length];
        for(int side=0;side<2;side++){
            int x0=side==0?w-cw:0;
            for(int cutoff : new int[]{237,247,222}){
                for(int y=0,p=0;y<ch;y++){
                    for(int x=0,i=(y0+y)*w+x0;x<cw;x++,i++,p++){
                        int c=pixels[i];
                        work[p]=(byte)((c>>>24)>220 && luma(c)>=cutoff ? 1:0);
                    }
                }
                for(int seed=0;seed<work.length;seed++){
                    if(work[seed]==0)continue;
                    int n=1,l=cw,t=ch,r=0,b=0;
                    queue[0]=seed;
                    work[seed]=0;
                    for(int j=0;j<n;j++){
                        int p=queue[j],x=p%cw,y=p/cw;
                        l=Math.min(l,x);r=Math.max(r,x+1);
                        t=Math.min(t,y);b=Math.max(b,y+1);
                        if(x>0 && work[p-1]>0){work[p-1]=0;queue[n++]=p-1;}
                        if(x+1<cw && work[p+1]>0){work[p+1]=0;queue[n++]=p+1;}
                        if(y>0 && work[p-cw]>0){work[p-cw]=0;queue[n++]=p-cw;}
                        if(y+1<ch && work[p+cw]>0){work[p+cw]=0;queue[n++]=p+cw;}
                    }
                    int dx=r-l,dy=b-t;
                    if(dy<minH||dy>maxH||dx<dy*1.32f||dx>dy*2.53f||
                        n<dx*dy*.39f||n>dx*dy*.94f||l==0||r==cw||t==0)continue;
                    if((side==0?cw-r:l)>dy*4.1f||ch-b<dy*.67f||ch-b>dy*5.4f)continue;
                    int[] box={l+x0,t+y0,r+x0,b+y0};
                    if(!enclosed(pixels,w,box))continue;
                    int[] text=findLine(pixels,w,h,box,side==0);
                    if(text!=null)return new CornerStamp(box,text,w,h);
                }
            }
        }
        return null;
    }

    // A legitimate badge has a pale rim on all sides, with multiple
    // contrasting strokes in both halves. Reject reflections and bare panels.
    private static boolean enclosed(int[] px,int w,int[] box){
        int dx=box[2]-box[0],dy=box[3]-box[1];
        int rim=0,pale=0,left=0,right=0,broken=0,rows=0;
        int inset=Math.max(1,Math.round(dy*.095f));
        for(int y=0;y<dy;y++){
            int transitions=0;
            boolean last=false;
            for(int x=0,j=(box[1]+y)*w+box[0];x<dx;x++,j++){
                int tone=luma(px[j]);
                if(y<inset||y>=dy-inset||x<inset||x>=dx-inset){
                    if((y>=dy*.22f && y<dy*.78f)||(x>=dy*.22f && x<dx-dy*.22f)){
                        rim++;
                        if(tone>=211)pale++;
                    }
                }else{
                    boolean ink=tone<205;
                    if(ink){if(x<dx/2)left++;else right++;}
                    if(ink!=last)transitions++;
                    last=ink;
                }
            }
            if(transitions>=4)broken++;
            if(transitions>0)rows++;
        }
        int area=dx*dy;
        return pale>.82f*rim && Math.min(left,right)>.028f*area &&
                left+right<.43f*area && rows>=dy*.30f && broken>=dy*.17f;
    }

    private static int[] findLine(int[] px,int w,int h,int[] box,boolean right){
        int d=box[3]-box[1], edge=right?box[2]:box[0];
        int span=Math.min(w*(w<10*d?78:59)/100,12*d);
        int l=Math.max(0,edge-(right?span:d/4)),r=Math.min(w,edge+(right?d/4:span));
        int t=box[3]+Math.max(2,Math.round(.185f*d)),b=Math.min(h-1,box[3]+Math.round(1.23f*d));
        if(b-t<d*.41f || r-l<d)return null;
        int rw=r-l,rad=Math.max(2,d/11);
        byte[] signal=new byte[rw*(b-t)];
        int[] cols=new int[rw],rows=new int[b-t];
        for(int y=t;y<b;y++){
            for(int x=l,p=y*w+l;x<r;x++,p++){
                int c=px[p],v=luma(c);
                if(v<194||(c>>>24)<210)continue;
                int avg=(luma(px[y*w+Math.max(0,x-rad)])+luma(px[y*w+Math.min(w-1,x+rad)])+
                        luma(px[p-rad*w])+luma(px[Math.min(h-1,y+rad)*w+x]))/4;
                // Bright strokes (including thin strokes surviving JPEG)
                // must stand out from their own immediate surroundings.
                if(v-avg<(v>=235?9:v>=222?17:32))continue;
                cols[x-l]++;
                signal[(y-t)*rw+x-l]=1;
            }
        }
        int required=Math.max(2,d/13),gap=Math.round(d*.93f);
        for(int i=0;i<rw;i++){
            int a=right?rw-i-1:i;
            if(cols[a]<required)continue;
            int anchor=l+a;
            if(Math.abs(anchor-edge)>3.9f*d)break;
            int end=a,count=1;
            for(int k=i+1;k<rw;k++){
                int q=right?rw-k-1:k;
                if(Math.abs(q-end)>gap)break;
                if(cols[q]>=required){end=q;count++;}
            }
            int low=Math.min(end,a),high=Math.max(end,a)+1,len=high-low;
            i=right?rw-low-1:high-1;
            if(len<1.27f*d || count<.37f*len)continue;
            int peak=0,top=b,bottom=t,hits=0,strong=0;
            for(int y=t;y<b;y++){
                int n=0;
                for(int j=low;j<high;j++)n+=signal[(y-t)*rw+j];
                rows[y-t]=n;
                peak=Math.max(peak,n);
            }
            // Keep the compact stripe of glyphs, not isolated highlights
            // from the desktop or a diagonal boundary above the line.
            int threshold=Math.max(2,Math.max(Math.round(len*.06f),Math.round(peak*.20f)));
            for(int y=t;y<b;y++){
                int n=rows[y-t];
                if(n<threshold)continue;
                if(top==b && y<t+Math.max(1,d/7) && n<peak*.33f)continue;
                top=Math.min(top,y);bottom=y+1;strong++;hits+=n;
            }
            int size=bottom-top;
            if(size<d*.29f||size>d*.91f||strong<size*.55f||hits<len*size*.079f||
                    hits>len*size*.52f || top>box[3]+d*.66f)continue;
            // Already partially processed: only accept a detached line if
            // the badge and the remaining prefix have the expected symmetry.
            if(Math.abs(anchor-edge)>d*.5f && (Math.abs(anchor-edge)>d*3.7f ||
                    len>2.8f*d || size<d*.36f || size>d*.71f))continue;
            int pad=Math.max(1,Math.round(d*.030f));
            int x1=l+low,x2=l+high;
            // Isolated highlights (for instance, a thread in fabric) can
            // join the permissive scan and make its box too tall or wide.
            // Refit to the bright band only if there is evidence of spill.
            boolean overflow=(right?x2-edge:edge-x1)>.18f*d;
            if(len>2.6f*d && (overflow||size>.65f*d||len>5.15f*d) && Math.abs(anchor-edge)<.40f*d){
                int stop=top,nRows=0,first=len,last=0;
                int light=d>=26?234:221;
                int[] cores=new int[len];
                for(int y=top;y<bottom;y++){
                    int n=0;
                    for(int j=low;j<high;j++)if(signal[(y-t)*rw+j]!=0&&
                            luma(px[y*w+l+j])>=light)n++;
                    if(n<Math.max(3,Math.round(len*.04f)))continue;
                    stop=y+1;nRows++;
                    // Use upper and central strokes to avoid including
                    // reflective lines beyond the baseline.
                    if(y>=top+.37f*d)continue;
                    for(int j=low;j<high;j++)if(signal[(y-t)*rw+j]!=0&&
                            luma(px[y*w+l+j])>=light-18)cores[j-low]++;
                }
                for(int j=0;j<len;j++)if(cores[j]>=2){
                    first=Math.min(first,j);last=j+1;
                }
                int aligned=right?x1+last:x1+first;
                if(nRows>.24f*d&&last-first>.56f*len&&Math.abs(aligned-edge)<.41f*d){
                    if(size>.65f*d&&bottom-stop>.08f*d&&stop-top>.39f*d)bottom=stop;
                    if(right&&first>.30f*d)x1+=first;
                    if(!right&&len-last>.30f*d)x2=x1+last;
                    if(overflow){
                        if(right)x2=Math.max(edge,aligned);else x1=Math.min(edge,aligned);
                    }
                }
            }
            if(right&&Math.abs(x2-edge)<d*.20f)x2=edge;
            if(!right&&Math.abs(x1-edge)<d*.20f)x1=edge;
            return new int[]{Math.max(0,x1-pad),Math.max(0,top-pad),
                    Math.min(w,x2+pad),Math.min(h,bottom+pad)};
        }
        return null;
    }
}
