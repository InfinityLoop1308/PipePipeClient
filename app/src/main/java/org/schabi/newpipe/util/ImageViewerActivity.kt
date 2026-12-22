package org.schabi.newpipe.util

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.view.animation.DecelerateInterpolator
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.ActivityImageViewerBinding
import org.schabi.newpipe.databinding.ItemImageViewerBinding
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.util.external_communication.ShareUtils
import java.io.IOException
import java.nio.ByteBuffer


class ImageViewerActivity : AppCompatActivity() {

    companion object {
        private const val KEY_IMAGE_URLS = "urls"
        private const val KEY_SELECTED = "selected"

        @JvmStatic
        fun intent(context: Context, urls: Collection<String>, selected: Int = -1): Intent =
            Intent(context, ImageViewerActivity::class.java).apply {
                putExtra(KEY_IMAGE_URLS, ArrayList(urls))
                if (selected > -1) putExtra(KEY_SELECTED, selected)
            }

        @JvmStatic
        fun intent(context: Context, pictures: Collection<Image>): Intent =
            intent(context, pictures.map { it.url }, 0)
    }

    private lateinit var binding: ActivityImageViewerBinding

    private var urls: List<String> = emptyList()
    private val selectedPage = MutableStateFlow(-1)
    private val current get() = selectedPage.value

    private lateinit var fadeOutAnim: Animation
    private lateinit var fadeInAnim: Animation

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdgeStyle()

        binding = ActivityImageViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        urls = intent.getStringArrayListExtra(KEY_IMAGE_URLS).orEmpty().map { it.replace("http://", "https://") }
        selectedPage.value = savedInstanceState?.getInt(KEY_SELECTED)
            ?: intent.getIntExtra(KEY_SELECTED, urls.lastIndex)


        fadeInAnim = AlphaAnimation(0F, 1F).apply {
            interpolator = DecelerateInterpolator()
            duration = 400
        }

        fadeOutAnim = AlphaAnimation(1F, 0F).apply {
            interpolator = AccelerateInterpolator()
            duration = 400
        }

        setupViewPager()
        setupWindowsInsets()
        setupButtons()
        setupTvFocus()

