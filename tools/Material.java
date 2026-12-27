import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;
class Material {
 public static void main(String[] args) throws Exception {
  var src=new File(args[0]);var dst=new File(args[1]);dst.mkdirs();
  for(var f:src.listFiles((d,n)->n.endsWith(".png"))){
   var raw=ImageIO.read(f); var out=new BufferedImage(64,32,BufferedImage.TYPE_INT_ARGB);
   int[][] palette={{139,145,151},{58,62,66},{172,133,53},{29,32,34},{192,199,202},{56,115,101},{55,81,116},{133,75,47},{158,154,133},{89,103,53},{111,64,55},{111,119,126}};
   int best=0,bx=4,by=4;
   for(int y=0;y<=8;y++) for(int x=0;x<=8;x++) {int score=0; for(int j=0;j<8;j++)for(int i=0;i<8;i++)if((raw.getRGB(x+i,y+j)>>>24)>245)score++; score=score*32-Math.abs(x-4)-Math.abs(y-4);if(score>best){best=score;bx=x;by=y;}}
   System.out.println(f.getName()+"\t"+bx+"\t"+by);
   for(int t=0;t<16;t++) for(int y=0;y<8;y++) for(int x=0;x<8;x++){
    int input=raw.getRGB(bx+x,by+y); int luminance=((input>>16&255)*3+(input>>8&255)*5+(input&255)*2)/10;
    int[] p=palette[Math.min(t,palette.length-1)]; int[] c=p.clone(); int wear=(input>>>24)>245?(luminance-132)/15:0;
    int v=wear + ((x/2+y/3)%3-1)*2+(y==0?9:y==7?-10:0);
    if(t==12 && (input>>>24)>245){c[0]=input>>16&255;c[1]=input>>8&255;c[2]=input&255;}
    if(t==13){c=new int[]{30,61,52}; if(y==1||y==6||x==1||x==6)c=new int[]{52,106,86};if(x>=2&&x<=5&&y==5-(x%3))c=new int[]{108,164,129};}
    if(t==14){c=(x+y)%2==0?new int[]{35,37,39}:new int[]{47,49,51};}
    if(t==15){c=new int[]{62,86,115};if(y>=2&&y<=5&&x>=2&&x<=5&&Math.abs(y-3.5)<=(5.5-x)/1.4)c=new int[]{206,218,222};}
    out.setRGB((t%8)*8+x,(t/8)*8+y,0xff000000|Math.clamp(c[0]+v,0,255)<<16|Math.clamp(c[1]+v,0,255)<<8|Math.clamp(c[2]+v,0,255));
   }
   ImageIO.write(out,"PNG",new File(dst,f.getName()));
  }
 }
}
