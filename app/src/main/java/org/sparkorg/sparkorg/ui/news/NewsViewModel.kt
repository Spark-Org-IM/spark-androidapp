package org.sparkorg.sparkorg.ui.news

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel

/**
 * Holds the news list state for [NewsFragment].
 */
class NewsViewModel : ViewModel() {

    private val _items = MutableLiveData<List<NewsItem>>()
    val items: LiveData<List<NewsItem>> = _items

    private val _loading = MutableLiveData(false)
    val loading: LiveData<Boolean> = _loading

    fun setLoading(loading: Boolean) {
        _loading.value = loading
    }

    fun setItems(items: List<NewsItem>) {
        _items.value = items
    }
}

/** Presentation model for one news row. */
data class NewsItem(
    val slug: String,
    val title: String,
    val date: String,
    /** Whether the item is still current; inactive items go into the collapsed group. */
    val active: Boolean
)