package com.viadesk.launcher;

import android.service.notification.NotificationListenerService;

/** 空壳服务：只用来拿「通知使用权」，有了它才能读系统当前媒体会话。 */
public class MediaAccessService extends NotificationListenerService {
}
