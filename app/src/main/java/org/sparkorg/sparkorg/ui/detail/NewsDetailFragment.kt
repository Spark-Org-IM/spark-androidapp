package org.sparkorg.sparkorg.ui.detail

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Html
import android.text.Spannable
import android.text.SpannableString
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.ImageLoader
import org.sparkorg.sparkorg.data.NewsRepository
import org.sparkorg.sparkorg.data.SiteApi
import org.sparkorg.sparkorg.databinding.FragmentNewsDetailBinding

/**
 * Shows a single news item rendered natively from the JSON API payload.
 *
 * The payload is fetched from /api/v2/{lang}/news/{slug}.json; no WebView is
 * involved. Rich text in [NewsRepository.NewsDetail.desc] is converted to
 * spanned text, and every URL listed in [NewsRepository.NewsDetail.images] is
 * rendered as an [ImageView] through [ImageLoader].
 */
class NewsDetailFragment : Fragment() {

    private var _binding: FragmentNewsDetailBinding? = null
    private val binding get() = _binding!!

    /** Slug of the news item to display, supplied by the navigation graph. */
    private val slug: String get() = requireArguments().getString(ARG_SLUG).orEmpty()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentNewsDetailBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.buttonNewsDetailRetry.setOnClickListener { loadDetail() }
        loadDetail()
    }

    /**
     * Renders the cached item first (no spinner), then refreshes it from the API.
     *
     * The spinner only appears when no cached payload exists; a warm cache is
     * shown immediately and the network result replaces it silently.
     */
    private fun loadDetail() {
        viewLifecycleOwner.lifecycleScope.launch {
            val context = requireContext().applicationContext
            val cached = withContext(Dispatchers.IO) {
                NewsRepository.loadNewsDetailCached(context, slug)
            }
            if (_binding == null) return@launch

            if (cached != null) {
                render(cached)
            } else {
                showLoading()
            }

            // Opening an item always refreshes it: the cache is replaced when
            // the request succeeds, and kept as-is when it fails.
            val fresh = withContext(Dispatchers.IO) {
                NewsRepository.loadNewsDetail(context, slug)
            }
            if (_binding == null) return@launch
            if (fresh != null) {
                render(fresh)
            } else if (cached == null) {
                showError()
            }
        }
    }

    private fun render(detail: NewsRepository.NewsDetail) {
        binding.scrollNewsDetail.visibility = View.VISIBLE
        binding.progressNewsDetail.visibility = View.GONE
        binding.groupNewsDetailError.visibility = View.GONE

        binding.textNewsDetailTitle.text = detail.title
        binding.textNewsDetailArchived.visibility =
            if (detail.active) View.GONE else View.VISIBLE

        // Date line: hidden entirely when the payload carries no usable date.
        val date = detail.date
        if (date == null || date.start.isBlank()) {
            binding.textNewsDetailDate.visibility = View.GONE
        } else {
            binding.textNewsDetailDate.visibility = View.VISIBLE
            binding.textNewsDetailDate.text =
                getString(R.string.news_detail_date, formatDate(date))
        }

        // Place line: hidden unless the payload provides a description or geo.
        val place = detail.place
        val placeText = place?.desc.orEmpty()
        val geo = place?.geo.orEmpty()
        if (place == null || (placeText.isBlank() && geo.isBlank())) {
            binding.textNewsDetailPlace.visibility = View.GONE
            binding.textNewsDetailPlace.setOnClickListener(null)
        } else {
            binding.textNewsDetailPlace.visibility = View.VISIBLE
            binding.textNewsDetailPlace.text = if (placeText.isBlank()) {
                geo
            } else {
                getString(R.string.news_detail_place, placeText)
            }
            // A geo string ("lat,long") turns the whole line into a map link.
            val hasGeo = geo.isNotBlank()
            binding.textNewsDetailPlace.isClickable = hasGeo
            binding.textNewsDetailPlace.setOnClickListener(
                if (hasGeo) View.OnClickListener { openGeo(geo, placeText) } else null
            )
        }

        renderDesc(detail.desc)
        renderImages(detail.images)
        bindOpenOnSite(detail.url)
    }

    /**
     * Shows "open on the website" when the payload carries a deep link.
     * The API sends a site-relative path, so it is resolved against the
     * configured home URL before being handed to a browser.
     */
    private fun bindOpenOnSite(rawUrl: String) {
        if (rawUrl.isBlank()) {
            binding.textNewsDetailOpenSite.visibility = View.GONE
            binding.textNewsDetailOpenSite.setOnClickListener(null)
            return
        }
        val absolute = SiteApi.toAbsoluteUrl(requireContext().applicationContext, rawUrl)
        binding.textNewsDetailOpenSite.visibility = View.VISIBLE
        binding.textNewsDetailOpenSite.setOnClickListener { openExternal(absolute) }
    }

    /** Renders the rich-text description, making links inside it tappable. */
    private fun renderDesc(desc: String) {
        if (desc.isBlank()) {
            binding.textNewsDetailDesc.visibility = View.GONE
            return
        }
        binding.textNewsDetailDesc.visibility = View.VISIBLE
        binding.textNewsDetailDesc.text = fromHtml(desc).withAbsoluteLinks()
        binding.textNewsDetailDesc.movementMethod = LinkMovementMethod.getInstance()
    }

    /**
     * Rewrites every link span produced by Html.fromHtml so its URL is absolute.
     *
     * The API emits site-relative hrefs (for example "/zh-cn/page/news.html#x").
     * A relative URL has no scheme, so Intent.ACTION_VIEW cannot resolve it and
     * the tap is silently dropped. Resolving each href against the configured
     * home URL - exactly like the repository does for images - gives the span a
     * real https URL that the browser can open.
     */
    private fun CharSequence.withAbsoluteLinks(): CharSequence {
        val spannable = if (this is Spannable) this else SpannableString(this)
        val context = requireContext().applicationContext
        val spans = spannable.getSpans(0, spannable.length, URLSpan::class.java)
        for (span in spans) {
            val raw = span.url ?: continue
            val absolute = SiteApi.toAbsoluteUrl(context, raw)
            if (absolute == raw) continue
            val start = spannable.getSpanStart(span)
            val end = spannable.getSpanEnd(span)
            val flags = spannable.getSpanFlags(span)
            spannable.removeSpan(span)
            spannable.setSpan(URLSpan(absolute), start, end, flags)
        }
        return spannable
    }

    /**
     * Adds one ImageView per image, keeping the intrinsic aspect ratio.
     * The container stays hidden when the payload lists no images.
     * Each image carries its alt text as the content description and opens
     * the full-size URL on tap.
     */
    private fun renderImages(images: List<NewsRepository.NewsImage>) {
        val container: LinearLayout = binding.layoutNewsDetailImages
        clearImages(container)

        if (images.isEmpty()) {
            container.visibility = View.GONE
            return
        }

        container.visibility = View.VISIBLE
        val spacing = resources.getDimensionPixelSize(R.dimen.news_detail_image_spacing)
        images.forEachIndexed { index, image ->
            val imageView = ImageView(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { if (index > 0) topMargin = spacing }
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = image.alt.ifBlank {
                    getString(R.string.news_detail_image, index + 1)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener { openExternal(image.url) }
            }
            container.addView(imageView)
            ImageLoader.load(imageView, image.url)
        }
    }

    /** Cancels pending loads and detaches every child of the image container. */
    private fun clearImages(container: LinearLayout) {
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (child is ImageView) ImageLoader.cancel(child)
        }
        container.removeAllViews()
    }

    /** Builds the display date, appending a hint about how precise it is. */
    private fun formatDate(date: NewsRepository.NewsDate): String {
        val start = formatDateValue(date.start, date.accuracy)
        val end = date.end?.takeIf { it.isNotBlank() }
            ?.let { formatDateValue(it, date.accuracy) }
        return if (end != null) {
            getString(R.string.news_detail_date_range, start, end)
        } else {
            start
        }
    }

    /**
     * Trims the timestamp to the declared accuracy and adds the matching hint,
     * so a day-precise entry does not pretend to know the time of day.
     */
    private fun formatDateValue(value: String, accuracy: String): String {
        val trimmed = value.take(NewsRepository.dateLength(accuracy))
        return when (accuracy.lowercase()) {
            "hour", "minute" -> getString(R.string.news_detail_accuracy_hour, trimmed)
            "day" -> getString(R.string.news_detail_accuracy_day, trimmed)
            "month" -> getString(R.string.news_detail_accuracy_month, trimmed)
            "year" -> getString(R.string.news_detail_accuracy_year, trimmed)
            else -> trimmed
        }
    }

    /** Opens "lat,long" in a map app, with a web map as fallback. */
    private fun openGeo(geo: String, label: String) {
        val query = if (label.isBlank()) geo else "$geo($label)"
        val uri = Uri.parse("geo:$geo?q=${Uri.encode(query)}")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: ActivityNotFoundException) {
            openExternal("https://www.openstreetmap.org/search?query=${Uri.encode(geo)}")
        }
    }

    /** Hands [url] to an external app (browser, image viewer, ...). */
    private fun openExternal(url: String) {
        if (url.isBlank()) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            AppLog.w(TAG, "No activity can open $url", e)
        }
    }

    private fun showLoading() {
        binding.progressNewsDetail.visibility = View.VISIBLE
        binding.scrollNewsDetail.visibility = View.GONE
        binding.groupNewsDetailError.visibility = View.GONE
    }

    private fun showError() {
        binding.progressNewsDetail.visibility = View.GONE
        binding.scrollNewsDetail.visibility = View.GONE
        binding.groupNewsDetailError.visibility = View.VISIBLE
    }

    /** Html.fromHtml for both the pre-N and post-N signatures (minSdk 21). */
    @Suppress("DEPRECATION")
    private fun fromHtml(html: String): CharSequence {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY)
        } else {
            Html.fromHtml(html)
        }
    }

    override fun onDestroyView() {
        clearImages(binding.layoutNewsDetailImages)
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "NewsDetailFragment"
        const val ARG_SLUG = "slug"
    }
}