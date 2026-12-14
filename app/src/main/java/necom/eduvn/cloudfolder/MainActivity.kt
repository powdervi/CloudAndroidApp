package necom.eduvn.cloudfolder

import android.os.Bundle
import necom.eduvn.cloudfolder.security.*
import android.os.SystemClock
import android.widget.Button
import android.view.WindowManager
import kotlinx.coroutines.delay
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import androidx.navigation.NavController
import androidx.navigation.NavGraph
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.ui.NavigationUI
import androidx.navigation.ui.setupWithNavController
import dagger.hilt.android.AndroidEntryPoint
import necom.eduvn.cloudfolder.data.CloudRepository
import necom.eduvn.cloudfolder.databinding.ActivityMainBinding
import necom.eduvn.cloudfolder.ui.common.AppChrome
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : AppCompatActivity(), AppChrome {
    private lateinit var binding: ActivityMainBinding
    private lateinit var navController: NavController

    @Inject lateinit var repo: CloudRepository

    // Thanh tab chỉ hiện ở màn hình thuộc 4 tab (và 2 màn hình thư mục); ẩn khi đang chọn nhiều
    // hoặc khi bàn phím mở.
    private var onTabDestination = false
    private var suppressed = false
    private var imeVisible = false

    override fun onCreate(savedInstanceState: Bundle?) {
        // Màn hình khởi động chuẩn Android 12 (SplashScreen API); phải gọi trước super.onCreate.
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(null)
        if (!trusted(true)) {
            finish()
            return
        }
        lifecycleScope.launch {
            while (true) {
                purgePreviews(false)
                delay(60_000)
            }
        }
        if (lockEnabled()) showGate() else showApp()
    }

    private var stopped: Long? = null
    private fun lockEnabled() = repo.currentUserId()?.let {
        securityPrefs().getBoolean("lock.$it", false)
    } == true

    // Transitions can overlap. Release the window only after the last sensitive view is gone.
    private var secureViews = 0
    private var ownsSecureFlag = false

    fun protectUntilDestroyed(owner: androidx.lifecycle.LifecycleOwner) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        if (secureViews++ == 0) {
            ownsSecureFlag = window.attributes.flags and flag == 0
            if (ownsSecureFlag) window.addFlags(flag)
        }
        owner.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                if (--secureViews == 0 && ownsSecureFlag) window.clearFlags(flag)
            }
        })
    }

    private fun showGate() {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val wasSecure = window.attributes.flags and flag != 0
        window.addFlags(flag)
        purgePreviews(true)
        val uid = repo.currentUserId()
        val button = Button(this).apply {
            text = "Mở khóa CloudFolder"
            setOnClickListener {
                authenticate("Mở khóa CloudFolder") {
                    if (uid == repo.currentUserId() && !::binding.isInitialized) {
                        if (!wasSecure) window.clearFlags(flag)
                        showApp()
                    }
                    else recreate()
                }
            }
        }
        setContentView(button)
        button.post { if (!isFinishing) button.performClick() }
    }

    override fun onStop() {
        stopped = SystemClock.elapsedRealtime()
        if (::binding.isInitialized && lockEnabled()) binding.root.visibility = View.INVISIBLE
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        if (!trusted()) {
            finish()
            return
        }
        val since = stopped
        stopped = null
        if (::binding.isInitialized) {
            if (since != null && SystemClock.elapsedRealtime() - since >= 60_000 && lockEnabled()) {
                purgePreviews(true)
                recreate()
                return
            }
            binding.root.visibility = View.VISIBLE
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        supportFragmentManager.fragments.filterIsInstance<NavHostFragment>().firstOrNull()
            ?.childFragmentManager?.primaryNavigationFragment?.let { (it as? SecurityFragment)?.touch() }
    }

    private fun showApp() {
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val navHost = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        navController = navHost.navController
        // Graph đặt trong code để chọn điểm bắt đầu theo trạng thái đăng nhập. Khi Activity được tạo lại,
        // NavController tự khôi phục back stack đã lưu sau lời gọi này.
        navController.graph = buildGraph(loggedIn = repo.currentUserId() != null)

        // Mỗi tab là một graph lồng: NavigationUI tự lưu/khôi phục back stack riêng khi đổi tab.
        binding.bottomNav.setupWithNavController(navController)
        // Back stack khôi phục của tab có thể kết thúc ở màn hình nằm ở graph gốc (thư mục, chi tiết tệp);
        // khi đó NavigationUI vẫn điều hướng đúng nhưng trả về false nên thanh tab không đánh dấu tab vừa bấm
        // (vẫn sáng tab cũ, bấm lại tab cũng không quay về đầu tab). Luôn coi là đã chọn.
        binding.bottomNav.setOnItemSelectedListener { item ->
            NavigationUI.onNavDestinationSelected(item, navController)
            true
        }
        // Bấm lại tab đang mở: quay về màn hình đầu của tab (ví dụ từ thư mục con về "Tệp của tôi").
        binding.bottomNav.setOnItemReselectedListener { item ->
            val start = (navController.graph.findNode(item.itemId) as? NavGraph)?.startDestinationId
                ?: return@setOnItemReselectedListener
            if (!navController.popBackStack(start, false)) navController.navigate(item.itemId)
        }
        navController.addOnDestinationChangedListener { _, destination, _ ->
            onTabDestination = destination.parent?.id in TAB_GRAPHS || destination.id in TAB_EXTRA_DESTINATIONS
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

        // Phiên đăng nhập hết hạn (server từ chối refresh token) trong lúc đang ở màn hình chính:
        // dọn dữ liệu cục bộ và quay về màn hình đăng nhập.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    repo.needsLogin.collect {
                        if (it) Snackbar.make(binding.root, "Không xác định được kết quả làm mới phiên. Cần đăng nhập lại.", Snackbar.LENGTH_INDEFINITE)
                            .setAction("Đăng xuất") { repo.logout() }.show()
                    }
                }
                repo.sessionExpired.collect { expired ->
                    if (expired && navController.currentDestination?.id != R.id.authFragment) {

                        openAuth()
                        Snackbar.make(binding.root, "Phiên đăng nhập đã kết thúc, vui lòng đăng nhập lại.", Snackbar.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun buildGraph(loggedIn: Boolean): NavGraph =
        navController.navInflater.inflate(R.navigation.nav_graph).apply {
            setStartDestination(if (loggedIn) R.id.home_graph else R.id.authFragment)
        }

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

    // Đặt lại graph (xóa sạch back stack của mọi tab) với điểm bắt đầu mới.
    override fun openMain() {
        if (lockEnabled()) {
            recreate()
            return
        }
        navController.graph = buildGraph(loggedIn = true)
        binding.bottomNav.menu.findItem(R.id.home_graph)?.isChecked = true
    }

    override fun openAuth() {
        if (navController.currentDestination?.id == R.id.authFragment) return
        navController.graph = buildGraph(loggedIn = false)
    }

    override fun selectTab(graphId: Int) {
        binding.bottomNav.selectedItemId = graphId
    }

    override fun openFolder(folderId: String, folderName: String) {
        if (binding.bottomNav.selectedItemId != R.id.files_graph) binding.bottomNav.selectedItemId = R.id.files_graph
        navController.navigate(R.id.action_global_folder, androidx.core.os.bundleOf("folderId" to folderId, "folderName" to folderName))
    }

    override fun onSupportNavigateUp(): Boolean = navController.navigateUp() || super.onSupportNavigateUp()

    private companion object {
        val TAB_GRAPHS = setOf(R.id.home_graph, R.id.files_graph, R.id.shared_graph, R.id.profile_graph)
        // Màn hình thư mục nằm ở graph gốc (mở được từ mọi tab) nhưng vẫn giữ thanh tab.
        val TAB_EXTRA_DESTINATIONS = setOf(R.id.folderDetailFragment, R.id.sharedFolderFragment)
    }
}
