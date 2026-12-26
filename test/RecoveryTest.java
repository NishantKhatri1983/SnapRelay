package local.snaprelay;

public final class RecoveryTest {
    private static int checks;
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Recovery check "+(checks+1));
        checks++;
    }
    public static void main(String[] args) {
        Recovery r=new Recovery();
        check(!r.start(true,false,true)); // no restart after Stop
        check(!r.start(true,true,false)); // revoked grant
        check(!r.start(false,false,false));
        check(r.start(false,false,true));
        int id=r.begin(0);
        check(r.current(id));
        check(r.confirm(id));
        check(!r.confirm(id));
        check(r.ended(id,500,true,false)==3000);
        check(r.waiting(id));
        r.stop();
        check(!r.current(id) && !r.waiting(id));
        check(!r.confirm(id));
        check(r.start(true,true,true)); // previously requested session only
        int restored=r.begin(0);
        check(!r.current(id) && r.current(restored));
        check(r.ended(id,800,true,false)==-1 && r.current(restored));
        check(r.ended(restored,900,true,true)==-1 && !r.waiting(restored));
        check(r.start(false,false,true));
        for(long delay : new long[]{3000,15000,60000,-1}) {
            id=r.begin(0);
            check(r.ended(id,600000,true,false)==delay); // an idle pipe isn't proof of consent
            check(r.waiting(id)==(delay>0));
        }
        check(r.start(false,true,true));
        id=r.begin(1000);
        check(r.ended(id,1100,true,false)==3000);
        id=r.begin(4100);
        check(r.confirm(id));
        check(r.ended(id,124100,true,false)==3000); // healthy session resets backoff
        id=r.begin(127100);
        check(r.ended(id,127200,false,false)==-1 && !r.waiting(id));
        check(r.start(false,false,true));
        id=r.begin(0);
        r.stop();
        check(r.ended(id,10,true,false)==-1 && !r.waiting(id));
        check(r.start(false,false,true));
        int old=r.begin(0);
        check(r.start(true,true,true)); // notification reconnect replaces active reader
        int fresh=r.begin(10);
        check(!r.confirm(old) && r.confirm(fresh));
        check(r.ended(old,20,true,false)==-1 && r.current(fresh));
        System.out.println("PASS: "+checks+" recovery, backoff, access, cancellation and stale reader checks");
    }
}
