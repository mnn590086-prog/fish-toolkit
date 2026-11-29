package dev.fishdock.app;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;

/**
 * 无障碍服务：目前只做「在线状态」与事件计数，不外传、不读输入内容。
 *
 * 立场：无障碍权限在 Android 上是最高等级的可读权限之一，所以这个服务
 * 不记录节点文本、不抓输入框内容，只保留"服务是否在跑"和事件类型统计，
 * 供遥控器面板显示。要用更强的能力时再逐项加，并在界面上写明。
 */
public class FishAccessibility extends AccessibilityService {

    static volatile boolean connected = false;
    static volatile long events = 0;
    static volatile String lastType = "";

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        connected = true;
        lastType = "connected";
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        events++;
        if (event != null && event.getEventType() != 0) {
            CharSequence cls = event.getClassName();
            lastType = cls == null ? String.valueOf(event.getEventType()) : cls.toString();
        }
    }

    @Override
    public void onInterrupt() {
        // 无长任务可中断
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        connected = false;
        return super.onUnbind(intent);
    }
}
