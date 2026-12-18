package com.example.msgtrash

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private enum class Res { NONE, DONE, FAIL }

/**
 * 삼성 메시지 앱 화면을 자동으로 조작해서, 등록한 번호의 대화를 휴지통으로 보낸다.
 * (화면 구성이 다르면 동작하지 않을 수 있으며, 과정은 앱의 '실행 기록'에 남는다.)
 */
class MsgService : AccessibilityService() {

    companion object {
        @Volatile var instance: MsgService? = null
        const val PKG = "com.samsung.android.messaging"
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    private var unlockReceiver: BroadcastReceiver? = null
    @Volatile private var lastPages = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                JobGate.tryRun(c)
            }
        }
        unlockReceiver = r
        val f = IntentFilter(Intent.ACTION_USER_PRESENT)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(r, f)
        }
        JobGate.tryRun(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        try {
            unlockReceiver?.let { unregisterReceiver(it) }
        } catch (_: Exception) {
        }
        unlockReceiver = null
        return super.onUnbind(intent)
    }

    // ───────── 실행 ─────────

    fun startJob(manual: Boolean) {
        if (running) {
            toast("이미 실행 중이에요")
            return
        }
        running = true
        thread {
            try {
                runJob(manual)
            } catch (e: Exception) {
                log("오류: ${e.javaClass.simpleName} ${e.message}")
                toast("정리 중 오류가 났어요. 실행 기록을 확인해 주세요")
            } finally {
                running = false
            }
        }
    }

    private fun runJob(manual: Boolean) {
        val ctx = applicationContext
        log("──── 정리 시작 (${if (manual) "수동" else "예약"}) ────")

        val entries = Prefs.numbers(ctx)
        val targets = entries.filter { !Prefs.isName(it) }.map { Prefs.normalize(it) }.filter { it.length >= 8 }.toSet()
        val typedNames = entries.filter { Prefs.isName(it) }.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (targets.isEmpty() && typedNames.isEmpty()) {
            log("등록된 번호나 이름이 없어요.")
            finish(manual, "등록된 번호나 이름이 없어요")
            return
        }
        val contactNames = resolveNames()
        val names = typedNames + contactNames
        val contactPerm = checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        log("번호 ${targets.size}개, 직접 입력한 이름 ${typedNames.size}개, 연락처에서 찾은 이름 ${contactNames.size}개 (연락처 권한: ${if (contactPerm) "허용" else "없음"})")

        if (!manual) {
            toast("예약된 메시지 정리를 시작해요. 화면이 자동으로 움직여요")
            sleep(3000)
        }

        val launch = packageManager.getLaunchIntentForPackage(PKG)
        if (launch == null) {
            log("삼성 메시지 앱($PKG)을 찾지 못했어요.")
            finish(manual, "삼성 메시지 앱을 찾지 못했어요")
            return
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        startActivity(launch)

        if (waitFor(10000) { it.packageName?.toString() == PKG } == null) {
            log("메시지 앱 화면을 열지 못했어요. (화면이 잠겨 있거나 앱 실행이 막혔을 수 있어요)")
            finish(manual, "메시지 앱을 열지 못했어요")
            return
        }
        sleep(1500)

        // 대화 화면에 들어가 있으면 목록으로 나오기
        for (i in 0 until 3) {
            val r = rootInActiveWindow ?: break
            if (nodes(r).any { it.className?.toString()?.endsWith("EditText") == true }) {
                log("대화 화면이 열려 있어 뒤로 가기를 눌러요.")
                back()
            } else break
        }

        var moved = 0
        var failed = false
        for (round in 1..15) {
            scrollToTop()
            if (round == 1) rootInActiveWindow?.let { dumpScreen(it, targets, 8) }
            when (findAndTrash(targets, names)) {
                Res.NONE -> {
                    log("목록 ${lastPages}화면을 확인했지만 일치하는 대화가 없어요.")
                    break
                }
                Res.FAIL -> { failed = true; break }
                Res.DONE -> { moved++; sleep(1200) }
            }
        }
        val summary = "휴지통으로 보낸 대화 ${moved}개" + if (failed) " (중간에 실패, 실행 기록 확인)" else ""
        log("완료: $summary")
        finish(manual, summary)
    }

    private fun finish(manual: Boolean, summary: String) {
        toast(summary)
        if (manual) {
            Prefs.setShowLogFlag(applicationContext, true)
            main.post {
                try {
                    val i = Intent(this, MainActivity::class.java)
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    startActivity(i)
                } catch (_: Exception) {
                }
            }
        } else {
            performGlobalAction(GLOBAL_ACTION_HOME)
        }
    }

    // ───────── 화면 탐색 ─────────

    private fun findAndTrash(targets: Set<String>, names: Set<String>): Res {
        var lastSig: String? = null
        for (page in 0 until 40) {
            lastPages = page + 1
            val root = rootInActiveWindow ?: return Res.NONE
            if (root.packageName?.toString() != PKG) {
                log("메시지 앱 화면이 아니라서 중단했어요.")
                return Res.FAIL
            }
            val row = findRow(root, targets, names)
            if (row != null) return trashRow(row)

            val sig = signature(root)
            if (sig == lastSig) {
                log("화면이 더 바뀌지 않아 목록 끝으로 판단했어요.")
                return Res.NONE
            }
            lastSig = sig
            val sc = findScrollable(root)
            if (sc == null) {
                log("스크롤 가능한 목록을 찾지 못했어요.")
                return Res.NONE
            }
            if (!sc.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                log("아래로 스크롤 동작이 거부됐어요.")
            }
            sleep(700)
        }
        return Res.NONE
    }

    private fun trashRow(row: AccessibilityNodeInfo): Res {
        log("대상 대화를 찾았어요. 손가락으로 누르듯 길게 눌러 선택해요.")
        if (!touchLongPress(row)) {
            log("터치 길게 누르기를 하지 못해 기본 방식으로 시도해요.")
            if (!row.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
                log("길게 누르기에 실패했어요.")
                return Res.FAIL
            }
        }
        sleep(1000)

        // 선택 모드 확인: '1개 선택됨'이어야만 진행 (다른 대화가 같이 선택되면 중단)
        val sel = waitFor(4000) { r -> nodes(r).any { clean(it.text?.toString() ?: "").contains("선택됨") } }
        if (sel == null) {
            log("선택 모드(○개 선택됨)로 들어가지 못했어요.")
            for (r in roots()) dumpBottom(r)
            back()
            return Res.FAIL
        }
        val selText = nodes(sel).map { clean(it.text?.toString() ?: "") }.firstOrNull { it.contains("선택됨") } ?: ""
        if (!Regex("^1\\s*개").containsMatchIn(selText)) {
            log("선택된 항목이 1개가 아니에요. 안전을 위해 중단했어요.")
            back()
            return Res.FAIL
        }

        // 삭제 버튼: 화면 정보에서 먼저 찾고, 없으면 하단 메뉴 가운데 위치를 눌러 본다
        val bar = waitFor(3000) { findDeleteButton(it) != null }
        if (bar != null) {
            if (!click(findDeleteButton(bar)!!)) {
                log("'삭제' 버튼 누르기에 실패했어요.")
                back()
                return Res.FAIL
            }
        } else {
            log("화면 정보에 '삭제' 버튼이 없어요. 하단 메뉴 위치를 계산해서 눌러 볼게요.")
            if (!tapBottomMiddle()) {
                log("하단 메뉴가 나타나지 않았어요.")
                for (r in roots()) dumpBottom(r)
                back()
                return Res.FAIL
            }
        }

        val dlg = waitFor(4000) { r ->
            findByViewId(r, "android:id/button1") != null ||
                    (allText(r).any { it.contains("휴지통") } && findLabel(r, "취소") != null)
        }
        if (dlg == null) {
            log("확인 창이 뜨지 않았어요.")
            for (r in roots()) dumpBottom(r)
            back()
            return Res.FAIL
        }

        if (allText(dlg).none { it.contains("휴지통") }) {
            log("확인 창에 '휴지통' 안내가 없어요. 영구 삭제일 수 있어 안전을 위해 취소했어요.")
            findLabel(dlg, "취소")?.let { click(it) }
            sleep(500)
            back()
            return Res.FAIL
        }

        val ok = findConfirm(dlg)
        if (ok == null || !click(ok)) {
            log("확인 버튼을 누르지 못했어요.")
            findLabel(dlg, "취소")?.let { click(it) }
            sleep(500)
            back()
            return Res.FAIL
        }
        sleep(1500)
        log("대화 1개를 휴지통으로 보냈어요.")
        return Res.DONE
    }

    private fun scrollToTop() {
        var last: String? = null
        for (i in 0 until 30) {
            val root = rootInActiveWindow ?: return
            val sig = signature(root)
            if (sig == last) return
            last = sig
            val sc = findScrollable(root) ?: return
            sc.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            sleep(300)
        }
    }

    /** 보이지 않는 서식 문자(방향 표시 등)와 특수 공백을 제거 */
    private fun clean(s: String): String =
        s.filter { Character.getType(it) != Character.FORMAT.toInt() }.replace('\u00a0', ' ').trim()

    /** 번호/이름과 정확히 일치하는 제목을 가진 항목의 '길게 누를 수 있는 행'을 찾는다. (글자 또는 설명 첫 부분) */
    private fun findRow(root: AccessibilityNodeInfo, targets: Set<String>, names: Set<String>): AccessibilityNodeInfo? {
        for (n in nodes(root)) {
            val cand = ArrayList<String>()
            n.text?.toString()?.let { cand.add(clean(it)) }
            n.contentDescription?.toString()?.let { d ->
                cand.add(clean(d))
                cand.add(clean(d.split(',', '\n').first()))
            }
            if (cand.none { it.isNotEmpty() && titleMatches(it, targets, names) }) continue
            var p: AccessibilityNodeInfo? = n
            var depth = 0
            while (p != null && depth < 8) {
                if (p.isLongClickable) return p
                p = p.parent
                depth++
            }
        }
        return null
    }

    private fun titleMatches(t: String, targets: Set<String>, names: Set<String>): Boolean =
        (isNumberLike(t) && Prefs.normalize(t) in targets) || t in names

    private fun mask(s: String): String =
        s.take(36).map {
            when {
                it.isDigit() -> '#'
                it.isLetter() -> 'x'
                Character.getType(it) == Character.FORMAT.toInt() -> '~'
                it == '\u00a0' -> '_'
                else -> it
            }
        }.joinToString("")

    private val knownLabels = setOf("알림", "삭제", "더보기", "휴지통", "읽음", "고정", "차단", "이동", "취소", "전체", "검색")

    private fun safeShow(t: String): String {
        val c = clean(t)
        return if (c in knownLabels) c else mask(t)
    }

    private fun isRowId(id: String) =
        id.contains("card_view_list_item") || id.contains("list_divider") ||
                id.contains("list_avatar") || id.contains("list_content")

    /** 화면 아래쪽 영역(하단 메뉴 등)과 id 목록을 기록. 목록 행은 제외하고, 알려진 메뉴 글자 외에는 가려서 남김 */
    private fun dumpBottom(root: AccessibilityNodeInfo) {
        if (root.packageName?.toString() == "com.android.systemui") {
            log("창 com.android.systemui (생략)")
            return
        }
        val h = resources.displayMetrics.heightPixels
        val all = nodes(root)
        val ids = all.mapNotNull { it.viewIdResourceName }
            .map { it.substringAfter("id/") }
            .filter { !isRowId(it) }
            .distinct().take(45)
        log("창 ${root.packageName} / 노드 ${all.size}개 / id: ${ids.joinToString(", ").ifEmpty { "(없음)" }}")
        var shown = 0
        for (n in all) {
            val id = (n.viewIdResourceName ?: "").substringAfter("id/")
            if (isRowId(id)) continue
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.top < h * 0.75 || r.height() > h * 0.30) continue
            val t = n.text?.toString() ?: ""
            val d = n.contentDescription?.toString() ?: ""
            val cls = (n.className?.toString() ?: "").substringAfterLast('.')
            val flags = (if (n.isClickable) "C" else "-") + (if (n.isLongClickable) "L" else "-") + (if (n.isVisibleToUser) "V" else "-")
            log("하단 $cls $flags id=$id [${safeShow(t)}] (${safeShow(d)}) y=${r.top}~${r.bottom}")
            shown++
            if (shown >= 30) break
        }
        log("하단 영역 요소 ${shown}개 (화면 높이 $h)")
    }

    // ───────── 터치 / 화면 점검 ─────────

    /** 화면의 한 지점을 실제 손가락처럼 누른다 (durationMs 동안) */
    private fun gesture(x: Float, y: Float, durationMs: Long): Boolean {
        val path = Path()
        path.moveTo(x, y)
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val latch = CountDownLatch(1)
        var done = false
        val cb = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                done = true
                latch.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                latch.countDown()
            }
        }
        if (!dispatchGesture(g, cb, main)) return false
        latch.await(durationMs + 3000, TimeUnit.MILLISECONDS)
        return done
    }

    /** 대화 행의 가운데(아바타를 피해 오른쪽)를 손가락으로 길게 누른다 */
    private fun touchLongPress(row: AccessibilityNodeInfo): Boolean {
        try {
            row.refresh()
            row.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
            sleep(700)
            row.refresh()
        } catch (_: Exception) {
        }
        val r = Rect()
        row.getBoundsInScreen(r)
        if (r.width() <= 0 || r.height() <= 0) return false
        val x = r.left + r.width() * 0.6f
        val y = r.top + r.height() / 2f
        log("길게 누를 위치: ($x, $y)")
        return gesture(x, y, 900)
    }

    private fun navTop(): Int {
        for (root in roots()) {
            for (n in nodes(root)) {
                if ((n.viewIdResourceName ?: "").endsWith("navigation_bar_frame")) {
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    if (r.top > 0) return r.top
                }
            }
        }
        return (resources.displayMetrics.heightPixels * 0.94f).toInt()
    }

    /** 하단 메뉴가 떠 있으면(목록 아래쪽이 줄어든 경우) 가운데 항목(삭제)을 눌러 본다. 눌렀으면 true */
    private fun tapBottomMiddle(): Boolean {
        val navTop = navTop()
        var listBottom = 0
        for (root in roots()) {
            if (root.packageName?.toString() != PKG) continue
            for (n in nodes(root)) {
                val id = n.viewIdResourceName ?: ""
                if (!id.endsWith("card_view_list_item") || !n.isVisibleToUser) continue
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.height() > 0 && r.bottom > listBottom) listBottom = r.bottom
            }
        }
        val barH = navTop - listBottom
        log("목록 아래 끝 $listBottom / 내비게이션 바 위 $navTop / 하단 메뉴 높이 추정 $barH")
        if (listBottom <= 0 || barH < 100) return false
        val x = resources.displayMetrics.widthPixels / 2f
        val y = (listBottom + navTop) / 2f
        log("하단 메뉴 가운데를 눌러요: ($x, $y)")
        return gesture(x, y, 80)
    }

    /** 사용자가 직접 메시지 앱에서 대화를 선택해 둔 상태를 점검하기 위한 도구 */
    fun inspectLater(delayMs: Long) {
        thread {
            try {
                log("──── 화면 점검 예약 (${delayMs / 1000}초 뒤) ────")
                sleep(delayMs)
                log("──── 화면 점검 실행 ────")
                for (r in roots()) dumpBottom(r)
                toast("화면 점검이 끝났어요. 앱의 실행 기록을 확인하세요")
            } catch (e: Exception) {
                log("점검 오류: ${e.javaClass.simpleName} ${e.message}")
            }
        }
    }

    private var dumpLines = 0
    private var dumpMax = 20

    /** 화면 구조 점검용 기록 (숫자는 #, 글자는 x, 보이지 않는 서식 문자는 ~ 로 가려서 남김) */
    private fun dumpScreen(root: AccessibilityNodeInfo, targets: Set<String>, max: Int = 20) {
        val all = nodes(root)
        log("화면 점검: 노드 ${all.size}개 / 글자 ${all.count { !it.text.isNullOrEmpty() }}개 / 설명 ${all.count { !it.contentDescription.isNullOrEmpty() }}개 / 스크롤 ${all.count { it.isScrollable }}개")
        val numLike = all.mapNotNull { it.text?.toString() }.map { clean(it) }.filter { isNumberLike(it) }
        val tails = targets.map { it.takeLast(4) }.toSet()
        val exact = numLike.count { Prefs.normalize(it) in targets }
        val tailSame = numLike.count { Prefs.normalize(it).takeLast(4) in tails }
        log("번호형 글자 ${numLike.size}개 / 대상과 일치 ${exact}개 / 끝 4자리만 같은 항목 ${tailSame}개")
        dumpLines = 0
        dumpMax = max
        dumpTree(root, 0)
    }

    private fun dumpTree(n: AccessibilityNodeInfo, depth: Int) {
        if (dumpLines >= dumpMax || depth > 40) return
        val t = n.text?.toString() ?: ""
        val d = n.contentDescription?.toString() ?: ""
        if (t.isNotEmpty() || d.isNotEmpty() || n.isLongClickable) {
            val cls = (n.className?.toString() ?: "").substringAfterLast('.')
            val flags = (if (n.isClickable) "C" else "-") + (if (n.isLongClickable) "L" else "-")
            log("d$depth $cls $flags [${mask(t)}] (${mask(d)})")
            dumpLines++
        }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            dumpTree(c, depth + 1)
        }
    }

    /** 글자가 없고 숫자가 8개 이상이면 번호로 본다 (하이픈, 공백, 보이지 않는 문자 등 서식은 무시) */
    private fun isNumberLike(t: String) = t.none { it.isLetter() } && t.count { it.isDigit() } >= 8

    private fun resolveNames(): Set<String> {
        val out = mutableSetOf<String>()
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return out
        for (num in Prefs.numbers(applicationContext).filter { !Prefs.isName(it) }) {
            try {
                val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(num))
                contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
                    while (c.moveToNext()) c.getString(0)?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
                }
            } catch (_: Exception) {
            }
        }
        return out
    }

    // ───────── 도우미 ─────────

    private fun nodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        while (q.isNotEmpty()) {
            val n = q.removeFirst()
            out.add(n)
            for (i in 0 until n.childCount) n.getChild(i)?.let { q.add(it) }
        }
        return out
    }

    private fun allText(root: AccessibilityNodeInfo): List<String> =
        nodes(root).mapNotNull { it.text?.toString() }

    private fun signature(root: AccessibilityNodeInfo): String =
        allText(root).joinToString("|").hashCode().toString()

    private fun findScrollable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val list = nodes(root).filter { it.isScrollable && it.childCount > 0 }
        return list.firstOrNull {
            val c = it.className?.toString() ?: ""
            c.contains("RecyclerView") || c.contains("ListView")
        } ?: list.firstOrNull()
    }

    private fun findLabel(root: AccessibilityNodeInfo, label: String): AccessibilityNodeInfo? =
        nodes(root).firstOrNull {
            clean(it.text?.toString() ?: "") == label || clean(it.contentDescription?.toString() ?: "") == label
        }

    /** 선택 모드의 '삭제' 버튼: 정확히 '삭제' → '휴지통' 포함 → '삭제' 포함(짧은 글자) 순으로 찾는다 */
    private fun findDeleteButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val all = nodes(root)
        fun lab(n: AccessibilityNodeInfo): String =
            clean(n.text?.toString() ?: "").ifEmpty { clean(n.contentDescription?.toString() ?: "") }
        all.firstOrNull { lab(it) == "삭제" }?.let { return it }
        all.firstOrNull { (it.viewIdResourceName ?: "").contains("delete", ignoreCase = true) }?.let { return it }
        all.firstOrNull { lab(it).contains("휴지통") }?.let { return it }
        return all.firstOrNull {
            val l = lab(it)
            l.contains("삭제") && !l.contains("모두") && l.length <= 12
        }
    }

    private fun findByViewId(root: AccessibilityNodeInfo, id: String): AccessibilityNodeInfo? =
        root.findAccessibilityNodeInfosByViewId(id).firstOrNull()

    private fun findConfirm(dlg: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val all = nodes(dlg)
        all.firstOrNull { n ->
            val t = n.text?.toString() ?: ""
            n.isClickable && (t.contains("휴지통") || t.contains("이동"))
        }?.let { return it }
        findByViewId(dlg, "android:id/button1")?.let { return it }
        return all.firstOrNull { n ->
            val t = n.text?.toString()?.trim()
            n.isClickable && (t == "삭제" || t == "확인")
        }
    }

    private fun click(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        var depth = 0
        while (n != null && depth < 6) {
            if (n.isClickable) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            n = n.parent
            depth++
        }
        return false
    }

    private fun back() {
        performGlobalAction(GLOBAL_ACTION_BACK)
        sleep(600)
    }

    /** 현재 활성 창 + 화면에 떠 있는 모든 창(팝업, 하단 시트 등)의 루트 */
    private fun roots(): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { out.add(it) }
        try {
            for (w in windows) {
                w.root?.let { r -> if (out.none { it == r }) out.add(r) }
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun waitFor(timeoutMs: Long, cond: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val r = roots().firstOrNull { cond(it) }
            if (r != null) return r
            sleep(300)
        }
        return null
    }

    private fun sleep(ms: Long) = Thread.sleep(ms)

    private fun log(msg: String) = Prefs.appendLog(applicationContext, msg)

    private fun toast(msg: String) {
        main.post { Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show() }
    }
}
