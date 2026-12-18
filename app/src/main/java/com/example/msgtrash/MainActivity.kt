package com.example.msgtrash

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*

class MainActivity : Activity() {

    private lateinit var toggle: Button
    private lateinit var status: TextView
    private lateinit var a11yStatus: TextView
    private lateinit var countView: TextView
    private lateinit var showBtn: Button
    private lateinit var hint: TextView
    private lateinit var numbersBox: LinearLayout
    private var shown = false // 번호 목록은 기본적으로 숨김

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 60, 40, 40)
        }
        scroll.addView(root)

        // ── 번호 추가 ──
        val input = EditText(this).apply {
            hint = "전화번호 또는 메시지 목록에 보이는 이름"
            inputType = InputType.TYPE_CLASS_PHONE
        }
        val add = Button(this).apply { text = "번호 추가" }

        // ── 시간 입력 (숫자 입력만) ──
        val hourInput = EditText(this).apply {
            hint = "시 (0~23)"
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(2))
            gravity = Gravity.CENTER
            setText("%02d".format(Prefs.hour(this@MainActivity)))
        }
        val minuteInput = EditText(this).apply {
            hint = "분 (0~59)"
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(2))
            gravity = Gravity.CENTER
            setText("%02d".format(Prefs.minute(this@MainActivity)))
        }
        val colon = TextView(this).apply {
            text = " : "
            textSize = 22f
            gravity = Gravity.CENTER
        }
        val timeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 24, 0, 0)
            addView(hourInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(colon)
            addView(minuteInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        val setTime = Button(this).apply { text = "시간 설정" }

        // ── 자동 실행 켜기/끄기, 지금 정리 ──
        toggle = Button(this)
        status = TextView(this).apply { gravity = Gravity.CENTER; setPadding(0, 16, 0, 4) }
        a11yStatus = TextView(this).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, 8) }
        val cleanNow = Button(this).apply {
            text = "지금 한 번 정리"
            textSize = 22f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val a11yBtn = Button(this).apply { text = "접근성 설정" }
        val logBtn = Button(this).apply { text = "실행 기록" }
        val inspectBtn = Button(this).apply { text = "화면 점검 (20초 뒤)" }
        val toolRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(a11yBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(logBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

        // ── 번호 목록 (기본 숨김) ──
        countView = TextView(this).apply { gravity = Gravity.CENTER; setPadding(0, 16, 0, 0) }
        showBtn = Button(this).apply { text = "번호 보이기" }
        hint = TextView(this).apply {
            text = "목록의 번호를 길게 누르면 제거돼요."
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        numbersBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        add.setOnClickListener {
            val n = input.text.toString().trim()
            if (n.isEmpty() || (!Prefs.isName(n) && Prefs.normalize(n).length < 8)) {
                toast("번호(8자리 이상) 또는 이름을 입력해 주세요"); return@setOnClickListener
            }
            val s = Prefs.numbers(this)
            s.add(n)
            Prefs.saveNumbers(this, s)
            renderNumbers()
            input.text.clear()
        }

        setTime.setOnClickListener {
            val h = hourInput.text.toString().toIntOrNull()
            val m = minuteInput.text.toString().toIntOrNull()
            if (h == null || m == null || h !in 0..23 || m !in 0..59) {
                toast("시는 0~23, 분은 0~59로 입력해 주세요"); return@setOnClickListener
            }
            Prefs.setTime(this, h, m)
            hourInput.setText("%02d".format(h))
            minuteInput.setText("%02d".format(m))
            if (Prefs.enabled(this)) Scheduler.schedule(this)
            updateStatus()
            toast("매일 %02d:%02d 로 설정했어요".format(h, m))
        }

        showBtn.setOnClickListener {
            shown = !shown
            applyListVisibility()
        }

        toggle.setOnClickListener {
            if (Prefs.enabled(this)) {
                Prefs.setEnabled(this, false)
                Prefs.setPending(this, false)
                Scheduler.cancel(this)
            } else {
                if (!isServiceEnabled()) {
                    toast("접근성 서비스를 먼저 켜 주세요")
                    openAccessibilitySettings()
                    return@setOnClickListener
                }
                Prefs.setEnabled(this, true)
                Scheduler.schedule(this)
            }
            updateStatus()
        }

        cleanNow.setOnClickListener {
            if (!isServiceEnabled() || MsgService.instance == null) {
                toast("접근성 서비스를 먼저 켜 주세요")
                openAccessibilitySettings()
                return@setOnClickListener
            }
            if (Prefs.numbers(this).isEmpty()) {
                toast("번호를 먼저 등록해 주세요"); return@setOnClickListener
            }
            if (!Prefs.askedContacts(this) &&
                checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED
            ) {
                Prefs.setAskedContacts(this, true)
                requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 101)
                toast("연락처에 저장된 번호는 이름으로 찾아요. 허용 후 다시 눌러 주세요")
                return@setOnClickListener
            }
            MsgService.instance?.startJob(true)
        }

        a11yBtn.setOnClickListener { openAccessibilitySettings() }
        logBtn.setOnClickListener { showLog() }
        inspectBtn.setOnClickListener {
            if (MsgService.instance == null) {
                toast("접근성 서비스를 먼저 켜 주세요")
                openAccessibilitySettings()
                return@setOnClickListener
            }
            toast("20초 안에 삼성 메시지 앱으로 가서 대화 하나를 손가락으로 길게 눌러 선택해 주세요")
            MsgService.instance?.inspectLater(20000)
        }

        root.addView(input)
        root.addView(add)
        root.addView(timeRow)
        root.addView(setTime)
        root.addView(toggle)
        root.addView(status)
        root.addView(a11yStatus)
        root.addView(cleanNow, LinearLayout.LayoutParams(-1, dp(90)).apply {
            topMargin = dp(8); bottomMargin = dp(8)
        })
        root.addView(toolRow)
        root.addView(inspectBtn)
        root.addView(countView)
        root.addView(showBtn)
        root.addView(hint)
        root.addView(numbersBox)
        setContentView(scroll)

        renderNumbers()
        applyListVisibility()
        updateStatus()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        if (Prefs.showLogFlag(this)) {
            Prefs.setShowLogFlag(this, false)
            showLog()
        }
    }

    private fun renderNumbers() {
        numbersBox.removeAllViews()
        val list = Prefs.numbers(this).sorted()
        for (n in list) {
            numbersBox.addView(TextView(this).apply {
                text = n
                textSize = 18f
                setPadding(8, 20, 8, 20)
                setOnLongClickListener {
                    val s = Prefs.numbers(this@MainActivity)
                    s.remove(n)
                    Prefs.saveNumbers(this@MainActivity, s)
                    renderNumbers()
                    true
                }
            })
        }
        countView.text = "등록된 번호: ${list.size}개"
    }

    private fun applyListVisibility() {
        val v = if (shown) View.VISIBLE else View.GONE
        numbersBox.visibility = v
        hint.visibility = v
        showBtn.text = if (shown) "번호 숨기기" else "번호 보이기"
    }

    private fun updateStatus() {
        val on = Prefs.enabled(this)
        toggle.text = if (on) "자동 정리 끄기" else "자동 정리 켜기"
        status.text = if (on)
            "켜짐 · 매일 %02d:%02d (폰이 잠겨 있으면 잠금 해제 때 실행)".format(Prefs.hour(this), Prefs.minute(this))
        else "꺼짐"
        val svc = if (isServiceEnabled()) "접근성 서비스: 켜짐" else "접근성 서비스: 꺼짐 (켜야 동작해요)"
        val cp = if (checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) "허용" else "없음"
        a11yStatus.text = "$svc · 연락처 권한: $cp"
    }

    private fun isServiceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        return enabled.contains("$packageName/")
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: Exception) {
            toast("설정 → 접근성에서 '메시지 휴지통 정리'를 켜 주세요")
        }
    }

    private fun showLog() {
        val log = Prefs.log(this).ifEmpty { "(아직 기록이 없어요)" }
        AlertDialog.Builder(this)
            .setTitle("실행 기록")
            .setMessage(log)
            .setPositiveButton("닫기", null)
            .setNegativeButton("기록 지우기") { _, _ -> Prefs.clearLog(this) }
            .setNeutralButton("복사") { _, _ ->
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("log", log))
                toast("기록을 복사했어요")
            }
            .show()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