        // Initial load
        binding.viewPager.setCurrentItem(current, false)
        updateCountIndicator(current)
    }

    @Suppress("DEPRECATION")
    private fun enableEdgeToEdgeStyle() {
        WindowCompat.setDecorFitsSystemWindows(window!!, false)

        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        window.addFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
        window.addFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)

        WindowCompat.getInsetsController(window!!, window.decorView)?.apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    private fun setupWindowsInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            val marginSmall = resources.getDimensionPixelSize(R.dimen.margin_small)
            val marginNormal = resources.getDimensionPixelSize(R.dimen.margin_normal)
            binding.buttonClose.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                topMargin = insets.top + marginSmall
                rightMargin = insets.right + marginSmall
            }
            binding.countIndicator.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = insets.bottom + marginNormal
                leftMargin = insets.left + marginNormal
            }
            binding.actions.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = insets.bottom + marginSmall
                rightMargin = insets.right + marginSmall
            }
            windowInsets
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_SELECTED, current)
    }

    private inner class ImageAdapter : RecyclerView.Adapter<ImageHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            ImageHolder(ItemImageViewerBinding.inflate(layoutInflater, parent, false))

        override fun onBindViewHolder(holder: ImageHolder, position: Int) = holder.bind(position)

        override fun onViewRecycled(holder: ImageHolder) = holder.clear()

        override fun getItemCount() = urls.size
    }

    private inner class ImageHolder(private val views: ItemImageViewerBinding) :
        RecyclerView.ViewHolder(views.root) {
        private var loadJob: Job? = null

        fun clear() {
            loadJob?.cancel()
            views.photoView.setImageDrawable(null)
            views.loadTip.setOnClickListener(null)
        }

        fun bind(position: Int) {
            clear()
            views.photoView.visibility = View.INVISIBLE
            views.loadProgress.visibility = View.VISIBLE
            views.loadText.visibility = View.GONE
            views.loadTip.visibility = View.VISIBLE

            loadJob = lifecycleScope.launch {
                val image = try {
                    withContext(Dispatchers.IO) { decodeImage(urls[position]) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("ImageViewer", "Failed to load image", e)
                    views.loadProgress.visibility = View.GONE
                    views.loadText.visibility = View.VISIBLE
                    views.loadTip.setOnClickListener { bind(position) }
                    return@launch
                }
                views.loadTip.visibility = View.GONE
                views.photoView.setImageDrawable(image)
                views.photoView.visibility = View.VISIBLE

                // ViewPager keeps adjacent pages attached. Animate only the visible page.
                if (image is Animatable) {
                    repeatOnLifecycle(Lifecycle.State.STARTED) {
                        try {
                            selectedPage.collect { if (it == position) image.start() else image.stop() }
                        } finally {
                            image.stop()
                        }
                    }
                }
            }
        }
    }

    private fun decodeImage(url: String): Drawable = PicassoHelper.openImage(url).use { body ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // YouTube serves GIF comments as animated WebP. Decode the content, not the suffix.
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(body.bytes())))
        } else {
            Drawable.createFromStream(body.byteStream(), null) ?: throw IOException("Invalid image")
        }
    }

    private fun setupButtons() {
        binding.buttonClose.setOnClickListener { finish() }

        binding.countIndicator.setOnClickListener {
            binding.viewPager.currentItem = (current + 1).mod(urls.size)
        }

        binding.buttonShare.setOnClickListener { ShareUtils.shareText(it.context, urls[current], urls[current]) }
        binding.buttonOpenInBrowser.setOnClickListener { ShareUtils.openUrlInBrowser(it.context, urls[current]) }
        binding.buttonDownload.setOnClickListener { downloadAndSaveCurrent() }
    }

    /**
     * Makes the overlay buttons reachable with a D-pad.
     *
     * The pager is a full-screen focusable ViewGroup and the buttons are geometrically
     * located inside its bounds, so [android.view.FocusFinder] never considers them as a
     * candidate in any direction and focus stays trapped on the pager. Explicit next-focus
     * links are used to get to the buttons, while left/right on the pager still pages
     * between the images.
     */
    private fun setupTvFocus() {
        val pagerRecycler = binding.viewPager.getChildAt(0) as? RecyclerView ?: return
        pagerRecycler.nextFocusUpId = R.id.button_close
        pagerRecycler.nextFocusDownId = R.id.button_share

        binding.buttonClose.nextFocusUpId = pagerRecycler.id
        binding.buttonClose.nextFocusDownId = R.id.button_share

        binding.buttonShare.nextFocusUpId = R.id.button_close
        binding.buttonShare.nextFocusRightId = R.id.button_open_in_browser

        binding.buttonOpenInBrowser.nextFocusUpId = R.id.button_close
        binding.buttonOpenInBrowser.nextFocusLeftId = R.id.button_share
        binding.buttonOpenInBrowser.nextFocusRightId = R.id.button_download

        binding.buttonDownload.nextFocusUpId = R.id.button_close
        binding.buttonDownload.nextFocusLeftId = R.id.button_open_in_browser

        binding.countIndicator.nextFocusUpId = pagerRecycler.id
        binding.countIndicator.nextFocusRightId = R.id.button_share
    }

    private fun setupViewPager() {
        binding.viewPager.adapter = ImageAdapter()

        binding.viewPager.offscreenPageLimit = 1 // Keep one page on each side loaded
        binding.viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                selectedPage.value = position
                updateCountIndicator(position)
            }
        })
    }

    private fun updateCountIndicator(position: Int) {
        @SuppressLint("SetTextI18n")
        binding.countIndicator.text = "${position + 1} / ${urls.size}"
        binding.countIndicator.visibility = View.VISIBLE
    }

    //region Save
    private fun downloadAndSaveCurrent() {
        val url = urls[current]
        val name = Uri.parse(url).lastPathSegment.orEmpty().substringBeforeLast("@")
        val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
            name.substringAfterLast('.', "").lowercase()
        )?.takeIf { it.startsWith("image/") } ?: "image/*"
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_TITLE, URLUtil.guessFileName(url, null, mimeType).substringBeforeLast("@"))
            type = mimeType
        }
        saveImage.launch(intent)
    }

    private val saveImage =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                result.data?.data?.let { saveImage(it, urls[current]) }
            }
        }

    private fun saveImage(uri: Uri, url: String) {
        lifecycleScope.launch {
            val message = try {
                withContext(Dispatchers.IO) {
                    // Preserve animation, transparency and the original format.
                    PicassoHelper.openImage(url).use { body ->
                        val output = contentResolver.openOutputStream(uri)
                            ?: throw IOException("Cannot open destination")
                        output.use { body.byteStream().copyTo(it) }
                    }
                }
                R.string.success
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("ImageViewer", "Failed to save image", e)
                R.string.download_failed
            }
            Toast.makeText(this@ImageViewerActivity, message, Toast.LENGTH_SHORT).show()
        }
    }

    //endregion
}
