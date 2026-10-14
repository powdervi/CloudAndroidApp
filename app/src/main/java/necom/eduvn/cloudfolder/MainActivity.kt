package necom.eduvn.cloudfolder

import android.os.Bundle
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.navigation.NavController
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.ui.setupWithNavController
import dagger.hilt.android.AndroidEntryPoint
import necom.eduvn.cloudfolder.databinding.ActivityMainBinding
import necom.eduvn.cloudfolder.ui.common.AppChrome

@AndroidEntryPoint
class MainActivity : AppCompatActivity(), AppChrome {
    private lateinit var binding: ActivityMainBinding
    private lateinit var navController: NavController

    // Thanh tab chỉ hiện ở màn hình thuộc 4 tab; ẩn khi đang chọn nhiều hoặc khi bàn phím mở.
    private var onTabDestination = false
    private var suppressed = false
    private var imeVisible = false

    override fun onCreate(savedInstanceState: Bundle?) {
        // Màn hình khởi động chuẩn Android 12 (SplashScreen API); phải gọi trước super.onCreate.
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val navHost = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        navController = navHost.navController
        // Mỗi tab là một graph lồng: NavigationUI tự lưu/khôi phục back stack riêng khi đổi tab.
        binding.bottomNav.setupWithNavController(navController)
        // Bấm lại tab đang mở: quay về màn hình đầu của tab (ví dụ từ thư mục con về "Tệp của tôi").
        binding.bottomNav.setOnItemReselectedListener { item ->
            navController.popBackStack(startDestinationOf(item.itemId) ?: return@setOnItemReselectedListener, false)
        }
        navController.addOnDestinationChangedListener { _, destination, _ ->
            onTabDestination = destination.parent?.id in TAB_GRAPHS
            suppressed = false
            updateBottomNav()
        }

        // Tràn viền: tự đệm phần nội dung tránh status bar / thanh điều hướng / bàn phím.
        ViewCompat.setOnApplyWindowInsetsListener(binding.mainContainer) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            view.updatePadding(left = bars.left, top = bars.top, right = bars.right)
            binding.bottomNav.updatePadding(bottom = bars.bottom)
            val navVisible = shouldShowBottomNav()
            binding.navHostFragment.updatePadding(bottom = if (navVisible) 0 else maxOf(bars.bottom, ime.bottom))
            binding.bottomNav.isVisible = navVisible
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun startDestinationOf(graphId: Int): Int? =
        (navController.graph.findNode(graphId) as? androidx.navigation.NavGraph)?.startDestinationId

    private fun shouldShowBottomNav() = onTabDestination && !suppressed && !imeVisible

    private fun updateBottomNav() {
        binding.bottomNav.isVisible = shouldShowBottomNav()
        ViewCompat.requestApplyInsets(binding.mainContainer)
    }

    override fun setBottomNavSuppressed(suppressed: Boolean) {
        if (this.suppressed == suppressed) return
        this.suppressed = suppressed
        updateBottomNav()
    }

    override fun snackbarAnchor(): View? = binding.bottomNav.takeIf { it.isVisible }

    override fun onSupportNavigateUp(): Boolean = navController.navigateUp() || super.onSupportNavigateUp()

    private companion object {
        val TAB_GRAPHS = setOf(R.id.home_graph, R.id.files_graph, R.id.shared_graph, R.id.profile_graph)
    }
}
