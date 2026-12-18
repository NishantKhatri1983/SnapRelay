package local.snaprelay;
import java.util.Locale;

public final class Replay {
    // Synthetic epoch, process IDs and uptime, not captured device records.
    static final long T=1700000000000L;
    static String log(int t,int down,boolean up) {
        return String.format(Locale.US," %d.%03d  1000  1234  5678 D KEYLOG_PhoneWindowManagerExtImpl: overrideInterceptKeyBeforeQueueing:KeyEvent { action=ACTION_%s, keyCode=KEYCODE_ACTION_BUTTON_CLICK, scanCode=735, metaState=0, flags=0x8, repeatCount=0, eventTime=%d, downTime=%d, deviceId=3, source=0x101, displayId=-1 }, keyguardOn = false", (T+t)/1000,t%1000,up?"UP":"DOWN",(100000L+t)*1000000,(100000L+down)*1000000);
    }
    static StringBuilder out=new StringBuilder();
    static KeyStream k=new KeyStream(g->out.append(g));
    static int tests;
    static void check(String expected) {
        if (!out.toString().equals(expected)) throw new AssertionError("#"+(tests+1)+": "+out+" expected "+expected);
        tests++; out.setLength(0);
    }
    static void press(int a,int b) { k.accept(log(a,a,false),T+a,T); k.accept(log(b,a,true),T+b,T); }
    public static void main(String[] args) {
        press(20,140); k.advance(T+489); check(""); k.advance(T+490); check("0");
        press(1000,1120); press(1250,1370); k.advance(T+2000); check("1");
        press(2100,2750); k.advance(T+3400); check("2");
        press(4000,4080); k.accept(log(4080,4000,true),T+4082,T); k.advance(T+4550); check("0");
        String line=log(5500,5400,true);
        for(String bad: new String[]{line.replace("1000  1234","10123  1234"),line.replace("735,","0,"),line.replace(KeyStream.KEY,"KEYCODE_VOLUME_UP"),line.replace("0x8","0x28"),"should not notify undefined keys in restrict listen mode"}) k.accept(bad,T+5500,T);
        k.advance(T+6000); check("");
        k.accept(log(6100,6000,true),T+9900,T); k.accept(log(7200,7100,true),T+7210,T+7205); k.advance(T+10000); check("");
        k.accept(log(10900,10100,true).replace(" 1000 "," system "), T+10902,T); check("2");
        press(12000,12099); press(12500,12600); k.advance(T+13000); check("00");
        press(14000,14080); press(14200,15000); check("2");
        k.accept(log(16000,16000,false),T+16001,T); k.advance(T+32000); check("");
        press(32500,32590); k.advance(T+33000); check("0");
        for (int searchGesture=0;searchGesture<3;searchGesture++) {
            final int selected=searchGesture;
            k=new KeyStream(g->{ if (g==selected) out.append("search"); });
            press(30,140); k.advance(T+600);
            press(1000,1110); press(1220,1330); k.advance(T+2000);
            press(2250,3200); k.advance(T+4000);
            check("search");
        }
        System.out.println("PASS: "+tests+" gesture and rejection checks");
    }
}
