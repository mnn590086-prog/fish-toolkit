package dev.bandinstall.app;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;

/** 新手教程：五步，白话，目标是把"我啥也不会"也带会。 */
public class GuideActivity extends Activity {

    private static final String[][] STEPS = {
            {"第 1 步 / 共 5 步", "这是干嘛的",
                    "把别人做的「手环小应用」装到你小米手环上。\n\n你不用懂代码，只要会点按钮。"},
            {"第 2 步 / 共 5 步", "先下个安装包",
                    "去「米坛社区」下载 .rpk 文件（手环小应用都长这样）。\n\n下载好放手机里就行，不用解压。"},
            {"第 3 步 / 共 5 步", "把包导进来",
                    "点下面「导入 .rpk」→ 选你下载的文件。\n\nApp 会弹窗告诉你：名字、版本、适配哪个手环。看到这些说明认出来了。"},
            {"第 4 步 / 共 5 步", "拿一把「钥匙」",
                    "装手环需要 authkey（就是钥匙），只弄一次。\n\n方法：打开「小米运动健康」→ 我的 → 关于 → 连点最上面的 App 图标 7 下 → 会提示日志已导出。\n\n回到本 App，点「从运动健康日志提取」→ 选那个导出的文件，App 会自己把钥匙填好。"},
            {"第 5 步 / 共 5 步", "开始安装",
                    "选好包 → 点「装进手环」→ 点「开始」→ 扫描出你的手环 → 点它。\n\n剩下的认证、传文件全自动，进度条走完就装好了。"}
    };

    private int index;
    private TextView stepView;
    private TextView titleView;
    private TextView bodyView;
    private Button nextBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        GlassBackdrop.applyTo(getWindow());
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_guide);
        stepView = findViewById(R.id.guide_step);
        titleView = findViewById(R.id.guide_title);
        bodyView = findViewById(R.id.guide_body);
        nextBtn = findViewById(R.id.guide_next);
        Button skip = findViewById(R.id.guide_skip);
        nextBtn.setOnClickListener(v -> {
            index++;
            if (index >= STEPS.length) {
                finishGuide();
            } else {
                render();
            }
        });
        skip.setOnClickListener(v -> finishGuide());
        render();
    }

    private void render() {
        stepView.setText(STEPS[index][0]);
        titleView.setText(STEPS[index][1]);
        bodyView.setText(STEPS[index][2]);
        boolean last = index == STEPS.length - 1;
        nextBtn.setText(last ? "知道了，开始用" : "下一步");
        setTitle("");
    }

    private void finishGuide() {
        getSharedPreferences("band", MODE_PRIVATE).edit().putBoolean("guide_seen", true).apply();
        finish();
    }
}
