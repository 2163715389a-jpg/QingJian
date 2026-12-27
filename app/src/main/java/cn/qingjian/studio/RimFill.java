package cn.qingjian.studio;

/**
 * A badge at the end of a solid surface can hide an edge visible on just
 * one side. Extend the edge only if the visible samples fit a line and
 * the upper and lower borders agree with the two sides of that line.
 */
final class RimFill {
    private RimFill(){}
    private static int lum(int c){return ((c>>>16&255)+2*(c>>>8&255)+(c&255)+2)>>2;}
    private static int clamp(int n,int lo,int hi){return Math.max(lo,Math.min(hi,n));}
    private static int color(int r,int g,int b){
        return 0xff000000|(clamp(r,0,255)<<16)|(clamp(g,0,255)<<8)|clamp(b,0,255);
    }
    private static int mean(int[] p,int w,int x,int y,int rx,int ry){
        int r=0,g=0,b=0,n=0;
        for(int j=y-ry;j<=y+ry;j++)for(int i=x-rx;i<=x+rx;i++){
            int c=p[j*w+i];r+=c>>16&255;g+=c>>8&255;b+=c&255;n++;
        }
        return color((r+n/2)/n,(g+n/2)/n,(b+n/2)/n);
    }
    private static int shift(int a,int b,int c,int noise){
        return color((a>>16&255)+(b>>16&255)-(c>>16&255)+noise,
                (a>>8&255)+(b>>8&255)-(c>>8&255)+noise,(a&255)+(b&255)-(c&255)+noise);
    }
    private static int sample(int[] p,int w,int x,float y){
        int j=(int)y;
        return BadgeRepair.mix(p[j*w+x],p[(j+1)*w+x],y-j);
    }
    static boolean apply(int[] p,int w,int h,int[] a,int limit){
        if(a==null||a.length<4||p==null||p.length<(long)w*h)return false;
        int l=a[0],t=a[1],r=a[2],b=a[3],d=b-t,width=r-l;
        if(d<15||width<d||width>3*d||l<2*d||t<d+5||r+d/3>w||b+Math.max(1,Math.min(3,d/9))>Math.min(limit,h-1))return false;
        int guard=Math.max(3,Math.round(.1f*d)),span=Math.max(1,Math.round(.035f*d));
        int top=t-guard,bot=Math.min(Math.min(limit,h-1),b+guard);
        int left=l-guard,right=r+Math.max(2,guard/2);
        // Trace the centre of a consistent descending edge. Fit in local
        // coordinates to avoid precision loss on large photographs.
        int count=0;float sx=0,sy=0,sxx=0,sxy=0,syy=0;
        int step=Math.max(1,d/64);
        for(int x=l-(d*17/10);x<left-span;x+=step){
            int best=44,peak=-1;
            for(int y=t+d/4;y<b-span;y++){
                int diff=lum(p[(y-span)*w+x])-lum(p[(y+span)*w+x]);
                if(diff>best){best=diff;peak=y;}
            }
            if(peak<0)continue;
            int mass=0;float moment=0;
            for(int y=peak-span;y<=peak+span;y++){
                int diff=lum(p[(y-1)*w+x])-lum(p[y*w+x]);
                if(diff>0){mass+=diff;moment+=(y-t-.5f)*diff;}
            }
            if(mass==0)continue;
            float u=x-l,v=moment/mass;
            count++;sx+=u;sy+=v;sxx+=u*u;sxy+=u*v;syy+=v*v;
        }
        if(count*step<d*1.05f)return false;
        float slope=(sxy-sx*sy/count)/(sxx-sx*sx/count);
        float y0=(sy-slope*sx)/count;
        float error=(syy-y0*sy-slope*sxy)/count;
        if(Math.abs(slope)>.20f||error>Math.max(.8f,.00033f*d*d)||
                Math.min(y0,y0+slope*width)<.32f*d||Math.max(y0,y0+slope*width)>.91f*d)return false;
        int nr=Math.max(2,d/10),k=Math.max(1,d/22),xRef=left-nr-1;
        int base=mean(p,w,xRef,top-k,nr,k);
        int above=lum(base),below=lum(mean(p,w,xRef,bot-k,nr,k));
        if(above-below<45||below>112)return false;
        int good=0;
        for(int x=l;x<r;x++){
            int up=p[top*w+x],down=p[bot*w+x];
            if((up>>>24)>240&&(down>>>24)>240&&Math.abs(lum(up)-above)<52&&
                    Math.abs(lum(down)-below)<55&&lum(up)-lum(down)>44)good++;
        }
        if(good*10<width*7)return false;
        // Detect the end of the dark underside from the lower border.
        int end=right;
        for(int x=r-width/4;x<right;x++)if(lum(mean(p,w,x,bot,span,0))>below+83){end=x;break;}
        int cut=Math.max(2,d/10),edgeY=Math.round(t+y0+slope*(xRef-l));
        int[] ref=new int[bot-top+1];
        for(int y=top;y<=bot;y++){
            int sample=clamp(y,top,edgeY-cut);
            ref[y-top]=mean(p,w,xRef,sample,nr,k);
        }
        int furthest=r-guard;
        while(furthest>r-width/4&&Math.abs(lum(mean(p,w,furthest,top-k,k,k))-above)>45)furthest--;
        // The side of the surface can run obliquely through a rounded
        // corner of the badge. Follow a matching edge above the obscured
        // portion so that its unobstructed outer margin remains intact.
        float borderAtTop=right+guard,lean=0;
        count=0;sx=0;sy=0;sxx=0;sxy=0;syy=0;
        for(int y=top-d/2;y<=top;y+=step){
            int best=36,peak=-1;
            for(int x=r-d/3;x<r+d/5;x++){
                int diff=lum(p[y*w+x+span])-lum(p[y*w+x-span]);
                if(diff>best){best=diff;peak=x;}
            }
            if(peak<0)continue;
            float u=y-top,v=peak-r;
            count++;sx+=u;sy+=v;sxx+=u*u;sxy+=u*v;syy+=v*v;
        }
        if(count*step>d*.37f){
            float m=(sxy-sx*sy/count)/(sxx-sx*sx/count),q=(sy-m*sx)/count;
            if(Math.abs(m)<.45f&&Math.abs(q)<guard&&(syy-q*sy-m*sxy)/count<1.5f*span*span){
                borderAtTop=r+q;lean=m;
            }
        }
        for(int x=left;x<right;x++){
            float edge=t+y0+slope*(x-l);
            int tint=mean(p,w,Math.min(furthest-k,x),top-k,k*2,k);
            int bandX=left-1-(x-left)%(d/2);
            for(int y=top;y<bot;y++){
                int i=y*w+x;float dist=y-edge;
                // Restore the exposure gradient and grain independently.
                int gy=Math.max(k,top-k-1-(y-top)*3/4);
                int gx=x-guard-(top-gy)/3;
                gx=Math.min(gx,(int)(borderAtTop+lean*(gy-top))-2*k);
                int grain=Math.min(3,k);
                int noise=lum(p[gy*w+gx])-lum(mean(p,w,gx,gy,grain,grain));
                int c=shift(tint,ref[y-top],base,clamp(noise,-24,24));
                float terminal=end<right?Math.max(0,x-r+guard)/(float)guard:0;
                float local=dist+terminal*terminal*span;
                if(local>-cut){
                    float yy=y+slope*(bandX-x)+(local-dist);
                    int lip=sample(p,w,bandX,Math.max(0,Math.min(bot-1,yy)));
                    float kLip=Math.min(1,Math.max(0,(local+cut)/(cut-.9f)));
                    c=BadgeRepair.mix(c,lip,kLip);
                }
                if(local>0){
                    float u=Math.min(1,Math.max(0,local/(bot-edge)));
                    if(end<right){
                        float stop=end+(right-end)*(1-u)*(1-u);
                        float exposure=Math.max(0,Math.min(1,.5f+(x-stop)/(span*2)));
                        int tip=mean(p,w,right+span,clamp(y,top+span,bot-span),span,span);
                        int lower=p[bot*w+Math.min(w-1,Math.max(end+2*span,x))];
                        c=BadgeRepair.mix(c,BadgeRepair.mix(tip,lower,u),exposure);
                    }
                    if(x<end-span)c=BadgeRepair.mix(c,p[bot*w+x],u*u);
                }
                int border=Math.min(Math.min(y-top+1,bot-y),x-left+1);
                float amount=Math.min(1,border/(float)(guard-1));
                amount=Math.min(amount,(right-x)/(float)Math.max(2,guard/2));
                float side=borderAtTop+lean*(y-top);
                if(side<right+span && y<t+d/2 && x>=side-span)
                    amount*=Math.max(0,Math.min(1,.5f+(side-x)/(span*1.2f)));
                p[i]=BadgeRepair.mix(p[i],c,amount);
            }
        }
        return true;
    }
}
