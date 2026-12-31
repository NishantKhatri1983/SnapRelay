package local.snaprelay;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;

/** Private notification target. Never renew consent via the exported launcher. */
public final class ReconnectActivity extends MainActivity {
    private boolean pending;
    @Override protected boolean skipAutoStart() { return true; }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        pending=state==null;
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        pending=true;
    }
    @Override protected void onPostResume() {
        super.onPostResume();
        if (!pending) return;
        pending=false;
        if (!Actions.prefs(this).getBoolean(Listener.WANTED,false)) return;
        boolean canListen = checkSelfPermission(Manifest.permission.READ_LOGS)==PackageManager.PERMISSION_GRANTED
                || (DevModeBridge.useBridge(this) && DevModeBridge.isTrustedProvider(this));
        if (!canListen) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) return;
        try { startForegroundService(new Intent(this,Listener.class).setAction("RECONNECT")); }
        catch (RuntimeException e) { Actions.say(this,"Tap Start to reconnect"); }
    }
}
