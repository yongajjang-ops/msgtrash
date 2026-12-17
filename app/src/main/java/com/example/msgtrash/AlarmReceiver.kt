package com.example.msgtrash

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Prefs.enabled(context)) return
        Prefs.setPending(context, true)
        Scheduler.schedule(context) // 내일 같은 시각으로 재예약
        if (MsgService.instance == null) {
            Prefs.appendLog(context, "예약 시각이 됐지만 접근성 서비스가 꺼져 있어요. 켜면 다음 잠금 해제 때 실행돼요.")
        }
        JobGate.tryRun(context)
    }
}
