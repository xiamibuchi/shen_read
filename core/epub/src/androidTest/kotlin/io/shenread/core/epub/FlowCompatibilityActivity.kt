package io.shenread.core.epub

import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentActivity
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings

/** Isolated test Activity; exercises production adapters without the application database. */
internal object FlowCompatibilityState {
    lateinit var session: ReadiumSession
    var current: FlowCompatibilityActivity? = null
    var location: EpubLocation? = null
    var lookup: String? = null
    var edit: EpubLocation? = null
    var taps = 0
    var settings = ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.SCROLL)
}

class FlowCompatibilityActivity : FragmentActivity() {
    internal lateinit var flow: EpubFlowFragment
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportFragmentManager.fragments.forEach { supportFragmentManager.beginTransaction().remove(it).commitNow() }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(this).apply {
            id = View.generateViewId()
            setBackgroundColor(0xfff5f0e6.toInt())
        }
        setContentView(root)
        flow = EpubFlowFragment()
        supportFragmentManager.beginTransaction().add(root.id, flow).commitNow()
        bind()
        FlowCompatibilityState.current = this
    }
    override fun onStart() {
        super.onStart()
        bind()
    }
    internal fun bind() {
        FlowCompatibilityState.session.nativeBackground = true
        FlowCompatibilityState.session.onCenterTap = { FlowCompatibilityState.taps++ }
        flow.bind(
            FlowCompatibilityState.session,
            FlowCompatibilityState.location,
            FlowCompatibilityState.settings,
            EpubAppearanceResources(),
            { FlowCompatibilityState.location = it },
            { FlowCompatibilityState.lookup = it },
            { FlowCompatibilityState.edit = it },
            false,
        )
    }
    override fun onDestroy() {
        if (FlowCompatibilityState.current === this) FlowCompatibilityState.current = null
        super.onDestroy()
    }
}
