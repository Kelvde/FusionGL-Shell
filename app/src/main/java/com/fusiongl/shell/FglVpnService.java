package com.fusiongl.shell;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;

import net.burningtnt.terracotta.TerracottaAndroidAPI;

/**
 * FusionGL Shell 的 Terracotta 虚拟局域网 VPN 服务。
 *
 * 复用 libterracotta.so（GPLv3）的原生组网核心，与 ZL2 / HMCL 的 Terracotta 完全互通。
 * 收到 Terracotta 的 VpnService 请求后，建立系统 VPN 隧道；
 * addDisallowedApplication(自身) 避免把启动器自己的流量也导进隧道造成回环。
 */
public class FglVpnService extends VpnService {

    public static final int REQ_PREPARE_VPN = 0x7E1;

    /** 由 Activity 调用：先请求系统 VPN 授权，拿到授权后启动服务 */
    public static void requestVpn(Activity activity) {
        Intent intent = VpnService.prepare(activity);
        if (intent != null) {
            activity.startActivityForResult(intent, REQ_PREPARE_VPN);
        } else {
            activity.startService(new Intent(activity, FglVpnService.class));
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Builder builder = new Builder().setSession("FusionGL Terracotta");
        try {
            builder.addDisallowedApplication(getPackageName());
        } catch (PackageManager.NameNotFoundException ignored) {
        }

        TerracottaAndroidAPI.VpnServiceRequest request;
        try {
            request = TerracottaAndroidAPI.getPendingVpnServiceRequest();
        } catch (IllegalStateException e) {
            // 原生侧无挂起请求（授权超时等），直接停止
            stopSelf();
            return START_NOT_STICKY;
        }
        ParcelFileDescriptor fd = request.startVpnService(builder);
        // fd 由 Terracotta 原生核心持有直到退出；这里不 close
        return START_STICKY;
    }

    @Override
    public void onRevoke() {
        // 用户在系统设置里撤销了 VPN 授权
        stopSelf();
        super.onRevoke();
    }
}
