package com.lostrealm.assistant

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import android.widget.Toast

/** 仅安卓 10 使用：系统要求录屏时必须有前台服务 */
class CaptureService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (android.os.Build.VERSION.SDK_INT != 29) { stopSelf(); return START_NOT_STICKY }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("cap", "截图", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "cap").setContentTitle("失落战境助手正在截图")
            .setSmallIcon(android.R.drawable.ic_menu_camera).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val data = i?.getParcelableExtra<Intent>("data")
        val rec = RecorderService.instance
        if (data == null || rec == null) stopSelf()
        else {
            rec.projection = getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(i.getIntExtra("code", 0), data)
            Toast.makeText(this, "截图已授权", Toast.LENGTH_LONG).show()
        }
        return START_NOT_STICKY
    }
}
