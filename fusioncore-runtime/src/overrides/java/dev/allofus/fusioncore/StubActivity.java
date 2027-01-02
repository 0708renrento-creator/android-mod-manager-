package dev.allofus.fusioncore;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import android.widget.TextView;

public class StubActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        dev.allofus.fusioncore.tools.RuntimeEvidence.recordCurrent(
                "FALLBACK_STUB_CREATED", getClass().getName()
        );
        Log.e("FusionCoreHost", "Activity handoff reached the fallback stub; game activity interception did not complete.");
        TextView message = new TextView(this);
        message.setText("Among Us の起動引き継ぎに失敗しました。MOD Manager に戻ってログを確認してください。");
        message.setTextSize(16f);
        message.setPadding(32, 32, 32, 32);
        setContentView(message);
        new Handler(Looper.getMainLooper()).postDelayed(
                () -> Process.killProcess(Process.myPid()),
                1500L
        );
    }
}
