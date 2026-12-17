package com.example.msgtrash

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager

object JobGate {
    /**
     * 예약된 실행이 대기 중이고 폰이 켜져 있고 잠금이 풀려 있으면 바로 실행.
     * 잠겨 있으면 대기 상태로 두었다가, 잠금을 푸는 순간(USER_PRESENT) 다시 호출됨.
     */
    fun tryRun(ctx: Context) {
        if (!Prefs.pending(ctx)) return
        val svc = MsgService.instance ?: return
        val km = ctx.getSystemService(KeyguardManager::class.java)
        val pm = ctx.getSystemService(PowerManager::class.java)
        if (km.isKeyguardLocked || !pm.isInteractive) return
        Prefs.setPending(ctx, false)
        svc.startJob(false)
    }
}
