package local.snaprelay;

public final class TorchTest {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        check(TorchTiming.DEFAULT==15 && TorchTiming.MAX==60);
        check(TorchTiming.seconds(-1)==0 && TorchTiming.seconds(61)==60);
        for(int n=0;n<=60;n++) {
            TorchTiming t=new TorchTiming();
            t.start(5000,n);
            check(t.displaySeconds(5000)==n);
            check(t.remaining(5000)==1000*n);
            if(n>0) check(t.displaySeconds(5000+n*1000-1)==1);
            check(t.remaining(5000+n*1000)==0 && t.displaySeconds(5050+n*1000)==0);
        }
        for(int level=1;level<=4;level++) check(TorchTiming.level(level,4)==level);
        check(TorchTiming.level(0,4)==1 && TorchTiming.level(5,4)==4 && TorchTiming.level(4,1)==1);
        System.out.println("PASS: 0–60 s deadlines, countdown, bounds, and torch levels");
    }
}
