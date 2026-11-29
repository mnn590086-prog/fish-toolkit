package dev.bandinstall.app;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.MotionEvent;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 坐标校准向导：两次点击标定隐藏调试页的「安装按钮」与「返回参照点」。
 * 真机使用时：先在手环连接状态下打开 Mi Fitness 隐藏调试页截图，
 * 按截图上的按钮位置在此页面点两下即可。
 */
public class CalibrateActivity extends Activity {

    private int stage = 0;
    private int installX, installY, backX, backY;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        GlassBackdrop.applyTo(getWindow());
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_calibrate);
        TextView hint = findViewById(R.id.cal_hint);
        hint.setText(R.string.cal_step1);

        findViewById(R.id.cal_root).setOnTouchListener((v, event) -> {
            if (event.getAction() != MotionEvent.ACTION_UP) return true;
            int x = (int) event.getX();
            int y = (int) event.getY();
            if (stage == 0) {
                installX = x;
                installY = y;
                stage = 1;
                hint.setText(R.string.cal_step2);
            } else if (stage == 1) {
                backX = x;
                backY = y;
                SharedPreferences prefs = getSharedPreferences("band", MODE_PRIVATE);
                prefs.edit()
                        .putInt("calib_x", installX).putInt("calib_y", installY)
                        .putInt("calib_bx", backX).putInt("calib_by", backY)
                        .apply();
                Toast.makeText(this, getString(R.string.cal_saved, installX, installY),
                        Toast.LENGTH_LONG).show();
                finish();
            }
            return true;
        });
    }
}
