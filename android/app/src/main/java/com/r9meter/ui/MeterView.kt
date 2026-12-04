package com.r9meter.ui

import android.content.Context
import android.view.View

/**
 * 모든 미터의 기반. 렌더 루프가 매 화면 프레임마다 needsRedraw()를 물어보고,
 * true일 때만 invalidate() 합니다 (바뀐 게 없는 패널은 다시 그리지 않음 → 저사양 최적화).
 */
abstract class MeterView(ctx: Context) : View(ctx) {
    protected val d = resources.displayMetrics.density
    private var lastPrefs = -1
    private var lastW = 0
    private var lastH = 0
    private var lastClass = -1

    /** 화면 프레임 간격(초). 렌더 루프가 넣어줌 */
    var frameDt = 1f / 60f

    abstract fun needsRedraw(): Boolean

    /** 표시 설정/크기 변경 여부 (하위 클래스에서 같이 사용) */
    protected fun layoutOrPrefsChanged(): Boolean {
        val changed = Prefs.version != lastPrefs || width != lastW || height != lastH || sizeClass != lastClass
        lastPrefs = Prefs.version; lastW = width; lastH = height; lastClass = sizeClass
        return changed
    }

    /**
     * 패널 크기 단계 (PanelFrame이 정함): 작음 = 데이터만, 중간 = 톱니, 큼(최대화 포함) = 퀵 설정 버튼까지.
     * 바뀌면 다시 그림.
     */
    var sizeClass = MEDIUM
        set(v) { if (field != v) { field = v; invalidate() } }
    protected val isSmall get() = sizeClass == SMALL
    protected val isLarge get() = sizeClass == LARGE

    companion object {
        const val SMALL = 0
        const val MEDIUM = 1
        const val LARGE = 2
    }

    /** 패널 ⚙ 버튼이 누르면 호출 */
    open fun showOptions() {}
    open val title: String = ""
}
